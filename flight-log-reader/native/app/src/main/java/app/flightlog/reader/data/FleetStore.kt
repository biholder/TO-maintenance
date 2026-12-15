package app.flightlog.reader.data

import android.content.Context
import android.util.AtomicFile
import app.flightlog.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.time.LocalDate

/** Registry stays independent of imported flight logs. The previous file survives failed writes. */
class FleetStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "fleet-v1.json"))

    fun load(): FleetBook = try {
        decode(JSONObject(file.readFully().toString(Charsets.UTF_8)))
    } catch (e: FileNotFoundException) {
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw e
        FleetBook()
    }

    fun save(book: FleetBook) {
        val bytes = encode(book).toString().toByteArray(Charsets.UTF_8)
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        check(file.readFully().contentEquals(bytes)) { "Не удалось подтвердить запись реестра." }
    }

    companion object {
        internal fun encode(book: FleetBook): JSONObject = JSONObject().put("schema", 1)
            .put("batteries", JSONArray(book.batteries.map { b -> JSONObject()
                .put("id", b.id).put("serial", b.serial).put("model", b.model).put("state", b.state.name)
                .put("commissioned", b.commissioned?.toString()).put("lifeMonths", b.lifeMonths)
                .put("cycleLimit", b.cycleLimit).put("initialCycles", b.initialCycles)
                .put("capacityMah", b.capacityMah).put("note", b.note) }))
            .put("aircraft", JSONArray(book.aircraft.map { a -> JSONObject()
                .put("id", a.id).put("tail", a.tail).put("model", a.model).put("state", a.state.name).put("note", a.note)
                .put("identifier", a.identifier) }))
            .put("operations", JSONArray(book.operations.map { e -> JSONObject()
                .put("id", e.id).put("batteryId", e.batteryId).put("date", e.date.toString())
                .put("kind", e.kind.name).put("aircraftId", e.aircraftId).put("flightRef", e.flightRef)
                .put("minutes", e.minutes).put("cycles", e.cycles).put("note", e.note) }))

        internal fun decode(root: JSONObject): FleetBook {
            require(root.getInt("schema") == 1) { "Версия реестра не поддерживается." }
            return FleetBook(
                root.getJSONArray("batteries").objects { b -> FleetBattery(
                    b.getString("id"), b.getString("serial"), b.getString("model"), BatteryState.valueOf(b.getString("state")),
                    b.stringOrNull("commissioned")?.let(LocalDate::parse), b.intOrNull("lifeMonths"), b.intOrNull("cycleLimit"),
                    b.getInt("initialCycles"), b.intOrNull("capacityMah"), b.getString("note")) },
                root.getJSONArray("aircraft").objects { a -> FleetAircraft(
                    a.getString("id"), a.getString("tail"), a.getString("model"), AircraftState.valueOf(a.getString("state")), a.getString("note"), a.optString("identifier", "")) },
                root.getJSONArray("operations").objects { e -> FleetOperation(
                    e.getString("id"), e.getString("batteryId"), LocalDate.parse(e.getString("date")),
                    BatteryWork.valueOf(e.getString("kind")), e.stringOrNull("aircraftId"), e.getString("flightRef"),
                    e.getInt("minutes"), e.getInt("cycles"), e.getString("note")) },
            )
        }

        private fun JSONObject.intOrNull(key: String) = if (isNull(key)) null else getInt(key)
        private fun JSONObject.stringOrNull(key: String) = if (isNull(key)) null else getString(key)
        private fun <T> JSONArray.objects(read: (JSONObject) -> T): List<T> = List(length()) { read(getJSONObject(it)) }
    }
}
