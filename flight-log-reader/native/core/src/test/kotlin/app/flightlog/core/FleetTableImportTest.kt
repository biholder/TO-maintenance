package app.flightlog.core

import java.nio.charset.Charset
import java.time.LocalDate
import kotlin.test.*

class FleetTableImportTest {
    private val today = LocalDate.of(2026, 12, 15)
    private fun csv(text: String, kind: FleetImportKind, original: FleetBook = FleetBook()): FleetImportPlan =
        FleetTableImport.plan(listOf(FleetTableImport.csv(text.toByteArray(), "test.csv")), kind, original, today)

    @Test fun csvSupportsQuotedNotesLeadingZerosAndExcelSeparatorHint() {
        val result = csv("\uFEFFsep=;\r\nСерийный номер;Модель;Ёмкость, мА·ч;Циклы;Примечание\r\n0007;6S;5 000;12;\"Тест; строка\nс \"\"кавычками\"\"\"\r\n",
            FleetImportKind.BATTERIES)
        assertEquals(1, result.added)
        val b = result.resulting.batteries.single()
        assertEquals("0007", b.serial)
        assertEquals(5000, b.capacityMah)
        assertEquals(12, b.initialCycles)
        assertEquals("Тест; строка\nс \"кавычками\"", b.note)
    }

    @Test fun csvAcceptsCyrillicWindowsEncodingAndTab() {
        val sheet = FleetTableImport.csv("Бортовой номер\tМодель\tИдентификатор\n001\tБорт\t00012\n"
            .toByteArray(Charset.forName("windows-1251")), "Совместимость.csv")
        val result = FleetTableImport.plan(listOf(sheet), FleetImportKind.AIRCRAFT, FleetBook(), today)
        assertEquals("00012", result.resulting.aircraft.single().identifier)
    }

    @Test fun importsDatesAndOptionalFieldsWithoutAssumingResource() {
        val result = csv("Серийный номер,Модель,Дата отсчёта ресурса,Срок службы,Статус\n001,TB65,30.11.2026,12,Карантин\n002,4S,,,\n", FleetImportKind.BATTERIES)
        assertEquals(2, result.added)
        val a = result.resulting.batteries.first()
        assertEquals(BatteryState.QUARANTINE, a.state)
        assertEquals(LocalDate.of(2027, 11, 30), result.resulting.resource(a, today).due)
        assertNull(result.resulting.batteries.last().cycleLimit)
    }

    @Test fun reimportDoesNotOverwriteCardsOrJournal() {
        val text = "Серийный номер;Модель;Циклы\nX1;TB65;9\n"
        val first = csv(text, FleetImportKind.BATTERIES).resulting
        val b = first.batteries.single()
        val withWork = first.withOperation(FleetOperation("w", b.id, today, BatteryWork.FLIGHT, null, "", 5, 0, ""), today)
        val again = csv(text.replace(";9", ";10"), FleetImportKind.BATTERIES, withWork)
        assertEquals(0, again.added)
        assertEquals(1, again.duplicates)
        assertEquals(withWork, again.resulting)
    }

    @Test fun detectsBothAircraftKeysAndUpdatesExistingOptionalIdentifierOnlyByEditing() {
        val text = "Бортовой номер (учётный номер);Модель;Идентификатор\n001;БВС;ABC\n002;БВС;abc\n001;БВС 2;YY\n003;БВС;\n"
        val r = csv(text, FleetImportKind.AIRCRAFT)
        assertEquals(2, r.added)
        assertEquals(2, r.duplicates)
        val a = r.resulting.aircraft.first()
        assertEquals(a.id, r.resulting.withAircraft(a.copy(identifier = "NEW")).aircraft.single { it.tail == "001" }.id)
        assertFailsWith<IllegalArgumentException> { r.resulting.withAircraft(r.resulting.aircraft.last().copy(identifier = "abc")) }
    }

    @Test fun invalidRowsAreSkippedWithNumbersAndWrongTableIsRejected() {
        val r = csv("Парк\nБортовой номер;Модель;Статус\n01;Модель;нет статуса\n02;Модель;В парке\n03;;В парке\n", FleetImportKind.AIRCRAFT)
        assertEquals(1, r.added)
        assertEquals(2, r.rejected)
        assertEquals(listOf(3, 5), r.issues.map { it.row })
        assertFailsWith<IllegalArgumentException> { csv("Бортовой номер;Модель\n01;Модель", FleetImportKind.BATTERIES) }
    }

    @Test fun badQuoteAndDuplicateHeadersAreRejected() {
        assertFailsWith<IllegalArgumentException> { csv("Серийный номер;Модель\n001;\"bad", FleetImportKind.BATTERIES) }
        assertFailsWith<IllegalArgumentException> { csv("Серийный номер;SN;Модель\n001;002;6S", FleetImportKind.BATTERIES) }
    }

    @Test fun mixedWorkbookOnlyImportsTheSelectedType() {
        val sheets = listOf(FleetTable("Борты", listOf(listOf("Бортовой номер", "Модель"), listOf("007", "Борт"))),
            FleetTable("АКБ", listOf(listOf("Серийный номер", "Модель"), listOf("011", "6S"))))
        val r = FleetTableImport.plan(sheets, FleetImportKind.BATTERIES, FleetBook(), today)
        assertTrue(r.resulting.aircraft.isEmpty())
        assertEquals("011", r.resulting.batteries.single().serial)
    }
}
