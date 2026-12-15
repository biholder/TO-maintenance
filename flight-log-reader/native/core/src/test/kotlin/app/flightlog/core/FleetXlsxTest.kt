package app.flightlog.core

import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FleetXlsxTest {
    @Test fun sheetsFollowRelationshipOrderAndSparseCellsArePreserved() = workbook(
        workbook = """<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
          <sheets><sheet name="АКБ" r:id="rPack"/><sheet name="Борты" r:id="rDrone"/></sheets>
        </workbook>""",
        links = """<Relationships>
            <Relationship Id="rDrone" Type="x/worksheet" Target="/xl/worksheets/other.xml"/>
            <Relationship Id="rPack" Type="x/worksheet" Target="worksheets/sheet7.xml"/>
        </Relationships>""",
        extra = mapOf(
            "xl/sharedStrings.xml" to """<sst><si><t>Серийный номер</t></si>
              <si><r><t>РА</t></r><r><t>-01</t></r><rPh><t>IGNORE</t></rPh></si></sst>""",
            "xl/worksheets/sheet7.xml" to """<worksheet><sheetData>
                <row r="2"><c r="A2" t="s"><v>0</v></c><c r="C2" t="inlineStr"><is><t>Модель</t></is></c></row>
                <row r="3"><c r="A3" t="inlineStr"><is><t>00123</t></is></c><c r="C3" t="s"><v>1</v></c></row>
            </sheetData></worksheet>""",
            "xl/worksheets/other.xml" to """<worksheet><sheetData>
                <row><c t="inlineStr"><is><t>Бортовой номер</t></is></c><c t="inlineStr"><is><t>Модель</t></is></c></row>
                <row><c><v>42</v></c><c t="str"><f>"M350"</f><v>M350</v></c></row>
            </sheetData></worksheet>""",
        ),
    ) { file ->
        val tables = FleetXlsx.read(file)
        assertEquals(listOf("АКБ", "Борты"), tables.map { it.name })
        assertEquals(listOf(emptyList(), listOf("Серийный номер", "", "Модель"), listOf("00123", "", "РА-01")), tables.first().rows)
        assertEquals(listOf("42", "M350"), tables.last().rows.last())
        val today = java.time.LocalDate.of(2026, 12, 15)
        val packs = FleetTableImport.plan(tables, FleetImportKind.BATTERIES, FleetBook(), today)
        assertEquals(1, packs.added)
        assertEquals("00123", packs.resulting.batteries.single().serial)
        val air = FleetTableImport.plan(tables, FleetImportKind.AIRCRAFT, packs.resulting, today)
        assertEquals(1, air.added)
        assertEquals("42", air.resulting.aircraft.single().tail)
        val repeat = FleetTableImport.plan(tables, FleetImportKind.BATTERIES, air.resulting, today)
        assertEquals(1, repeat.duplicates)
        assertEquals(air.resulting, repeat.resulting)
    }

    @Test fun datesAndZeroPaddedIdsFollowCellStyles() = single(
        """<worksheet><sheetData><row><c s="1"><v>1</v></c><c s="2"><v>2</v></c>
             <c s="3"><v>42</v></c><c t="d"><v>2026-12-15T00:00:00Z</v></c>
             <c s="1"><v>60</v></c></row></sheetData></worksheet>""",
        """<styleSheet><numFmts>
            <numFmt numFmtId="164" formatCode="dd.mm.yyyy"/>
            <numFmt numFmtId="165" formatCode="00000"/>
           </numFmts><cellXfs><xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="164"/><xf numFmtId="165"/></cellXfs></styleSheet>""",
    ) { file ->
        assertEquals(listOf("1900-01-01", "1900-01-02", "00042", "2026-12-15", "60"),
            FleetXlsx.read(file).single().rows.single())
    }

    @Test fun date1904EpochIsSupported() = single(
        """<worksheet><sheetData><row><c s="1"><v>0</v></c></row></sheetData></worksheet>""",
        """<styleSheet><cellXfs><xf numFmtId="0"/><xf numFmtId="14"/></cellXfs></styleSheet>""",
        year1904 = true,
    ) { file ->
        assertEquals(listOf("1904-01-01"), FleetXlsx.read(file).single().rows.single())
    }

    @Test fun rejectsDtdWithoutResolvingAnEntity() = single(
        """<!DOCTYPE worksheet [<!ENTITY x SYSTEM "file:///nonexistent">]>
        <worksheet><sheetData><row><c t="inlineStr"><is><t>&x;</t></is></c></row></sheetData></worksheet>""",
    ) { assertFailsWith<IllegalArgumentException> { FleetXlsx.read(it) }; Unit }

    @Test fun rejectsExcessiveRowsAndColumns() {
        for ((row, cell) in listOf(5001 to "A5001", 1 to "ZZZ1")) {
            single("""<worksheet><sheetData><row r="$row"><c r="$cell"><v>1</v></c></row></sheetData></worksheet>""") {
                assertFailsWith<IllegalArgumentException> { FleetXlsx.read(it) }
            }
        }
    }

    @Test fun rejectsExternalAndEscapingWorkbookRelationships() {
        for (target in listOf("https://example.com/sheet", "../sheet.xml", "%2e%2e/sheet.xml")) {
            workbook(book(), """<Relationships><Relationship Id="r1" Type="x/worksheet" Target="$target"/></Relationships>""",
                emptyMap()) { assertFailsWith<IllegalArgumentException> { FleetXlsx.read(it) } }
        }
    }

    private fun book(year1904: Boolean = false) =
        """<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
          <workbookPr date1904="${if (year1904) 1 else 0}"/><sheets><sheet name="Реестр" r:id="r1"/></sheets>
        </workbook>"""

    private fun single(sheet: String, styles: String? = null, year1904: Boolean = false, test: (java.io.File) -> Unit) =
        workbook(book(year1904), """<Relationships>
            <Relationship Id="r1" Type="x/worksheet" Target="worksheets/sheet1.xml"/>
        </Relationships>""", buildMap {
            put("xl/worksheets/sheet1.xml", sheet)
            if (styles != null) put("xl/styles.xml", styles)
        }, test)

    private fun workbook(workbook: String, links: String, extra: Map<String, String>, test: (java.io.File) -> Unit) {
        val file = Files.createTempFile("fleet-xlsx-test-", ".xlsx").toFile()
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                (mapOf("xl/workbook.xml" to workbook, "xl/_rels/workbook.xml.rels" to links) + extra).forEach { (name, value) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(value.trimIndent().toByteArray())
                    zip.closeEntry()
                }
            }
            test(file)
        } finally {
            file.delete()
        }
    }
}
