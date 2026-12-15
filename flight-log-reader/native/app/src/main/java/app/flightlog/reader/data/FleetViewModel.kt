package app.flightlog.reader.data

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.flightlog.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.io.File

class FleetViewModel(app: Application) : AndroidViewModel(app) {
    private val store = FleetStore(app)
    var book by mutableStateOf<FleetBook?>(null)
        private set
    var readError by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    var importPlan by mutableStateOf<FleetImportPlan?>(null)
        private set
    var importMessage by mutableStateOf<String?>(null)
        private set

    init { reload() }

    fun dismissImport() { if (!busy) { importPlan = null; importMessage = null } }

    fun readImport(uri: Uri, kind: FleetImportKind) {
        val before = book ?: return
        if (busy || readError) return
        importMessage = null
        importPlan = null
        busy = true
        viewModelScope.launch {
            try {
                importPlan = withContext(Dispatchers.IO) {
                    val context = getApplication<Application>()
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Таблица"
                    require(!name.endsWith(".xls", ignoreCase = true)) { "Формат .xls не поддерживается. Сохраните таблицу как .xlsx или CSV." }
                    val cache = File.createTempFile("fleet-import-", ".tmp", context.cacheDir)
                    try {
                        val input = resolver.openInputStream(uri) ?: throw IllegalArgumentException("Не удалось открыть выбранный файл.")
                        input.use { from ->
                            cache.outputStream().use { out ->
                                var total = 0L
                                val chunk = ByteArray(16 * 1024)
                                while (true) {
                                    val count = from.read(chunk)
                                    if (count < 0) break
                                    total += count
                                    require(total <= FleetTableImport.MAX_FILE_BYTES) { "Файл больше 12 МБ." }
                                    out.write(chunk, 0, count)
                                }
                            }
                        }
                        val zip = cache.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
                        val tables = if (zip || name.endsWith(".xlsx", ignoreCase = true)) FleetXlsx.read(cache)
                            else listOf(FleetTableImport.csv(cache.readBytes(), name))
                        FleetTableImport.plan(tables, kind, before, LocalDate.now())
                    } finally {
                        cache.delete()
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { importMessage = e.message ?: "Проверьте формат таблицы." }
            catch (_: Exception) { importMessage = "Не удалось прочитать файл. Проверьте, что это корректный CSV или .xlsx." }
            finally { busy = false }
        }
    }

    fun applyImport() {
        val plan = importPlan ?: return
        if (busy || plan.added == 0) return
        if (book !== plan.original) {
            importPlan = null
            importMessage = "Реестр изменился. Выберите файл повторно."
            return
        }
        importMessage = null
        update({
            importPlan = null
            importMessage = "Импорт завершён. Добавлено: ${plan.added}."
        }) { plan.resulting }
    }

    fun clearImportMessage() { importMessage = null }


    fun reload() {
        if (busy) return
        busy = true
        readError = false
        viewModelScope.launch {
            try { book = withContext(Dispatchers.IO) { store.load() } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { readError = true }
            finally { busy = false }
        }
    }

    fun clearError() { error = null }
    fun save(b: FleetBattery, done: () -> Unit) = update(done) { it.withBattery(b, LocalDate.now()) }
    fun save(a: FleetAircraft, done: () -> Unit) = update(done) { it.withAircraft(a) }
    fun save(e: FleetOperation, done: () -> Unit) = update(done) { it.withOperation(e, LocalDate.now()) }

    private fun update(done: () -> Unit, transform: (FleetBook) -> FleetBook) {
        val before = book ?: return
        if (busy || readError) return
        error = null
        val after = try { transform(before) } catch (e: IllegalArgumentException) {
            error = e.message ?: "Проверьте заполнение полей."
            return
        }
        busy = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.save(after) }
                book = after
                done()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Не удалось сохранить запись. Проверьте свободное место и повторите." }
            finally { busy = false }
        }
    }
}
