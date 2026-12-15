package app.flightlog.core

import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URI
import java.time.LocalDate
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

/** Bounded OOXML spreadsheet reader for local fleet imports; never evaluates formulas. */
object FleetXlsx {
    private const val MAX_FILE = 16L * 1024 * 1024
    private const val MAX_PART = 8L * 1024 * 1024
    private const val MAX_TOTAL = 24L * 1024 * 1024
    private const val MAX_ROWS = 5_000
    private const val MAX_COLS = 128
    private const val MAX_CELLS = 100_000
    private const val MAX_STRINGS = 25_000
    private const val MAX_TEXT = 16_384

    fun read(file: File): List<FleetTable> {
        require(file.length() in 1..MAX_FILE) { "Размер файла XLSX должен быть не более 16 МБ." }
        return try {
            ZipFile(file).use { zip ->
                require(zip.size() <= 512) { "Слишком много частей в файле XLSX." }
                val entries = zip.entries().asSequence().map { it.name }.toList()
                require(entries.size == entries.toSet().size) { "В файле XLSX есть повторяющиеся части." }
                val reader = Reader(zip)
                val book = Workbook()
                reader.xml("xl/workbook.xml", book)
                val links = Links()
                reader.xml("xl/_rels/workbook.xml.rels", links)
                val strings = Shared()
                val stringName = links.parts.values.firstOrNull { it.kind == "sharedStrings" }?.target ?: "xl/sharedStrings.xml"
                if (stringName in entries) reader.xml(stringName, strings)
                val styles = Styles()
                val stylesName = links.parts.values.firstOrNull { it.kind == "styles" }?.target ?: "xl/styles.xml"
                if (stylesName in entries) reader.xml(stylesName, styles)
                val cells = CellBudget()
                val tables = book.sheets.mapNotNull { (name, id) ->
                    val link = links.parts[id] ?: return@mapNotNull null
                    if (link.kind != "worksheet") return@mapNotNull null // e.g. chart sheet
                    val sheet = Sheet(strings.values, styles, book.year1904, cells)
                    reader.xml(link.target, sheet)
                    FleetTable(name, sheet.rows)
                }
                require(tables.isNotEmpty()) { "В файле XLSX нет листов с таблицами." }
                tables
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("Не удалось прочитать файл XLSX. Проверьте формат и целостность файла.", e)
        }
    }

    private class Reader(private val zip: ZipFile) {
        private var total = 0L

        fun xml(path: String, handler: Handler) {
            val entry = requireNotNull(zip.getEntry(path)) { "В файле XLSX не найдена необходимая часть таблицы." }
            require(!entry.isDirectory && entry.size in 0..MAX_PART) { "Одна из частей XLSX превышает 8 МБ." }
            val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
            val parser = factory.newSAXParser().xmlReader
            // Android's Expat and the JVM SAX parser both support a lexical handler. Fail
            // closed if an implementation cannot signal DTDs or resolve safely.
            parser.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
            for (feature in listOf("external-general-entities", "external-parameter-entities")) {
                runCatching { parser.setFeature("http://xml.org/sax/features/$feature", false) }
            }
            parser.contentHandler = handler
            parser.errorHandler = handler
            parser.entityResolver = handler
            val stream = object : FilterInputStream(zip.getInputStream(entry)) {
                private var size = 0L
                private fun count(n: Int) {
                    if (n <= 0) return
                    size += n
                    total += n
                    require(size <= MAX_PART && total <= MAX_TOTAL) { "Распакованные данные XLSX слишком велики." }
                }
                override fun read(): Int = super.read().also { if (it >= 0) count(1) }
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { count(it) }
            }
            stream.use { parser.parse(InputSource(it)) }
        }
    }

    private abstract class Handler(private val root: String) : DefaultHandler2() {
        private val path = ArrayList<String>()
        protected val depth get() = path.size
        protected fun within(tag: String) = tag in path
        protected fun directlyIn(tag: String) = path.getOrNull(path.size - 2) == tag
        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            throw SAXException("DTD not allowed")
        }
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
            throw SAXException("External entities not allowed")
        }
        override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource {
            throw SAXException("External entities not allowed")
        }
        final override fun startElement(uri: String, local: String, qName: String, attrs: Attributes) {
            val tag = local.ifEmpty { qName.substringAfter(':') }
            require(path.size < 48 && attrs.length <= 64) { "Слишком сложная структура XLSX." }
            if (path.isEmpty()) require(tag == root) { "Неверная структура XLSX." }
            path += tag
            begin(tag, attrs)
        }
        final override fun endElement(uri: String, local: String, qName: String) {
            end(local.ifEmpty { qName.substringAfter(':') })
            path.removeAt(path.lastIndex)
        }
        protected open fun begin(tag: String, a: Attributes) {}
        protected open fun end(tag: String) {}
        protected fun append(buf: StringBuilder, chars: CharArray, start: Int, len: Int) {
            require(buf.length + len <= MAX_TEXT) { "Текст в одной ячейке XLSX слишком длинный." }
            buf.append(chars, start, len)
        }
    }

    private class Workbook : Handler("workbook") {
        val sheets = ArrayList<Pair<String, String>>()
        var year1904 = false
        override fun begin(tag: String, a: Attributes) {
            if (tag == "workbookPr" && depth == 2) year1904 = a.getValue("date1904") in setOf("1", "true")
            if (tag != "sheet" || !directlyIn("sheets")) return
            require(sheets.size < 24) { "В файле XLSX больше 24 листов." }
            val name = a.getValue("name")?.takeIf { it.isNotBlank() && it.length <= 128 }
                ?: throw IllegalArgumentException("У листа XLSX отсутствует имя.")
            val id = (0 until a.length).firstOrNull {
                a.getLocalName(it) == "id" && a.getURI(it).endsWith("/relationships")
            }?.let(a::getValue) ?: throw IllegalArgumentException("У листа XLSX отсутствует ссылка.")
            sheets += name to id
        }
    }

    private data class Link(val target: String, val kind: String)
    private class Links : Handler("Relationships") {
        val parts = LinkedHashMap<String, Link>()
        override fun begin(tag: String, a: Attributes) {
            if (tag != "Relationship" || depth != 2 || a.getValue("TargetMode").equals("External", true)) return
            val id = a.getValue("Id") ?: return
            val kind = a.getValue("Type")?.substringAfterLast('/') ?: return
            if (kind !in setOf("worksheet", "sharedStrings", "styles")) return
            val target = a.getValue("Target") ?: return
            val uri = URI(target)
            require(!uri.isAbsolute && uri.authority == null && uri.rawQuery == null && uri.rawFragment == null) {
                "Ссылка на часть XLSX недопустима."
            }
            val resolved = URI("/xl/workbook.xml").resolve(uri).normalize().path
            require(resolved.startsWith("/xl/") && !resolved.contains('\\') &&
                resolved.split('/').none { it == ".." || it == "." }) { "Ссылка на часть XLSX недопустима." }
            require(parts.size < 128 && parts.put(id, Link(resolved.removePrefix("/"), kind)) == null) {
                "В XLSX слишком много или повторяются ссылки на листы."
            }
        }
    }

    private class Shared : Handler("sst") {
        val values = ArrayList<String>()
        private val value = StringBuilder()
        private var take = false
        override fun begin(tag: String, a: Attributes) {
            if (tag == "si" && depth == 2) value.setLength(0)
            if (tag == "t" && within("si") && !within("rPh")) take = true
        }
        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (take) append(value, ch, start, length)
        }
        override fun end(tag: String) {
            if (tag == "t") take = false
            if (tag == "si" && depth == 2) {
                require(values.size < MAX_STRINGS) { "В файле XLSX слишком много строковых значений." }
                values += value.toString()
            }
        }
    }

    private class Styles : Handler("styleSheet") {
        private val custom = HashMap<Int, String>()
        private val formats = ArrayList<Int>()
        override fun begin(tag: String, a: Attributes) {
            if (tag == "numFmt" && directlyIn("numFmts")) {
                val id = a.getValue("numFmtId")?.toIntOrNull() ?: return
                val code = a.getValue("formatCode") ?: return
                require(custom.size < 4_096 && code.length <= 512) { "В XLSX слишком много форматов." }
                custom[id] = code
            }
            if (tag == "xf" && directlyIn("cellXfs")) {
                require(formats.size < 8_192) { "В XLSX слишком много стилей." }
                formats += a.getValue("numFmtId")?.toIntOrNull() ?: 0
            }
        }

        fun render(raw: String, style: Int, year1904: Boolean): String {
            val id = formats.getOrNull(style) ?: return raw
            val code = custom[id]?.substringBefore(';').orEmpty()
            val normalized = code.replace(Regex("""".*?"|\\.|\[[^]]*]"""), "").lowercase()
            val calendar = id in 14..17 || id == 22 || id in setOf(27, 28, 29, 30, 31, 34, 35, 36, 50, 51, 52, 53, 54, 57, 58) ||
                normalized.contains('y') || normalized.contains('d')
            if (calendar) {
                val serial = raw.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..2_958_465.0 }?.toLong() ?: return raw
                if (!year1904 && serial == 60L) return raw // Excel's nonexistent 1900-02-29
                val date = if (year1904) LocalDate.of(1904, 1, 1).plusDays(serial)
                    else LocalDate.of(1899, 12, 31).plusDays(if (serial >= 60) serial - 1 else serial)
                return date.toString()
            }
            if (code.length in 2..40 && code.all { it == '0' }) {
                val decimal = raw.toBigDecimalOrNull()
                if (decimal != null && decimal.signum() >= 0 && decimal.stripTrailingZeros().scale() <= 0 &&
                    decimal.precision().toLong() - decimal.scale().toLong() <= 40) {
                    return decimal.setScale(0).toPlainString().padStart(code.length, '0')
                }
            }
            return raw
        }
    }

    private class CellBudget { var cells = 0 }
    private class Sheet(
        private val shared: List<String>, private val styles: Styles, private val year1904: Boolean, private val budget: CellBudget,
    ) : Handler("worksheet") {
        val rows = ArrayList<List<String>>()
        private var row = ArrayList<String>()
        private var rowNumber = 0
        private var column = 0
        private var type = ""
        private var style = 0
        private var capture: String? = null
        private val value = StringBuilder()
        private val inline = StringBuilder()

        override fun begin(tag: String, a: Attributes) {
            when {
                tag == "row" && directlyIn("sheetData") -> {
                    rowNumber = a.getValue("r")?.toIntOrNull() ?: rows.size + 1
                    require(rowNumber in (rows.size + 1)..MAX_ROWS) { "Неверный номер строки или более 5 000 строк на листе XLSX." }
                    row = ArrayList()
                }
                tag == "c" && directlyIn("row") && within("sheetData") -> {
                    val address = a.getValue("r")
                    column = if (address == null) row.size else columnIndex(address, rowNumber)
                    require(column in row.size until MAX_COLS) { "Неверный номер столбца или более 128 столбцов на листе XLSX." }
                    budget.cells += column - row.size + 1
                    require(budget.cells <= MAX_CELLS) { "В файле XLSX более 100 000 ячеек, включая пропущенные столбцы." }
                    type = a.getValue("t") ?: ""
                    style = a.getValue("s")?.toIntOrNull() ?: 0
                    value.setLength(0)
                    inline.setLength(0)
                }
                tag == "v" && directlyIn("c") && within("sheetData") -> capture = tag
                tag == "t" && within("is") && within("c") && within("sheetData") && !within("rPh") -> capture = tag
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            when (capture) {
                "v" -> append(value, ch, start, length)
                "t" -> append(inline, ch, start, length)
            }
        }

        override fun end(tag: String) {
            if (capture == tag) capture = null
            if (tag == "c" && directlyIn("row") && within("sheetData")) {
                val raw = value.toString()
                val rendered = when (type) {
                    "s" -> if (raw.isBlank()) "" else shared.getOrNull(raw.trim().toIntOrNull() ?: -1)
                        ?: throw IllegalArgumentException("Ячейка XLSX ссылается на отсутствующее строковое значение.")
                    "inlineStr" -> inline.toString()
                    "d" -> raw.substringBefore('T')
                    "b" -> if (raw == "1") "TRUE" else if (raw == "0") "FALSE" else raw
                    "n", "" -> styles.render(raw, style, year1904)
                    else -> raw
                }
                while (row.size < column) row += ""
                row += rendered
            }
            if (tag == "row" && directlyIn("sheetData")) {
                while (rows.size < rowNumber - 1) rows.add(emptyList())
                rows += row
            }
        }

        private fun columnIndex(address: String, row: Int): Int {
            val letters = address.takeWhile { it in 'A'..'Z' }
            require(letters.length in 1..3 && address.substring(letters.length).toIntOrNull() == row) {
                "Неверный адрес ячейки XLSX."
            }
            return letters.fold(0) { n, ch -> n * 26 + (ch - 'A' + 1) } - 1
        }
    }
}
