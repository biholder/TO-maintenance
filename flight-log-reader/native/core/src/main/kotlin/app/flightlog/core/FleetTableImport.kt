package app.flightlog.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

data class FleetTable(val name: String, val rows: List<List<String>>)
enum class FleetImportKind { BATTERIES, AIRCRAFT }
data class FleetImportIssue(val sheet: String, val row: Int, val reason: String)
data class FleetImportPlan(
    val original: FleetBook, val resulting: FleetBook, val added: Int, val duplicates: Int, val rejected: Int,
    val issues: List<FleetImportIssue>,
)

object FleetTableImport {
    const val MAX_FILE_BYTES = 12 * 1024 * 1024
    private const val MAX_ROWS = 5_000
    private const val MAX_COLS = 100
    private const val MAX_TEXT = 20_000
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private fun key(text: String) = punctuation.replace(text.lowercase(Locale.ROOT).replace('ё', 'е'), " ").trim()
    private fun identity(text: String) = text.trim().lowercase(Locale.ROOT)

    private val model = field("model", "Модель", "Модель / конфигурация", "Модель АКБ", "Модель БВС", "Модель борта", "Тип", "Тип / модель", "Model", "Type")
    private val note = field("note", "Примечание", "Примечание / источник лимитов", "Примечания", "Комментарий", "Note", "Notes")
    private val state = field("state", "Статус", "Состояние", "Status", "State")
    private val aircraftFields = listOf(
        field("tail", "Бортовой номер (учётный номер)", "Бортовой номер", "Бортовой №", "Борт", "Учётный номер",
            "Учётный №", "Регистрационный номер", "Tail number", "Tail", "Registration", "Aircraft number"),
        field("identifier", "Идентификатор", "Идентификатор борта", "Идентификатор БВС", "ID", "Aircraft ID"),
        model, state, note,
    )
    private val batteryFields = listOf(
        field("serial", "Серийный номер", "Серийный №", "Сер. номер", "Номер АКБ", "S/N", "SN", "Serial", "Serial number"),
        model, state, note,
        field("capacity", "Ёмкость, мА·ч", "Ёмкость, мАч", "Ёмкость", "Номинальная ёмкость, мАч", "Capacity mAh", "Capacity"),
        field("commissioned", "Дата отсчёта ресурса", "Дата отсчёта", "Дата ввода", "Дата ввода в эксплуатацию", "Дата начала эксплуатации", "Commissioned", "Start date"),
        field("months", "Срок службы, мес.", "Срок службы, месяцев", "Срок службы (мес)", "Срок службы", "Life months"),
        field("limit", "Лимит циклов", "Ресурс, циклы", "Максимум циклов", "Ресурс циклов", "Cycle limit"),
        field("initial", "Циклы до начала учёта", "Начальные циклы", "Циклы", "Количество циклов", "Initial cycles", "Cycles"),
    )
    private data class Field(val id: String, val headers: Set<String>)
    private fun field(id: String, vararg labels: String) = Field(id, labels.map(::key).toSet())
    private data class Header(val index: Int, val positions: Map<String, Int>)
    private fun findHeader(table: FleetTable, fields: List<Field>, required: String): Header? {
        for (i in table.rows.indices.take(20)) {
            val row = table.rows[i].map(::key)
            val columns = fields.associate { f -> f.id to row.indices.filter { row[it] in f.headers } }
            if (columns.getValue(required).isEmpty() || columns.getValue("model").isEmpty()) continue
            require(columns.values.none { it.size > 1 }) { "В листе «${table.name}» повторяются или неоднозначны заголовки (строка ${i + 1})." }
            return Header(i, columns.mapNotNull { (k, v) -> v.firstOrNull()?.let { k to it } }.toMap())
        }
        return null
    }

    fun plan(tables: List<FleetTable>, kind: FleetImportKind, original: FleetBook, today: LocalDate): FleetImportPlan {
        val fields = if (kind == FleetImportKind.BATTERIES) batteryFields else aircraftFields
        val required = if (kind == FleetImportKind.BATTERIES) "serial" else "tail"
        val headers = tables.mapNotNull { t -> findHeader(t, fields, required)?.let { t to it } }
        require(headers.isNotEmpty()) {
            if (kind == FleetImportKind.BATTERIES) "Не найдены колонки «Серийный номер» и «Модель»."
            else "Не найдены колонки «Бортовой номер» и «Модель»."
        }
        require(headers.sumOf { (t, h) -> t.rows.size - h.index - 1 } <= MAX_ROWS) { "Не более $MAX_ROWS строк за один импорт." }
        var result = original
        val known = (if (kind == FleetImportKind.BATTERIES) original.batteries.map { it.serial } else original.aircraft.map { it.tail })
            .map(::identity).toMutableSet()
        val identifiers = original.aircraft.map { identity(it.identifier) }.filter { it.isNotEmpty() }.toMutableSet()
        var added = 0
        var duplicates = 0
        var rejected = 0
        val issues = ArrayList<FleetImportIssue>()
        fun issue(t: String, i: Int, reason: String) {
            if (issues.size < 100) issues += FleetImportIssue(t, i, reason)
        }

        for ((table, header) in headers) {
            for (i in (header.index + 1) until table.rows.size) {
                val row = table.rows[i]
                fun v(id: String) = header.positions[id]?.let(row::getOrNull)?.trim().orEmpty()
                if (header.positions.keys.all { v(it).isEmpty() }) continue
                try {
                    val number = v(required)
                    val modelName = v("model")
                    val identifier = v("identifier")
                    require(number.length <= 100 && modelName.length <= 120 && identifier.length <= 100 && v("note").length <= 500) {
                        "Слишком длинное значение в карточке."
                    }
                    val n = identity(number)
                    val identifierKey = identity(identifier)
                    if (n in known || (kind == FleetImportKind.AIRCRAFT && identifierKey.isNotEmpty() && identifierKey in identifiers)) {
                        duplicates++
                        issue(table.name, i + 1, "Запись уже есть: совпал номер или идентификатор. Не изменена.")
                        continue
                    }
                    val id = UUID.randomUUID().toString()
                    result = if (kind == FleetImportKind.BATTERIES) {
                        val b = FleetBattery(id, number, modelName, batteryState(v("state")), date(v("commissioned")),
                            whole(v("months"), "Срок службы"), whole(v("limit"), "Лимит циклов"), whole(v("initial"), "Циклы") ?: 0,
                            whole(v("capacity"), "Ёмкость"), v("note"))
                        result.withBattery(b, today)
                    } else {
                        result.withAircraft(FleetAircraft(id, number, modelName, aircraftState(v("state")), v("note"), identifier))
                    }
                    known += n
                    if (kind == FleetImportKind.AIRCRAFT && identifierKey.isNotEmpty()) identifiers += identifierKey
                    added++
                } catch (e: IllegalArgumentException) {
                    rejected++
                    issue(table.name, i + 1, e.message ?: "Проверьте значения.")
                }
            }
        }
        return FleetImportPlan(original, result, added, duplicates, rejected, issues)
    }

    private fun batteryState(raw: String): BatteryState = when (key(raw)) {
        "", "хранение", "на хранении", "storage" -> BatteryState.STORAGE
        "в работе", "в эксплуатации", "эксплуатация", "активен", "активна", "active" -> BatteryState.ACTIVE
        "карантин", "в карантине", "quarantine" -> BatteryState.QUARANTINE
        "списан", "списана", "списание", "retired" -> BatteryState.RETIRED
        else -> throw IllegalArgumentException("Неизвестный статус АКБ.")
    }

    private fun aircraftState(raw: String): AircraftState = when (key(raw)) {
        "", "в парке", "в работе", "в эксплуатации", "активен", "active" -> AircraftState.ACTIVE
        "на обслуживании", "обслуживание", "на то", "то", "service" -> AircraftState.SERVICE
        "выведен", "выведен из эксплуатации", "списан", "retired" -> AircraftState.RETIRED
        else -> throw IllegalArgumentException("Неизвестный статус борта.")
    }

    private fun whole(text: String, label: String): Int? {
        if (text.isEmpty()) return null
        val clean = text.replace(Regex("[\\u0020\\u00A0\\u202F]"), "").replace(',', '.')
        require(Regex("[+-]?[0-9]+(\\.0+)?").matches(clean)) { "$label: требуется целое число." }
        return clean.substringBefore('.').toIntOrNull() ?: throw IllegalArgumentException("$label: число слишком велико.")
    }
    private val dateFormats = listOf(DateTimeFormatter.ISO_LOCAL_DATE,
        DateTimeFormatter.ofPattern("d.M.uuuu").withResolverStyle(ResolverStyle.STRICT))
    private fun date(value: String): LocalDate? {
        if (value.isEmpty()) return null
        for (format in dateFormats) {
            try { return LocalDate.parse(value, format) } catch (_: java.time.format.DateTimeParseException) {}
        }
        throw IllegalArgumentException("Дата: используйте ГГГГ-ММ-ДД или ДД.ММ.ГГГГ.")
    }

    fun csv(bytes: ByteArray, name: String): FleetTable {
        require(bytes.size <= MAX_FILE_BYTES) { "Файл больше 12 МБ." }
        val text = when {
            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() ->
                String(bytes, Charsets.UTF_16LE).removePrefix("\uFEFF")
            bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() ->
                String(bytes, Charsets.UTF_16BE).removePrefix("\uFEFF")
            else -> try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            } catch (_: CharacterCodingException) { String(bytes, Charset.forName("windows-1251")) }
        }
        require('\u0000' !in text) { "Не удалось прочитать CSV. Проверьте формат файла." }
        val candidates = listOf(';', ',', '\t')
        val explicit = text.lineSequence().firstOrNull()?.trim()?.let { l ->
            l.takeIf { it.length == 5 && it.startsWith("sep=", ignoreCase = true) }?.last()?.takeIf { it in candidates }
        }
        val body = if (explicit == null) text else text.substringAfter('\n', "")
        val fields = aircraftFields + batteryFields
        val delimiter = explicit ?: candidates.maxBy { sep ->
            val rows = runCatching { parseCsv(body, sep, 20) }.getOrNull().orEmpty()
            rows.maxOfOrNull { row ->
                val labels = row.map(::key)
                val matched = fields.distinctBy { it.id }.count { f -> labels.any { it in f.headers } }
                matched * 200 + row.size
            } ?: 0
        }
        val rows = parseCsv(body, delimiter, MAX_ROWS + 21)
        return FleetTable(name, if (explicit == null) rows else listOf(emptyList<String>()) + rows)
    }

    private fun parseCsv(input: String, sep: Char, maxRows: Int): List<List<String>> {
        val out = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quote = false
        var doneQuote = false
        var i = 0
        fun cell() {
            require(row.size < MAX_COLS) { "Слишком много колонок в CSV." }
            row.add(field.toString())
            field.clear()
            doneQuote = false
        }
        fun finishRow() { cell(); out.add(row); row = ArrayList() }
        while (i < input.length && out.size < maxRows) {
            val c = input[i++]
            when {
                quote -> if (c == '"') {
                    if (input.getOrNull(i) == '"') { field.append('"'); i++ }
                    else { quote = false; doneQuote = true }
                } else field.append(c)
                c == sep -> cell()
                c == '\n' || c == '\r' -> {
                    if (c == '\r' && input.getOrNull(i) == '\n') i++
                    finishRow()
                }
                doneQuote -> require(c == ' ') { "Некорректные кавычки в строке ${out.size + 1}." }
                c == '"' && field.isEmpty() -> quote = true
                c == '"' -> throw IllegalArgumentException("Некорректные кавычки в строке ${out.size + 1}.")
                else -> field.append(c)
            }
            require(field.length <= MAX_TEXT) { "Слишком длинная ячейка в CSV." }
        }
        if (out.size == maxRows && maxRows == 20) return out
        require(i == input.length && out.size < maxRows) { "Не более $MAX_ROWS строк за один импорт." }
        require(!quote) { "Не закрыта кавычка в строке ${out.size + 1}." }
        if (field.isNotEmpty() || row.isNotEmpty() || doneQuote) finishRow()
        return out
    }
}
