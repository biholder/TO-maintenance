package app.flightlog.core

import java.time.LocalDate

enum class BatteryState(val title: String) {
    ACTIVE("В работе"), STORAGE("Хранение"), QUARANTINE("Карантин"), RETIRED("Списан"),
}

enum class AircraftState(val title: String) {
    ACTIVE("В парке"), SERVICE("На обслуживании"), RETIRED("Выведен"),
}

enum class BatteryWork(val title: String) {
    FLIGHT("Полёт"), CYCLE("Заряд-разряд"), CHECK("Проверка"), OTHER("Прочее"),
}

data class FleetAircraft(
    val id: String, val tail: String, val model: String, val state: AircraftState, val note: String = "",
    val identifier: String = "",
)

data class FleetBattery(
    val id: String, val serial: String, val model: String, val state: BatteryState,
    val commissioned: LocalDate?, val lifeMonths: Int?, val cycleLimit: Int?, val initialCycles: Int,
    val capacityMah: Int?, val note: String = "",
)

/** One entry is one battery's work record, never an imported flight or an inferred charge cycle. */
data class FleetOperation(
    val id: String, val batteryId: String, val date: LocalDate, val kind: BatteryWork,
    val aircraftId: String?, val flightRef: String, val minutes: Int, val cycles: Int, val note: String,
)

data class FleetBook(
    val batteries: List<FleetBattery> = emptyList(),
    val aircraft: List<FleetAircraft> = emptyList(),
    val operations: List<FleetOperation> = emptyList(),
) {
    fun withBattery(b: FleetBattery, today: LocalDate): FleetBook {
        val x = b.copy(serial = b.serial.trim(), model = b.model.trim(), note = b.note.trim())
        require(x.serial.isNotEmpty() && x.model.isNotEmpty()) { "Укажите серийный номер и модель АКБ." }
        require(batteries.none { it.id != x.id && it.serial.equals(x.serial, ignoreCase = true) }) { "АКБ с таким серийным номером уже есть." }
        require(x.initialCycles in 0..1_000_000) { "Начальные циклы: от 0 до 1 000 000." }
        require(x.cycleLimit == null || x.cycleLimit in 1..1_000_000) { "Лимит циклов должен быть от 1 до 1 000 000." }
        require(x.lifeMonths == null || x.lifeMonths in 1..1200) { "Срок службы: от 1 до 1200 месяцев." }
        require(x.lifeMonths == null || x.commissioned != null) { "Для календарного ресурса укажите дату отсчёта." }
        require(x.commissioned == null || (x.commissioned.year in 1900..9999 && !x.commissioned.isAfter(today))) { "Дата отсчёта не может быть в будущем или раньше 1900 года." }
        require(x.capacityMah == null || x.capacityMah > 0) { "Ёмкость должна быть больше нуля." }
        return copy(batteries = batteries.filterNot { it.id == x.id } + x)
    }

    fun withAircraft(a: FleetAircraft): FleetBook {
        val x = a.copy(tail = a.tail.trim(), model = a.model.trim(), note = a.note.trim(), identifier = a.identifier.trim())
        require(x.tail.isNotEmpty() && x.model.isNotEmpty()) { "Укажите бортовой номер и модель БВС." }
        require(aircraft.none { it.id != x.id && it.tail.equals(x.tail, ignoreCase = true) }) { "Борт с таким номером уже есть." }
        require(x.identifier.isEmpty() || aircraft.none { it.id != x.id && it.identifier.equals(x.identifier, ignoreCase = true) }) {
            "Борт с таким идентификатором уже есть."
        }
        return copy(aircraft = aircraft.filterNot { it.id == x.id } + x)
    }

    fun withOperation(op: FleetOperation, today: LocalDate): FleetBook {
        val x = op.copy(flightRef = op.flightRef.trim(), note = op.note.trim())
        val battery = batteries.firstOrNull { it.id == x.batteryId } ?: throw IllegalArgumentException("АКБ не найдена.")
        val previous = operations.firstOrNull { it.id == x.id }
        require(previous == null || previous.batteryId == x.batteryId) { "Нельзя перенести запись на другую АКБ." }
        require(x.aircraftId == null || aircraft.any { it.id == x.aircraftId }) { "Борт не найден." }
        require(x.date.year in 1900..9999 && !x.date.isAfter(today)) { "Дата работы не может быть в будущем или раньше 1900 года." }
        require(x.minutes in 0..1440 && x.cycles in 0..10_000) { "Проверьте минуты (0–1440) и циклы (0–10 000)." }
        require(x.kind != BatteryWork.FLIGHT || x.minutes > 0) { "Для полёта укажите длительность." }
        require(x.kind != BatteryWork.CYCLE || x.cycles > 0) { "Для заряд-разряда укажите число циклов." }
        require(x.kind != BatteryWork.FLIGHT || previous != null || battery.state !in setOf(BatteryState.QUARANTINE, BatteryState.RETIRED) ||
            x.note.isNotEmpty()) { "Для записи о полёте АКБ в карантине или списанной укажите пояснение." }
        // Explicit reference, scoped to aircraft/day, catches duplicate entries for one pack.
        // Another pack from the same flight may use the same reference.
        require(x.kind != BatteryWork.FLIGHT || x.flightRef.isEmpty() || operations.none {
            it.id != x.id && it.batteryId == x.batteryId && it.kind == BatteryWork.FLIGHT &&
                it.date == x.date && it.aircraftId == x.aircraftId && it.flightRef.equals(x.flightRef, ignoreCase = true)
        }) { "Для этой АКБ такой полёт уже записан." }
        return copy(operations = operations.filterNot { it.id == x.id } + x)
    }

    fun resource(b: FleetBattery, today: LocalDate): BatteryResource {
        val work = operations.filter { it.batteryId == b.id }
        val cycles = b.initialCycles.toLong() + work.sumOf { it.cycles.toLong() }
        val end = b.lifeMonths?.let { b.commissioned?.plusMonths(it.toLong()) }
        return BatteryResource(cycles, end, work.sumOf { it.minutes.toLong() },
            b.cycleLimit?.let { cycles >= it } ?: false, end?.let { !today.isBefore(it) } ?: false)
    }
}

data class BatteryResource(
    val cycles: Long, val due: LocalDate?, val minutes: Long, val cycleReached: Boolean, val dateReached: Boolean,
) {
    val limitReached: Boolean get() = cycleReached || dateReached
}
