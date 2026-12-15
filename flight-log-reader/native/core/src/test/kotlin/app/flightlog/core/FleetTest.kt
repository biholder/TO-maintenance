package app.flightlog.core

import java.time.LocalDate
import kotlin.test.*

class FleetTest {
    private val today = LocalDate.of(2026, 12, 15)
    private val battery = FleetBattery("p1", " SN-01 ", "TB65", BatteryState.ACTIVE,
        LocalDate.of(2025, 1, 31), 1, 10, 8, 5880)
    private val aircraft = FleetAircraft("a1", "BVS-01", "Matrice 350", AircraftState.ACTIVE)
    private fun book() = FleetBook().withBattery(battery, today).withAircraft(aircraft)
    private fun flight(id: String = "r1", batteryId: String = "p1") =
        FleetOperation(id, batteryId, today, BatteryWork.FLIGHT, "a1", "F-001", 18, 0, "")

    @Test fun serialsAndTailsAreUniqueAndEditable() {
        val x = book()
        assertEquals("SN-01", x.batteries.single().serial)
        assertFailsWith<IllegalArgumentException> { x.withBattery(battery.copy(id = "p2", serial = " sn-01 "), today) }
        assertFailsWith<IllegalArgumentException> { x.withAircraft(aircraft.copy(id = "a2", tail = " bvs-01 ")) }
        assertEquals(1, x.withBattery(battery.copy(state = BatteryState.STORAGE), today).batteries.size)
        assertEquals(AircraftState.SERVICE, x.withAircraft(aircraft.copy(state = AircraftState.SERVICE)).aircraft.single().state)
    }

    @Test fun calendarAndCycleLimitsAreIndependentAndInclusive() {
        val x = book()
        val due = LocalDate.of(2025, 2, 28)
        val b = x.batteries.single()
        assertEquals(due, x.resource(b, due.minusDays(1)).due)
        assertFalse(x.resource(b, due.minusDays(1)).limitReached)
        assertTrue(x.resource(b, due).dateReached)
        val cycle = flight().copy(kind = BatteryWork.CYCLE, cycles = 2, minutes = 0)
        val r = x.withOperation(cycle, today).resource(b, due.minusDays(1))
        assertEquals(10L, r.cycles)
        assertTrue(r.cycleReached)
        assertFalse(r.dateReached)
    }

    @Test fun unknownLimitsStayUnknown() {
        val b = battery.copy(commissioned = null, lifeMonths = null, cycleLimit = null)
        val r = FleetBook().withBattery(b, today).resource(b, today)
        assertNull(r.due)
        assertFalse(r.limitReached)
        assertFailsWith<IllegalArgumentException> { book().withBattery(b.copy(lifeMonths = 12), today) }
        assertFailsWith<IllegalArgumentException> { book().withBattery(b.copy(cycleLimit = 0), today) }
    }

    @Test fun workDoesNotInferCyclesAndEditsDoNotDoubleCount() {
        val x = book().withOperation(flight(), today)
        assertEquals(8L, x.resource(battery, today).cycles)
        assertEquals(18L, x.resource(battery, today).minutes)
        val edited = x.withOperation(flight().copy(minutes = 20, cycles = 1), today)
        assertEquals(1, edited.operations.size)
        assertEquals(20L, edited.resource(battery, today).minutes)
        assertEquals(9L, edited.resource(battery, today).cycles)
    }

    @Test fun pairedPacksCanShareASortieButDuplicateEntryCannot() {
        val x = book().withBattery(battery.copy(id = "p2", serial = "SN-02"), today)
            .withOperation(flight(), today)
        assertFailsWith<IllegalArgumentException> { x.withOperation(flight("r2").copy(flightRef = " f-001 "), today) }
        val paired = x.withOperation(flight("r2", "p2"), today)
        assertEquals(2, paired.operations.size)
        assertEquals(18L, paired.resource(paired.batteries.last(), today).minutes)
    }

    @Test fun rejectsBadReferencesDatesAndQuantities() {
        val x = book()
        assertFailsWith<IllegalArgumentException> { x.withOperation(flight(batteryId = "missing"), today) }
        assertFailsWith<IllegalArgumentException> { x.withOperation(flight().copy(aircraftId = "missing"), today) }
        assertFailsWith<IllegalArgumentException> { x.withOperation(flight().copy(date = today.plusDays(1)), today) }
        assertFailsWith<IllegalArgumentException> { x.withOperation(flight().copy(minutes = 0), today) }
        assertFailsWith<IllegalArgumentException> { x.withOperation(flight().copy(cycles = -1), today) }
        assertFailsWith<IllegalArgumentException> { x.withOperation(flight().copy(kind = BatteryWork.CYCLE), today) }
        assertFailsWith<IllegalArgumentException> {
            x.withOperation(flight(), today).withBattery(battery.copy(id = "p2", serial = "SN-02"), today)
                .withOperation(flight(batteryId = "p2"), today)
        }
    }

    @Test fun statusDoesNotEraseHistory() {
        val x = book().withOperation(flight(), today).withBattery(battery.copy(state = BatteryState.RETIRED), today)
        assertEquals(1, x.operations.size)
        assertEquals(BatteryState.RETIRED, x.batteries.single().state)
        assertFailsWith<IllegalArgumentException> { x.withOperation(flight("r2").copy(flightRef = "F-002"), today) }
        assertEquals(2, x.withOperation(flight("r2").copy(flightRef = "F-002", note = "Историческая запись"), today).operations.size)
    }
}
