package app.flightlog.reader.data

import android.app.Application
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

    init { reload() }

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
