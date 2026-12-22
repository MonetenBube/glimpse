package app.glimpse.providers

import android.content.Context
import app.glimpse.R
import app.glimpse.model.str
import app.glimpse.model.DisplayHint
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.SignalEntry

/** Every fingerprinting surface is exposed through this one interface. */
interface SignalProvider {
    val category: SignalCategory

    /** Reads the category. Called off the main thread; switch to Main when an API needs it. */
    suspend fun collect(ctx: Context): List<Signal>
}

/**
 * Collects signals for one category. Each value is computed inside a lambda so a
 * single API that throws (blocked by the OS, missing hardware) only affects its own
 * row instead of the whole category.
 */
class SignalBuilder(private val category: SignalCategory) {
    val items = mutableListOf<Signal>()

    private fun id(key: String) = "${category.key}.$key"

    /** Adds a plain value. A null value skips the row. */
    fun add(key: String, name: String, rationale: String, value: () -> Any?) {
        try {
            val v = value() ?: return
            items += Signal(id(key), name, render(v), rationale)
        } catch (t: Throwable) {
            items += Signal(id(key), name, unavailable(t), rationale)
        }
    }

    /** Adds a list shown as chips. A null list skips the row; an empty one shows "(none)". */
    fun tags(key: String, name: String, rationale: String, values: () -> List<String>?) {
        try {
            val list = values()?.filter { it.isNotBlank() } ?: return
            items += if (list.isEmpty()) {
                Signal(id(key), name, str(R.string.common_none), rationale)
            } else {
                Signal(id(key), name, list.joinToString(", "), rationale, DisplayHint.TAGS, list.map { SignalEntry(it) })
            }
        } catch (t: Throwable) {
            items += Signal(id(key), name, unavailable(t), rationale)
        }
    }

    /** Adds labeled parts. Pairs with a null value are dropped. */
    fun pairs(
        key: String,
        name: String,
        rationale: String,
        hint: DisplayHint = DisplayHint.KEY_VALUE,
        values: () -> List<Pair<String, Any?>>?,
    ) {
        try {
            val list = values()?.filter { it.second != null } ?: return
            items += if (list.isEmpty()) {
                Signal(id(key), name, str(R.string.common_none), rationale)
            } else {
                val entries = list.map { SignalEntry(it.first, render(it.second)) }
                Signal(
                    id(key), name,
                    entries.joinToString("; ") { "${it.label}: ${it.value}" },
                    rationale, hint, entries,
                )
            }
        } catch (t: Throwable) {
            items += Signal(id(key), name, unavailable(t), rationale)
        }
    }

    /** Three-axis reading such as an accelerometer sample. */
    fun axis(key: String, name: String, rationale: String, labels: List<String>, values: FloatArray?, format: String = "%.3f") {
        if (values == null) return
        val entries = labels.mapIndexed { i, label ->
            SignalEntry(label, values.getOrNull(i)?.let { String.format(java.util.Locale.US, format, it) } ?: "?")
        }
        items += Signal(id(key), name, entries.joinToString(" ") { "${it.label}=${it.value}" }, rationale, DisplayHint.AXIS, entries)
    }

    companion object {
        fun render(v: Any?): String = when (v) {
            null -> str(R.string.common_none)
            is Boolean -> str(if (v) R.string.common_yes else R.string.common_no)
            is Collection<*> -> v.joinToString(", ")
            is Array<*> -> v.joinToString(", ")
            is CharSequence -> v.toString().ifBlank { str(R.string.common_empty) }
            else -> v.toString()
        }

        fun unavailable(t: Throwable): String = when (t) {
            is SecurityException -> str(R.string.common_blocked)
            is UnsupportedOperationException -> str(R.string.common_not_supported)
            else -> str(R.string.common_unavailable, t.javaClass.simpleName)
        }
    }
}

inline fun buildSignals(category: SignalCategory, block: SignalBuilder.() -> Unit): List<Signal> =
    SignalBuilder(category).apply(block).items

object Providers {
    val all: List<SignalProvider> = listOf(
        DeviceIdentityProvider,
        AdvertisingProvider,
        RightNowProvider,
        SystemInfoProvider,
        OriginProvider,
        SystemSettingsProvider,
        ManagementProvider,
        CertificatesProvider,
        BatteryProvider,
        StorageProvider,
        DisplayProvider,
        AudioProvider,
        LocaleProvider,
        AccessibilityProvider,
        ClipboardProvider,
        SensorsProvider,
        NetworkProvider,
        CarrierProvider,
        CamerasProvider,
        GraphicsProvider,
        FontsProvider,
        VoicesProvider,
        DefaultAppsProvider,
        AppInfoProvider,
        ActivityProvider,
        ScreenTimeProvider,
        LocationProvider,
        BluetoothProvider,
        GoogleAccountProvider,
        ContactsProvider,
        PhotosProvider,
        CalendarProvider,
        PhoneProvider,
        MusicProvider,
        InstalledAppsProvider,
        AppPermissionsProvider,
        WebViewProvider,
        ReinstallProvider,
        LocalNetworkProvider,
    )
}
