package app.flightlog.reader.screens

import android.app.PendingIntent
import android.content.*
import android.hardware.usb.*
import android.os.Build
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.flightlog.core.ArduLogs
import app.flightlog.core.LogPort
import app.flightlog.core.SavedLog
import app.flightlog.reader.AppViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*

private data class Port(val device: UsbDevice, val control: UsbInterface, val data: UsbInterface)

private fun ports(manager: UsbManager) = manager.deviceList.values.flatMap { d ->
    val interfaces = List(d.interfaceCount) { d.getInterface(it) }
    interfaces.zipWithNext().mapNotNull { (control, data) ->
        if (control.interfaceClass == UsbConstants.USB_CLASS_COMM && control.interfaceSubclass == 2 &&
            data.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) Port(d, control, data) else null
    }
}

private suspend fun permission(ctx: Context, manager: UsbManager, device: UsbDevice) {
    if (manager.hasPermission(device)) return
    val result = CompletableDeferred<Unit>()
    val action = ctx.packageName + ".USB." + UUID.randomUUID()
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == action) result.complete(Unit)
        }
    }
    val token = PendingIntent.getBroadcast(ctx, 0, Intent(action).setPackage(ctx.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
    if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
    else ctx.registerReceiver(receiver, IntentFilter(action))
    try {
        manager.requestPermission(device, token)
        check(withTimeoutOrNull(60000) { result.await() } != null && manager.hasPermission(device)) {
            "Нет разрешения Android на доступ к USB"
        }
    } finally {
        ctx.unregisterReceiver(receiver)
        token.cancel()
    }
}

private fun <R> Port.connected(manager: UsbManager, run: (LogPort) -> R): R {
    fun endpoint(direction: Int) = List(data.endpointCount) { data.getEndpoint(it) }
        .firstOrNull { it.direction == direction && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        ?: error("Несовместимый порт CDC ACM")
    val input = endpoint(UsbConstants.USB_DIR_IN)
    val output = endpoint(UsbConstants.USB_DIR_OUT)
    val usb = manager.openDevice(device) ?: error("Не удалось открыть USB")
    val claimed = mutableListOf<UsbInterface>()
    try {
        for (iface in listOf(control, data)) {
            check(usb.claimInterface(iface, true)) { "Порт USB занят" }
            claimed.add(iface)
        }
        // CDC SET_LINE_CODING, 115200 8N1. Do not toggle reset/control lines.
        val coding = byteArrayOf(0, 0xc2.toByte(), 1, 0, 0, 0, 8)
        check(usb.controlTransfer(0x21, 0x20, 0, control.id, coding, 7, 500) == 7) {
            "Порт не поддерживает настройку CDC ACM"
        }
        return run(object : LogPort {
            override fun send(packet: ByteArray) {
                check(usb.bulkTransfer(output, packet, packet.size, 500) == packet.size) {
                    "USB отключён или запрос не отправлен"
                }
            }
            override fun read(buffer: ByteArray): Int {
                val n = usb.bulkTransfer(input, buffer, input.maxPacketSize, 180)
                if (n < 0) check(manager.deviceList[device.deviceName]?.deviceId == device.deviceId) {
                    "Устройство USB отключено"
                }
                return n.coerceAtLeast(0)
            }
        })
    } finally {
        claimed.asReversed().forEach { runCatching { usb.releaseInterface(it) } }
        usb.close()
    }
}

@Composable
internal fun UsbImport(vm: AppViewModel) {
    val context = LocalContext.current
    val manager = context.getSystemService(UsbManager::class.java)
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<Port>?>(null) }
    var selected by remember { mutableStateOf<Port?>(null) }
    var logs by remember { mutableStateOf(emptyList<SavedLog>()) }
    var status by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }

    fun fetch(port: Port, log: SavedLog? = null) {
        if (job != null) return
        job = scope.launch(start = CoroutineStart.LAZY) {
            var temp: File? = null
            try {
                status = "Ожидание разрешения USB…"
                permission(context, manager, port.device)
                status = "Ожидание PX4 / ArduPilot…"
                val result = withContext(Dispatchers.IO) {
                    check(manager.deviceList[port.device.deviceName]?.deviceId == port.device.deviceId) {
                        "Подключите плату заново и обновите список"
                    }
                    port.connected(manager) { link ->
                        val reader = ArduLogs(link, { ensureActive() })
                        if (log == null) reader.list() else {
                            check(context.cacheDir.usableSpace > log.size + 1048576) { "Недостаточно памяти" }
                            val file = File.createTempFile("otg-", ".part", context.cacheDir)
                            temp = file
                            reader.download(log, file) { bytes ->
                                status = "Журнал №${log.id} · ${bytes * 100 / log.size}%"
                            }
                            emptyList()
                        }
                    }
                }
                ensureActive()
                if (log == null) {
                    selected = port
                    logs = result
                    status = if (logs.isEmpty()) "Нет сохранённых журналов" else "Выберите завершённый журнал"
                } else {
                    vm.importUsb(checkNotNull(temp), log)
                    temp = null
                }
            } catch (e: CancellationException) {
                status = "Загрузка отменена"
                throw e
            } catch (e: Exception) {
                status = e.message ?: "Ошибка чтения USB"
            } finally {
                temp?.delete()
                job = null
            }
        }
        job?.start()
    }

    SourceRow("USB", "PX4 и ArduPilot по USB-OTG", "ULog / DataFlash · CDC ACM · только после остановки записи и Disarm", enabled = job == null) {
        if (job == null) {
            selected = null
            logs = emptyList()
            devices = manager?.let { ports(it) }.orEmpty()
            status = if (devices.isNullOrEmpty()) "Нет CDC ACM. Проверьте OTG и кабель передачи данных."
                else "Выберите порт. Запрос списка может приостановить запись."
        }
    }
    if (devices == null) return
    SourceRow(if (job == null) "↻" else "×", status,
        if (job == null) "Обновить устройства" else "Отменить") {
        if (job != null) job?.cancel() else {
            selected = null
            logs = emptyList()
            devices = manager?.let { ports(it) }.orEmpty()
            status = if (devices.isNullOrEmpty()) "Нет устройств CDC ACM" else "Выберите порт после остановки записи"
        }
    }
    if (job != null) return
    if (selected == null) devices.orEmpty().forEach { port ->
        SourceRow("USB", port.device.productName ?: "CDC ACM",
            "Устройство ${port.device.deviceId} · порт ${port.control.id} · получить список") { fetch(port) }
    } else LazyColumn(Modifier.heightIn(max = 260.dp)) {
        items(logs) { log ->
            val date = if (log.utc > 946684800) android.text.format.DateFormat.format("dd.MM.yyyy HH:mm", log.utc * 1000L)
                else "Без даты"
            SourceRow(log.extension.uppercase(), "№${log.id} · $date", "${log.size} байт · скачать и открыть") {
                fetch(checkNotNull(selected), log)
            }
        }
    }
}
