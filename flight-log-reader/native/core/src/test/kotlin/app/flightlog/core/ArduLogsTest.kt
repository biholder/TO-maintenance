package app.flightlog.core

import kotlin.test.*
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException

class ArduLogsTest {
    // Independent bit-wise CRC, mixed protocol versions and fragmented USB reads.
    private fun packet(id: Int, extra: Int, data: ByteArray, v2: Boolean = false): ByteArray {
        val size = data.size.toByte()
        val bytes = (if (v2) byteArrayOf(-3, size, 0, 0, 0, 42, 1, id.toByte(), 0, 0)
            else byteArrayOf(-2, size, 0, 42, 1, id.toByte())) + data
        var crc = 65535
        for (value in bytes.drop(1) + extra.toByte()) {
            crc = crc xor (value.toInt() and 255)
            repeat(8) { crc = (crc ushr 1) xor if (crc and 1 == 1) 0x8408 else 0 }
        }
        return bytes + byteArrayOf(crc.toByte(), (crc shr 8).toByte())
    }

    private val heart = packet(0, 50, byteArrayOf(0,0,0,0,2,3,0,3,3))
    private val entry = packet(118, 56, ByteArray(14).le().putInt(0).putInt(92)
        .putShort(1).putShort(1).putShort(1).array())
    private val log = SavedLog(1, 92, 0)
    private val first = packet(120, 134, ByteArray(97).le().putInt(0).putShort(1)
        .put(90).put(0xa3.toByte()).put(0x95.toByte()).array())
    private val last = packet(120, 134, byteArrayOf(90,0,0,0,1,0,2,7), true)

    private class Link(val bytes: ByteArray, val detach: Boolean = false) : LogPort {
        var cursor = 0
        var clock = 0L
        val sent = mutableListOf<Int>()
        override fun read(buffer: ByteArray): Int {
            if (cursor == bytes.size) {
                clock += 1000
                return if (detach) -1 else 0
            }
            buffer[0] = bytes[cursor++]
            return 1
        }
        override fun send(packet: ByteArray) {
            sent.add(packet[5].toInt())
            assertEquals(42, packet[packet.size - 4].toInt())
            assertEquals(1, packet[packet.size - 3].toInt())
        }
        fun reader(cancel: Boolean = false) = ArduLogs(this, {
            if (cancel && cursor == bytes.size) throw CancellationException()
        }, { clock })
    }

    private val pxHeart = packet(0,50,byteArrayOf(0,0,0,0,2,12,0,3,3),true)
    private fun pxEntry(size: Int) = packet(118,56,ByteArray(14).le().putInt(0).putInt(size)
        .putShort(0).putShort(1).putShort(0).array(),true)

    @Test fun px4Viewer() {
        val sample = ULogTest().file()
        val bytes = try { sample.readBytes() } finally { sample.delete() }
        val prefix = pxHeart + pxEntry(bytes.size)
        val selected = Link(prefix).reader().list().single()
        assertEquals("PX4-0.ulg", selected.filename)
        val wire = java.io.ByteArrayOutputStream()
        wire.write(prefix)
        for (i in bytes.indices step 90) {
            val n = minOf(90, bytes.size-i)
            wire.write(packet(120,134,ByteArray(97).le().putInt(i).putShort(0).put(n.toByte())
                .put(bytes,i,n).array(),true))
        }
        val file = File.createTempFile("px4", ".ulg")
        try {
            Link(wire.toByteArray()).reader().download(selected,file) {}
            assertContentEquals(bytes,file.readBytes())
            assertEquals(LogFormat.ULOG,LogReader.detect(selected.filename,LogReader.head(file)))
            assertEquals("PX4",LogReader.read(file).log.vehicle.autopilot)
        } finally { file.delete() }
    }

    @Test fun rejectWrongFormatAndChangedController() {
        val link = Link(pxHeart + pxEntry(90) + packet(120,134,ByteArray(97).le()
            .putInt(0).putShort(0).put(90).put(-93).put(-107).array()))
        val file = File.createTempFile("bad", ".part")
        val saved = SavedLog(0,90,0,true)
        assertFailsWith<IllegalStateException> { link.reader().download(saved,file) {} }
        assertFalse(file.exists())
        val changed = Link(heart + entry)
        assertFailsWith<IllegalStateException> { changed.reader().download(log.copy(px4=true),file) {} }
        assertEquals(listOf(117,122),changed.sent)
    }

    @Test fun listing() {
        val link = Link(heart + entry)
        assertEquals(listOf(log), link.reader().list())
        assertEquals(listOf(117,122), link.sent)
    }

    @Test fun complete() {
        val file = File.createTempFile("usb", ".part")
        try {
            val link = Link(heart + entry + first + last)
            link.reader().download(log, file) { assertEquals(92L, it) }
            assertContentEquals(byteArrayOf(-93,-107) + ByteArray(88) + byteArrayOf(7,0), file.readBytes())
            assertEquals(listOf(117,119,122), link.sent)
        } finally { file.delete() }
    }

    private fun failure(tail: ByteArray, detach: Boolean = false, cancel: Boolean = false): Throwable {
        val link = Link(heart + entry + tail, detach)
        val file = File.createTempFile("usb", ".part")
        val e = assertFails { link.reader(cancel).download(log, file) {} }
        assertFalse(file.exists())
        assertEquals(listOf(117,119,122), link.sent)
        return e
    }

    @Test fun corrupt() {
        val damaged = last.clone()
        damaged[17] = 8
        assertIs<TimeoutException>(failure(first + damaged))
    }
    @Test fun timeout() { assertIs<TimeoutException>(failure(byteArrayOf())) }
    @Test fun detach() { assertIs<IllegalStateException>(failure(first, detach = true)) }
    @Test fun cancelled() { assertIs<CancellationException>(failure(first, cancel = true)) }
    @Test fun incomplete() {
        assertIs<IllegalStateException>(failure(first + packet(120,134,byteArrayOf(90,0,0,0,1,0,1,7),true)))
    }
    @Test fun armed() {
        val link = Link(packet(0,50,byteArrayOf(0,0,0,0,2,3,-128,3,3)))
        assertFailsWith<IllegalStateException> { link.reader().list() }
        assertTrue(link.sent.isEmpty())
    }
}
