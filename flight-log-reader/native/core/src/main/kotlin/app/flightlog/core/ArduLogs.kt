package app.flightlog.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeoutException

interface LogPort {
    /** Returns zero on short timeout and throws on detach. */
    fun read(buffer: ByteArray): Int
    fun send(packet: ByteArray)
}

data class SavedLog(val id: Int, val size: Long, val utc: Long, val px4: Boolean = false) {
    val source get() = if (px4) "PX4" else "ArduPilot"
    val extension get() = if (px4) "ulg" else "bin"
    val filename get() = "$source-$id.$extension"
}

internal fun ByteArray.le() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
internal fun crcMav(bytes: ByteArray, end: Int, extra: Int): Int {
    var crc = 65535
    for (i in 1..end) {
        val b = if (i == end) extra else bytes[i].toInt()
        val x = (crc xor b) and 255
        val t = (x xor (x shl 4)) and 255
        crc = (crc ushr 8) xor (t shl 8) xor (t shl 3) xor (t ushr 4)
    }
    return crc
}

class ArduLogs(
    private val port: LogPort,
    private val checkActive: () -> Unit,
    private val millis: () -> Long = { System.nanoTime() / 1000000 }
) {
    private val buffer = ByteArray(16384)
    private var pos = 0
    private var length = 0
    private var px4 = false
    private var system = 0
    private var sequence = 0

    private fun byte(deadline: Long): Int {
        while (pos == length) {
            checkActive()
            if (millis() >= deadline) throw TimeoutException("Нет ответа PX4 или ArduPilot. Проверьте USB и режим MAVLink.")
            length = port.read(buffer)
            check(length in 0..buffer.size) { "USB отключён" }
            pos = 0
        }
        return buffer[pos++].toInt() and 255
    }

    // MAVLink 1 and 2. Restore trailing zeroes only after validating wire CRC.
    private fun receive(expected: Int, deadline: Long): ByteBuffer {
        while (true) {
            val magic = byte(deadline)
            if (magic != 253 && magic != 254) continue
            val v2 = magic == 253
            val header = if (v2) 10 else 6
            val len = byte(deadline)
            val end = header + len
            val frame = ByteArray(end + 2)
            frame[1] = len.toByte()
            for (i in 2 until frame.size) frame[i] = byte(deadline).toByte()
            fun u(i: Int) = frame[i].toInt() and 255
            if (v2 && u(2) and 1 != 0) repeat(13) { byte(deadline) }
            val src = u(if (v2) 5 else 3)
            if (src == 0 || (system != 0 && src != system) || u(if (v2) 6 else 4) != 1) continue
            if (v2 && (u(8) != 0 || u(9) != 0)) continue
            val id = u(if (v2) 7 else 5)
            if (id != expected && id != 0) continue
            val (extra, size) = when (id) {
                0 -> 50 to 9
                118 -> 56 to 14
                120 -> 134 to 97
                else -> continue
            }
            if (len !in 1..size || (!v2 && len != size)) continue
            if (crcMav(frame, end, extra) != u(end) + 256 * u(end + 1)) continue
            check(!v2 || u(2) == 0) { "Подписанный или несовместимый MAVLink не поддерживается" }
            val data = frame.copyOfRange(header, end).copyOf(size)
            if (id == 0) {
                val autopilot = data[5].toInt()
                if (autopilot != 3 && autopilot != 12) continue
                check(system == 0 || px4 == (autopilot == 12)) { "Контроллер изменился" }
                px4 = autopilot == 12
                check(data[6].toInt() and 128 == 0) { "Сначала снимите борт с охраны (Disarm)" }
                system = src
                if (expected != 0) continue
            }
            return data.le()
        }
    }

    private enum class Request(val id: Int, val extra: Int) {
        LIST(117, 128), DATA(119, 116), END(122, 203)
    }

    private fun request(type: Request, fields: ByteArray = byteArrayOf()) {
        val payload = fields + byteArrayOf(system.toByte(), 1)
        val frame = byteArrayOf(0xfe.toByte(), payload.size.toByte(), sequence++.toByte(),
            255.toByte(), 190.toByte(), type.id.toByte()) + payload + ByteArray(2)
        frame.le().putShort(frame.size - 2, crcMav(frame, frame.size - 2, type.extra).toShort())
        port.send(frame)
    }

    private fun <R> session(block: () -> R): R {
        system = 0
        receive(0, millis() + 8000)
        try {
            checkActive()
            return block()
        } finally {
            request(Request.END)
        }
    }

    private fun entries(start: Int, end: Int): List<SavedLog> {
        request(Request.LIST, ByteArray(4).le().putShort(start.toShort()).putShort(end.toShort()).array())
        val logs = linkedMapOf<Int, SavedLog>()
        val deadline = millis() + 60000
        while (true) {
            val b = receive(118, minOf(deadline, millis() + 5000))
            val count = b.getShort(10).toInt() and 65535
            if (count == 0) return emptyList()
            val id = b.getShort(8).toInt() and 65535
            if (id in start..end) logs[id] = SavedLog(id, b.getInt(4).toLong() and 0xffffffffL,
                b.getInt(0).toLong() and 0xffffffffL, px4)
            if (logs.size == minOf(count, end - start + 1)) return logs.values.sortedByDescending { it.id }
        }
    }

    fun list(): List<SavedLog> = session { entries(0, 65535).filter { it.size > 0 } }

    fun download(log: SavedLog, target: File, progress: (Long) -> Unit) {
        require(log.size > 0 && target.length() == 0L)
        try {
            session {
                // PX4 builds the log index from zero. Drain the entire listing before DATA.
                val current = if (px4) entries(0, 65535) else entries(log.id, log.id)
                check(current.firstOrNull { it.id == log.id } == log) { "Журнал изменился. Обновите список." }
                var offset = 0L
                target.outputStream().buffered().use { out ->
                    while (offset < log.size) {
                        checkActive()
                        val count = minOf(90 * 128L, log.size - offset)
                        val limit = offset + count
                        request(Request.DATA, ByteArray(10).le().putInt(offset.toInt())
                            .putInt(count.toInt()).putShort(log.id.toShort()).array())
                        while (offset < limit) {
                            val b = receive(120, millis() + 4000)
                            check((b.getShort(4).toInt() and 65535) == log.id &&
                                (b.getInt(0).toLong() and 0xffffffffL) == offset) { "Нарушен порядок блоков USB" }
                            val n = b.get(6).toInt()
                            check(n.toLong() == minOf(90L, limit - offset)) { "Журнал получен не полностью" }
                            out.write(b.array(), 7, n)
                            offset += n
                        }
                        progress(offset)
                    }
                }
                checkActive()
                check(target.length() == log.size && target.inputStream().use {
                    if (px4) log.size >= 16 && ULog.looksLike(java.io.DataInputStream(it).let { stream -> ByteArray(8).also { stream.readFully(it) } })
                    else it.read() == 0xa3 && it.read() == 0x95
                }) { "Неверный формат журнала. Шифрованные файлы не поддерживаются" }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }
}
