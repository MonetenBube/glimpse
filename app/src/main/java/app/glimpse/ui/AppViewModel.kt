package app.glimpse.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.glimpse.R
import app.glimpse.model.Fmt
import app.glimpse.model.LoadState
import app.glimpse.model.Sensitivity
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str
import app.glimpse.providers.Providers
import app.glimpse.providers.SignalProvider
import app.glimpse.providers.UsageAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

sealed interface Screen {
    data object Home : Screen
    data class Detail(val category: SignalCategory) : Screen
    data object Highlights : Screen
    data object About : Screen
}

/**
 * Central state for the app: owns every provider, the latest signals per
 * category, load states, live refresh loops, and the navigation stack.
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context get() = getApplication()

    private val providers: Map<SignalCategory, SignalProvider> = Providers.all.associateBy { it.category }

    val signals = mutableStateMapOf<SignalCategory, List<Signal>>()
    val loadStates = mutableStateMapOf<SignalCategory, LoadState>()
    val live = mutableStateMapOf<SignalCategory, Boolean>()
    var refreshingPassive by mutableStateOf(false)
        private set

    val backStack = mutableStateListOf<Screen>(Screen.Home)

    private val jobs = mutableMapOf<SignalCategory, Job>()
    private val liveJobs = mutableMapOf<SignalCategory, Job>()

    init {
        val missing = SignalCategory.entries.toSet() - providers.keys
        check(missing.isEmpty()) { "Missing providers for: $missing" }
        // The last exported report stays until now, because the app it was shared with may read it late.
        viewModelScope.launch(Dispatchers.IO) { exportDir(ctx).deleteRecursively() }
    }

    // MARK: - Navigation

    fun push(screen: Screen) {
        backStack += screen
    }

    fun pop() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    // MARK: - Accessors

    fun state(c: SignalCategory): LoadState = loadStates[c] ?: LoadState.Idle
    fun signals(c: SignalCategory): List<Signal> = signals[c].orEmpty()
    /** True once any category has data. Derived, so readers only update when the answer flips. */
    val hasSignals: Boolean by derivedStateOf { signals.values.any { it.isNotEmpty() } }

    fun hasPermission(c: SignalCategory): Boolean {
        if (c.usesUsageAccess) return UsageAccess.granted(ctx)
        val perms = c.permissions
        return perms.isEmpty() || perms.any(::granted)
    }

    fun missingExtras(c: SignalCategory): List<String> = c.extraPermissions.filterNot(::granted)

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    // MARK: - Collection

    /** Refreshes every passive category in parallel. Gated and advanced ones load on demand. */
    fun refreshPassive() {
        if (refreshingPassive) return
        refreshingPassive = true
        viewModelScope.launch {
            // Rows that already show a count keep it while refreshing, so a pull-to-refresh doesn't
            // turn every row into a spinner at once. The pull indicator shows the refresh instead.
            SignalCategory.forTier(Sensitivity.PASSIVE)
                .map { c -> launch { collect(c, showLoading = state(c) !is LoadState.Loaded) } }
                .joinAll()
            refreshingPassive = false
        }
    }

    private var language: String? = null

    /**
     * Readings hold translated names and descriptions, so a language change in system settings
     * re-reads every loaded category. The first call only records the language.
     */
    fun syncLanguage(tag: String) {
        val previous = language
        language = tag
        if (previous == null || previous == tag) return
        signals.keys.toList().forEach { c ->
            jobs[c]?.cancel()
            jobs[c] = viewModelScope.launch { collect(c, showLoading = false) }
        }
    }

    /** [quiet] keeps the current readings on screen while new ones load. */
    fun refresh(c: SignalCategory, quiet: Boolean = false) {
        if (jobs[c]?.isActive == true) return
        jobs[c] = viewModelScope.launch { collect(c, showLoading = !quiet) }
    }

    fun onPermissionResult(c: SignalCategory) {
        if (hasPermission(c)) {
            refresh(c)
        } else {
            signals.remove(c)
            loadStates[c] = LoadState.Denied(str(R.string.ui_permission_denied))
        }
    }

    private suspend fun collect(c: SignalCategory, showLoading: Boolean) {
        if (showLoading) loadStates[c] = LoadState.Loading
        val result = try {
            withContext(Dispatchers.IO) { providers.getValue(c).collect(ctx) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            listOf(Signal("${c.key}.error", str(R.string.ui_error_signal_name), t.toString(), str(R.string.ui_error_signal_why)))
        }
        signals[c] = result
        loadStates[c] = LoadState.Loaded
    }

    // MARK: - Live updates

    fun startLive(c: SignalCategory) {
        val interval = c.liveIntervalMs ?: return
        if (liveJobs[c]?.isActive == true) return
        live[c] = true
        liveJobs[c] = viewModelScope.launch {
            while (isActive) {
                delay(interval)
                collect(c, showLoading = false)
            }
        }
    }

    fun stopLive(c: SignalCategory) {
        liveJobs.remove(c)?.cancel()
        live.remove(c)
    }

    // MARK: - Export

    private fun exportDir(context: Context) = File(context.cacheDir, "exports")

    /** Writes every loaded signal to a JSON file and opens the share sheet. Nothing is sent anywhere by the app. */
    fun export(activity: Context) {
        val report = JSONObject()
        report.put("generatedAt", Fmt.date(System.currentTimeMillis()))
        report.put("app", "Glimpse")
        val cats = JSONArray()
        SignalCategory.entries.forEach { c ->
            val list = signals[c] ?: return@forEach
            val sigs = JSONArray()
            list.forEach { s ->
                sigs.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("name", s.name)
                        .put("value", s.value)
                        .put("rationale", s.rationale)
                        .apply {
                            s.entries?.let { entries ->
                                put("entries", JSONArray().apply {
                                    entries.forEach { e -> put(JSONObject().put("label", e.label).put("value", e.value)) }
                                })
                            }
                        },
                )
            }
            cats.put(
                JSONObject()
                    .put("id", c.key)
                    .put("title", c.title)
                    .put("sensitivity", c.sensitivity.name.lowercase())
                    .put("signals", sigs),
            )
        }
        report.put("categories", cats)

        val dir = exportDir(activity).apply { mkdirs() }
        val file = File(dir, "glimpse-report.json")
        try {
            file.writeText(report.toString(2))
        } catch (_: IOException) {
            Toast.makeText(activity, str(R.string.ui_export_failed), Toast.LENGTH_LONG).show()
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.export", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, str(R.string.ui_export_subject))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.startActivity(Intent.createChooser(send, str(R.string.ui_action_export_report)))
    }
}
