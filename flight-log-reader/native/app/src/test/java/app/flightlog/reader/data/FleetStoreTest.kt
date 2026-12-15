package app.flightlog.reader.data

import app.flightlog.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class FleetStoreTest {
    @Test fun roundTripWithUnicodeOptionalValuesAndLinks() {
        val d = LocalDate.of(2026, 12, 15)
        val book = FleetBook(
            listOf(
                FleetBattery("one", "АБ-001", "6S", BatteryState.QUARANTINE, d, 36, 500, 48, 6500, "Испытание"),
                FleetBattery("two", "АБ-002", "4S", BatteryState.STORAGE, null, null, null, 0, null)
            ),
            listOf(FleetAircraft("a", "БВС-03", "Борт", AircraftState.SERVICE)),
            listOf(
                FleetOperation("w", "one", d, BatteryWork.FLIGHT, "a", "Рейс 001", 18, 0, ""),
                FleetOperation("y", "two", d, BatteryWork.CHECK, null, "", 3, 0, "Осмотр"),
            ),
        )
        assertEquals(book, FleetStore.decode(JSONObject(FleetStore.encode(book).toString())))
    }

    @Test fun emptyFleetRoundTrips() {
        assertEquals(FleetBook(), FleetStore.decode(JSONObject(FleetStore.encode(FleetBook()).toString())))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownSchemaCannotSilentlyReplaceSavedData() {
        FleetStore.decode(JSONObject().put("schema", 2))
    }
}
