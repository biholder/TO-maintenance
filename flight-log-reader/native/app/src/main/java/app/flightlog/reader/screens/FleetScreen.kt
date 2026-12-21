package app.flightlog.reader.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.flightlog.core.*
import app.flightlog.reader.data.FleetViewModel
import app.flightlog.reader.ui.*
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

@Composable
fun FleetScreen(vm: FleetViewModel, back: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("fleet_layout", 0) }
    var grid by remember { mutableStateOf(prefs.getBoolean("grid", true)) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("") }
    val book = vm.book
    val current = book?.batteries?.firstOrNull { it.id == selected }
    val today = LocalDate.now()
    var pickedKind by rememberSaveable { mutableStateOf(FleetImportKind.BATTERIES.name) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { vm.clearError(); vm.readImport(uri, FleetImportKind.valueOf(pickedKind)) }
    }

    fun form(kind: String, id: String? = null) {
        vm.clearError()
        editId = id
        editor = kind
    }
    fun close() { editor = null; editId = null; vm.clearError() }

    androidx.activity.compose.BackHandler(enabled = current != null) { selected = null }
    Column(Modifier.fillMaxSize()) {
        Segmented(listOf("Логи", "Парк БВС"), 1, { if (it == 0) back() },
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp).fillMaxWidth())
        if (current == null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                T("Парк БВС", Type.h1, modifier = Modifier.weight(1f))
                val action = if (grid) "Список" else "Сетка"
                Row(Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Показать: $action" }
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                        grid = !grid
                        prefs.edit().putBoolean("grid", grid).apply()
                    }.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        repeat(if (grid) 3 else 2) {
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                repeat(if (grid) 1 else 2) {
                                    val shape = if (grid) Modifier.size(16.dp, 3.dp) else Modifier.size(7.dp)
                                    Box(shape.background(tk.act))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    T(action, Type.body(14.sp), tk.act)
                }
            }
            Segmented(listOf("АКБ", "Борты"), tab, { tab = it; query = ""; filter = "" },
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth())
        }
        when {
            vm.readError -> Column(Modifier.padding(16.dp)) {
                T("Не удалось открыть реестр. Данные не перезаписаны.", Type.body(15.sp), tk.cr)
                Spacer(Modifier.height(8.dp))
                SecondaryButton("Повторить", vm::reload)
            }
            book == null -> T("Загрузка реестра…", Type.body(15.sp), tk.mu, Modifier.padding(16.dp))
            current != null -> {
                BatteryDetails(book, current, today, { selected = null }, { form("battery", current.id) },
                    { form("operation") }, { form("operation", it) }, Modifier.weight(1f))
            }
            else -> {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    FleetField(if (tab == 0) "Поиск по серийному номеру или модели" else "Поиск по номеру, модели или ID",
                        query, { query = it.take(100) })
                    if (tab == 0) FlowChips(listOf("" to "Все", "limit" to "Исчерпан ресурс") +
                        BatteryState.entries.map { it.name to it.title }, filter) { filter = it }
                }
                val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                LazyVerticalGrid(
                    columns = if (grid) GridCells.Adaptive(140.dp * scale) else GridCells.Fixed(1),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val q = query.trim()
                    if (tab == 0) {
                        val list = book.batteries.sortedBy { it.serial.lowercase() }.filter {
                            (it.serial.contains(q, true) || it.model.contains(q, true)) &&
                                (filter.isEmpty() || filter == it.state.name || filter == "limit" && book.resource(it, today).limitReached)
                        }
                        if (list.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            T(if (book.batteries.isEmpty()) "Добавьте первую АКБ. Данные хранятся на устройстве." else "АКБ не найдены.",
                                Type.body(15.sp), tk.mu)
                        }
                        items(list, key = { "battery-${it.id}" }) { b ->
                            val res = book.resource(b, today)
                            FleetCard(grid, b.serial, b.model, b.state.title + if (res.limitReached) " · Исчерпан ресурс" else "",
                                listOfNotNull("Циклы: ${res.cycles}" + (b.cycleLimit?.let { " / $it" } ?: ""),
                                    res.due?.let { "до $it" }).joinToString(" · "), res.limitReached || b.state == BatteryState.QUARANTINE) {
                                selected = b.id
                            }
                        }
                    } else {
                        val list = book.aircraft.sortedBy { it.tail.lowercase() }.filter { it.tail.contains(q, true) || it.model.contains(q, true) || it.identifier.contains(q, true) }
                        if (list.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            T(if (book.aircraft.isEmpty()) "Добавьте борт, чтобы указывать его в журнале АКБ." else "Борты не найдены.",
                                Type.body(15.sp), tk.mu)
                        }
                        items(list, key = { "aircraft-${it.id}" }) { a ->
                            val foot = listOfNotNull(a.identifier.takeIf { it.isNotBlank() }?.let { "ID: $it" },
                                a.note.takeIf { it.isNotBlank() }).joinToString(" · ")
                            FleetCard(grid, a.tail, a.model, a.state.title, foot, a.state == AircraftState.SERVICE) { form("aircraft", a.id) }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().topRule(tk.dv).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    vm.importMessage?.let { msg ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            T(msg, Type.body(13.sp), tk.mu, Modifier.weight(1f))
                            T("Скрыть", Type.body(13.sp), tk.act, Modifier.clickable { vm.clearImportMessage() })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(if (vm.busy && vm.importPlan == null) "Читаю…" else "Импорт",
                            { if (!vm.busy) {
                                pickedKind = if (tab == 0) FleetImportKind.BATTERIES.name else FleetImportKind.AIRCRAFT.name
                                picker.launch(arrayOf("*/*"))
                            } }, Modifier.weight(0.85f), height = 44.dp, compact = true)
                        PrimaryButton(if (tab == 0) "Добавить АКБ" else "Добавить борт",
                            { form(if (tab == 0) "battery" else "aircraft") }, Modifier.weight(1.15f), height = 44.dp, enabled = !vm.busy)
                    }
                }
            }
        }
    }

    vm.importPlan?.let { ImportPreview(vm, it) }

    if (book != null) when (editor) {
        "battery" -> BatteryEditor(vm, book.batteries.firstOrNull { it.id == editId }, ::close)
        "aircraft" -> AircraftEditor(vm, book.aircraft.firstOrNull { it.id == editId }, ::close)
        "operation" -> if (current != null) OperationEditor(vm, book, current,
            book.operations.firstOrNull { it.id == editId && it.batteryId == current.id }, ::close)
    }
}

@Composable
private fun FleetCard(grid: Boolean, title: String, sub: String, status: String, foot: String, warning: Boolean, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().card(tk.sf, tk.dv).clickable(onClick = click).padding(12.dp)) {
        T(title, Type.cond(if (grid) 20.sp else 22.sp), maxLines = 2)
        T(sub, Type.body(14.sp), tk.mu, maxLines = if (grid) 2 else Int.MAX_VALUE)
        T(status, Type.body(14.sp), if (warning) tk.wr else tk.act, Modifier.padding(top = 4.dp))
        if (foot.isNotBlank()) T(foot, Type.body(13.sp), tk.mu, maxLines = 3)
    }
}

@Composable
private fun BatteryDetails(book: FleetBook, b: FleetBattery, today: LocalDate, back: () -> Unit,
                           edit: () -> Unit, add: () -> Unit, editOperation: (String) -> Unit, modifier: Modifier) {
    val r = book.resource(b, today)
    val journal = book.operations.filter { it.batteryId == b.id }.asReversed().sortedByDescending { it.date }
    Column(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                T("‹ Все АКБ", Type.body(16.sp), tk.act, Modifier.clickable(onClick = back).padding(vertical = 8.dp))
                T(b.serial, Type.h1)
                T(b.model + (b.capacityMah?.let { " · $it мА·ч" } ?: ""), Type.body(15.sp), tk.mu)
                T(b.state.title, Type.body(15.sp), tk.act, Modifier.padding(top = 4.dp))
                if (r.limitReached) T("Исчерпан ресурс: " +
                    listOfNotNull("циклы".takeIf { r.cycleReached }, "срок".takeIf { r.dateReached }).joinToString(" и "),
                    Type.body(15.sp), tk.wr)
                FleetLine("Циклы", "${r.cycles}" + (b.cycleLimit?.let { " / $it" } ?: " · лимит не задан"))
                FleetLine("Срок службы", r.due?.toString() ?: "Не задан")
                FleetLine("Дата отсчёта", b.commissioned?.toString() ?: "Не указана")
                FleetLine("Учтено работы", "${r.minutes / 60} ч ${r.minutes % 60} мин")
                if (b.note.isNotBlank()) T(b.note, Type.body(14.sp), tk.mu, Modifier.padding(vertical = 5.dp))
                SecondaryButton("Редактировать АКБ", edit, Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Kicker("Журнал эксплуатации · ${journal.size}", Modifier.padding(top = 8.dp))
                if (journal.isEmpty()) T("Записей пока нет.", Type.body(14.sp), tk.mu)
            }
            items(journal, key = { it.id }) { op ->
                val tail = book.aircraft.firstOrNull { it.id == op.aircraftId }?.tail
                FleetCard(false, op.kind.title, listOfNotNull(op.date.toString(), tail, op.flightRef.takeIf { it.isNotBlank() }).joinToString(" · "),
                    "${op.minutes} мин · +${op.cycles} цикл.", op.note, false) { editOperation(op.id) }
            }
        }
        Box(Modifier.fillMaxWidth().topRule(tk.dv).padding(horizontal = 16.dp, vertical = 8.dp)) {
            PrimaryButton("Записать работу", add, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun FleetLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().bottomRule(tk.dv).padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        T(label, Type.body(14.sp), tk.mu, Modifier.weight(1f))
        T(value, Type.body(14.sp), modifier = Modifier.weight(1f))
    }
}

@Composable
private fun FlowChips(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (id, label) -> Chip(label, selected == id, { onSelect(id) }) }
    }
}

@Composable
private fun FleetField(label: String, value: String, change: (String) -> Unit, hint: String = "",
                       numeric: Boolean = false, multiline: Boolean = false) {
    Kicker(label, Modifier.padding(top = 8.dp, bottom = 4.dp))
    BasicTextField(value, change, singleLine = !multiline, maxLines = if (multiline) 4 else 1,
        textStyle = Type.body(15.sp).copy(color = tk.tx), cursorBrush = SolidColor(tk.ac),
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().heightIn(min = 45.dp).card(tk.sf, tk.dv).padding(horizontal = 12.dp, vertical = 10.dp)) {
                if (value.isEmpty() && hint.isNotEmpty()) T(hint, Type.body(15.sp), tk.mu)
                inner()
            }
        })
}

@Composable
private fun FleetDialog(title: String, vm: FleetViewModel, error: String?, close: () -> Unit,
                        save: () -> Unit, action: String = "Сохранить", enabled: Boolean = true,
                        fields: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = { if (!vm.busy) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxWidth().safeDrawingPadding().imePadding().padding(12.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().heightIn(max = 660.dp).card(tk.bg, tk.dv).padding(14.dp)) {
                T(title, Type.cond(25.sp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { fields() }
                (error ?: vm.error)?.let { T(it, Type.body(14.sp), tk.cr, Modifier.padding(top = 8.dp)) }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Отмена", { if (!vm.busy) close() }, Modifier.weight(1f))
                    PrimaryButton(if (vm.busy) "Запись…" else action, save, Modifier.weight(1f), enabled = !vm.busy && enabled)
                }
            }
        }
    }
}

private fun dateOrNull(value: String, label: String): LocalDate? {
    if (value.isBlank()) return null
    return try { LocalDate.parse(value.trim()) }
    catch (_: DateTimeParseException) { throw IllegalArgumentException("$label: формат ГГГГ-ММ-ДД.") }
}

private fun number(value: String, label: String): Int? =
    value.trim().takeIf { it.isNotEmpty() }?.let {
        it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: throw IllegalArgumentException("$label: введите целое число.")
    }

@Composable
private fun BatteryEditor(vm: FleetViewModel, b: FleetBattery?, close: () -> Unit) {
    val id = rememberSaveable(b?.id) { b?.id ?: UUID.randomUUID().toString() }
    var serial by rememberSaveable(id) { mutableStateOf(b?.serial.orEmpty()) }
    var model by rememberSaveable(id) { mutableStateOf(b?.model.orEmpty()) }
    var capacity by rememberSaveable(id) { mutableStateOf(b?.capacityMah?.toString().orEmpty()) }
    var state by rememberSaveable(id) { mutableStateOf(b?.state?.name ?: BatteryState.STORAGE.name) }
    var date by rememberSaveable(id) { mutableStateOf(b?.commissioned?.toString().orEmpty()) }
    var months by rememberSaveable(id) { mutableStateOf(b?.lifeMonths?.toString().orEmpty()) }
    var limit by rememberSaveable(id) { mutableStateOf(b?.cycleLimit?.toString().orEmpty()) }
    var initial by rememberSaveable(id) { mutableStateOf(b?.initialCycles?.toString() ?: "0") }
    var note by rememberSaveable(id) { mutableStateOf(b?.note.orEmpty()) }
    var error by rememberSaveable(id) { mutableStateOf<String?>(null) }
    FleetDialog(if (b == null) "Новая АКБ" else "Карточка АКБ", vm, error, close, save = {
        error = null; vm.clearError()
        try {
            vm.save(FleetBattery(id, serial, model, BatteryState.valueOf(state), dateOrNull(date, "Дата отсчёта"),
                number(months, "Срок службы"), number(limit, "Лимит циклов"), number(initial, "Начальные циклы") ?: 0,
                number(capacity, "Ёмкость"), note), close)
        } catch (e: IllegalArgumentException) { error = e.message }
    }) {
        FleetField("Серийный номер *", serial, { serial = it.take(100) })
        FleetField("Модель / конфигурация *", model, { model = it.take(120) })
        FleetField("Ёмкость, мА·ч", capacity, { capacity = it.take(9) }, numeric = true)
        Kicker("Статус", Modifier.padding(top = 8.dp))
        FlowChips(BatteryState.entries.map { it.name to it.title }, state) { state = it }
        FleetField("Дата отсчёта ресурса", date, { date = it.take(10) }, "ГГГГ-ММ-ДД")
        FleetField("Срок службы, мес.", months, { months = it.take(4) }, numeric = true)
        FleetField("Лимит циклов", limit, { limit = it.take(7) }, numeric = true)
        FleetField("Циклы до начала учёта", initial, { initial = it.take(7) }, numeric = true)
        FleetField("Примечание / источник лимитов", note, { note = it.take(500) }, multiline = true)
        T("Если лимит неизвестен, оставьте поле пустым.", Type.body(13.sp), tk.mu, Modifier.padding(top = 5.dp))
    }
}

@Composable
private fun AircraftEditor(vm: FleetViewModel, a: FleetAircraft?, close: () -> Unit) {
    val id = rememberSaveable(a?.id) { a?.id ?: UUID.randomUUID().toString() }
    var tail by rememberSaveable(id) { mutableStateOf(a?.tail.orEmpty()) }
    var identifier by rememberSaveable(id) { mutableStateOf(a?.identifier.orEmpty()) }
    var model by rememberSaveable(id) { mutableStateOf(a?.model.orEmpty()) }
    var state by rememberSaveable(id) { mutableStateOf(a?.state?.name ?: AircraftState.ACTIVE.name) }
    var note by rememberSaveable(id) { mutableStateOf(a?.note.orEmpty()) }
    FleetDialog(if (a == null) "Новый борт" else "Карточка борта", vm, null, close,
        save = { vm.save(FleetAircraft(id, tail, model, AircraftState.valueOf(state), note, identifier), close) }) {
        FleetField("Бортовой номер (учётный номер) *", tail, { tail = it.take(100) })
        FleetField("Идентификатор", identifier, { identifier = it.take(100) })
        FleetField("Модель *", model, { model = it.take(120) })
        Kicker("Статус", Modifier.padding(top = 8.dp))
        FlowChips(AircraftState.entries.map { it.name to it.title }, state) { state = it }
        FleetField("Примечание", note, { note = it.take(500) }, multiline = true)
    }
}

@Composable
private fun OperationEditor(vm: FleetViewModel, book: FleetBook, b: FleetBattery, op: FleetOperation?, close: () -> Unit) {
    val id = rememberSaveable(op?.id, b.id) { op?.id ?: UUID.randomUUID().toString() }
    var date by rememberSaveable(id) { mutableStateOf((op?.date ?: LocalDate.now()).toString()) }
    var kind by rememberSaveable(id) { mutableStateOf(op?.kind?.name ?: BatteryWork.FLIGHT.name) }
    var aircraft by rememberSaveable(id) { mutableStateOf(op?.aircraftId.orEmpty()) }
    var choosing by rememberSaveable(id) { mutableStateOf(false) }
    var aircraftQuery by rememberSaveable(id) { mutableStateOf("") }
    var ref by rememberSaveable(id) { mutableStateOf(op?.flightRef.orEmpty()) }
    var minutes by rememberSaveable(id) { mutableStateOf(op?.minutes?.toString().orEmpty()) }
    var cycles by rememberSaveable(id) { mutableStateOf(op?.cycles?.toString() ?: "0") }
    var note by rememberSaveable(id) { mutableStateOf(op?.note.orEmpty()) }
    var error by rememberSaveable(id) { mutableStateOf<String?>(null) }
    FleetDialog(if (op == null) "Запись эксплуатации" else "Редактировать запись", vm, error, close, save = {
        error = null; vm.clearError()
        try {
            vm.save(FleetOperation(id, b.id, dateOrNull(date, "Дата работы") ?: throw IllegalArgumentException("Укажите дату работы."),
                BatteryWork.valueOf(kind), aircraft.ifEmpty { null }, ref, number(minutes, "Длительность") ?: 0,
                number(cycles, "Циклы") ?: 0, note), close)
        } catch (e: IllegalArgumentException) { error = e.message }
    }) {
        T("АКБ: ${b.serial}", Type.body(14.sp), tk.mu, Modifier.padding(top = 4.dp))
        FleetField("Дата работы *", date, { date = it.take(10) }, "ГГГГ-ММ-ДД")
        Kicker("Вид работы", Modifier.padding(top = 8.dp))
        FlowChips(BatteryWork.entries.map { it.name to it.title }, kind) { kind = it }
        SecondaryButton("Борт: " + (book.aircraft.firstOrNull { it.id == aircraft }?.tail ?: "не указан"),
            { choosing = !choosing }, Modifier.fillMaxWidth().padding(top = 6.dp))
        if (choosing) {
            FleetField("Поиск борта", aircraftQuery, { aircraftQuery = it.take(100) })
            val q = aircraftQuery.trim()
            FlowChips(listOf("" to "Без борта") + book.aircraft.filter {
                it.tail.contains(q, ignoreCase = true) || it.model.contains(q, ignoreCase = true) || it.identifier.contains(q, ignoreCase = true)
            }.sortedBy { it.tail }.map { it.id to it.tail }, aircraft) {
                aircraft = it; choosing = false; aircraftQuery = ""
            }
        }
        FleetField("Идентификатор полёта", ref, { ref = it.take(100) }, "Можно не заполнять")
        FleetField("Длительность, мин", minutes, { minutes = it.take(4) }, numeric = true)
        FleetField("Добавить циклы", cycles, { cycles = it.take(5) }, numeric = true)
        T("Полёт сам по себе не прибавляет цикл: указывайте только подтверждённое число.", Type.body(13.sp), tk.mu)
        FleetField("Примечание", note, { note = it.take(500) }, multiline = true)
    }
}

@Composable
private fun ImportPreview(vm: FleetViewModel, plan: FleetImportPlan) {
    FleetDialog("Проверка импорта", vm, null, { vm.dismissImport(); vm.clearError() }, save = vm::applyImport,
        action = "Импортировать", enabled = plan.added > 0) {
        FleetLine("Будет добавлено", plan.added.toString())
        FleetLine("Дубликаты (пропущены)", plan.duplicates.toString())
        FleetLine("Ошибки (пропущены)", plan.rejected.toString())
        T("Импорт добавляет только новые карточки. Существующие карточки и журнал работ не меняются.",
            Type.body(14.sp), tk.mu, Modifier.padding(vertical = 8.dp))
        if (plan.added == 0 && plan.issues.isEmpty()) {
            T("В таблице есть заголовки, но нет строк с данными.", Type.body(14.sp), tk.mu)
        }
        plan.issues.forEach { issue ->
            T("${issue.sheet}, строка ${issue.row}: ${issue.reason}", Type.body(13.sp), tk.mu,
                Modifier.fillMaxWidth().bottomRule(tk.dv).padding(vertical = 5.dp))
        }
        val remaining = plan.duplicates + plan.rejected - plan.issues.size
        if (remaining > 0) T("Ещё пропущено: $remaining.", Type.body(13.sp), tk.mu)
    }
}
