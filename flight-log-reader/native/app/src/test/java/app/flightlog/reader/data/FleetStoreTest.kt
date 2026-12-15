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
            listOf(FleetAircraft("a", "БВС-03", "Борт", AircraftState.SERVICE, identifier = "FLEET-03")),
            listOf(
                FleetOperation("w", "one", d, BatteryWork.FLIGHT, "a", "Рейс 001", 18, 0, ""),
                FleetOperation("y", "two", d, BatteryWork.CHECK, null, "", 3, 0, "Осмотр"),
            ),
        )
        assertEquals(book, FleetStore.decode(JSONObject(FleetStore.encode(book).toString())))
    }

    @Test fun oldAircraftCardKeepsTheSameIdAndHasAnEmptyIdentifier() {
        val old = JSONObject("""{"schema":1,"batteries":[],"aircraft":[{"id":"stable","tail":"017","model":"X","state":"ACTIVE","note":""}],"operations":[]}""")
        val item = FleetStore.decode(old).aircraft.single()
        assertEquals("stable", item.id)
        assertEquals("017", item.tail)
        assertEquals("", item.identifier)
    }

    @Test fun emptyFleetRoundTrips() {
        assertEquals(FleetBook(), FleetStore.decode(JSONObject(FleetStore.encode(FleetBook()).toString())))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownSchemaCannotSilentlyReplaceSavedData() {
        FleetStore.decode(JSONObject().put("schema", 2))
    }
}
