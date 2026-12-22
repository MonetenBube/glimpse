package app.glimpse.model

import android.content.Context
import android.icu.text.ListFormatter
import android.icu.text.LocaleDisplayNames
import android.icu.text.MeasureFormat
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import app.glimpse.R
import android.os.Build
import android.os.SystemClock
import android.icu.util.LocaleData
import android.icu.util.ULocale
import java.security.MessageDigest
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** How the app refers to the user's device in copy ("your phone"). */
object Device {
    private var tablet = false

    /** "phone" or "tablet" in the app's language. Loupe's equivalent is "iPhone" / "iPad". */
    val noun: String get() = str(if (tablet) R.string.noun_tablet else R.string.noun_phone)

    /** Manufacturer plus model, e.g. "Google Pixel 8 Pro". */
    val marketingName: String by lazy {
        val maker = Build.MANUFACTURER.replaceFirstChar { it.titlecase(Locale.getDefault()) }
        val model = Build.MODEL
        if (model.startsWith(Build.MANUFACTURER, ignoreCase = true)) model else "$maker $model"
    }

    fun init(context: Context) {
        tablet = context.resources.configuration.smallestScreenWidthDp >= 600
    }

    /**
     * The locale's measurement system: "US", "UK" or "SI". ICU exposes this from
     * Android 9. Before that, the only non-metric countries are listed by hand.
     */
    fun measurementSystem(locale: Locale): String =
        if (Build.VERSION.SDK_INT >= 28) {
            when (LocaleData.getMeasurementSystem(ULocale.forLocale(locale))) {
                LocaleData.MeasurementSystem.US -> "US"
                LocaleData.MeasurementSystem.SI -> "SI"
                else -> "UK"
            }
        } else {
            when (locale.country) {
                "US", "LR", "MM" -> "US"
                "GB" -> "UK"
                else -> "SI"
            }
        }

    /** Wall-clock time of the last boot, rounded to the second. */
    fun bootTimeMs(): Long {
        val boot = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        return (boot / 1000) * 1000
    }

    /**
     * Best guess at when the device was set up or last factory reset: Android
     * records a first-install time for its own core packages on the first boot.
     */
    fun setupTimeMs(context: Context): Long? {
        val pm = context.packageManager
        val earliestPlausible = 1_325_376_000_000L // 2012-01-01
        val now = System.currentTimeMillis()
        val candidates = listOf(
            "android",
            "com.android.providers.settings",
            "com.google.android.gms",
            "com.android.vending",
            "com.google.android.webview",
        )
        return candidates.mapNotNull { pkg ->
            runCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0).firstInstallTime
            }.getOrNull()
        }.filter { it in earliestPlausible..now }.minOrNull()
    }

    /** Rounds raw capacity to the nearest size the device was likely sold as. */
    fun storageTierGb(totalBytes: Long): Int {
        val gb = totalBytes / 1_000_000_000.0
        val tiers = listOf(8, 16, 32, 64, 128, 256, 512, 1024, 2048)
        return tiers.firstOrNull { it >= gb * 0.98 } ?: tiers.minBy { abs(it - gb) }
    }
}

/** Small, locale-stable formatting helpers for raw values. */
object Fmt {
    fun bytes(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        val units = listOf("kB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1000 && unit < units.lastIndex) {
            value /= 1000
            unit++
        }
        return String.format(Locale.US, "%.1f %s", value, units[unit])
    }

    fun num(format: String, vararg args: Any?): String = String.format(Locale.US, format, *args)

    fun date(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    fun day(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))

    fun longDate(ms: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.MEDIUM).format(Date(ms))

    /**
     * "3 days, 4 hours, 12 minutes, 9 seconds" in the current language, dropping leading zero
     * units. ICU supplies the unit names and plural forms.
     */
    fun duration(ms: Long, maxUnits: Int = 4): String {
        var seconds = (ms / 1000).coerceAtLeast(0)
        val parts = mutableListOf<Measure>()
        val units = listOf(86_400L to MeasureUnit.DAY, 3_600L to MeasureUnit.HOUR, 60L to MeasureUnit.MINUTE, 1L to MeasureUnit.SECOND)
        for ((size, unit) in units) {
            val n = seconds / size
            seconds %= size
            if (n > 0 || (parts.isNotEmpty() && parts.size < maxUnits)) {
                if (parts.size < maxUnits) parts += Measure(n, unit)
            }
        }
        if (parts.isEmpty()) parts += Measure(0, MeasureUnit.SECOND)
        return MeasureFormat.getInstance(Locale.getDefault(), MeasureFormat.FormatWidth.WIDE).formatMeasures(*parts.toTypedArray())
    }

    /** "3 days ago" in the current language, using the largest whole unit. */
    fun ago(ms: Long): String {
        val seconds = (System.currentTimeMillis() - ms) / 1000
        if (seconds < 60) return str(R.string.common_just_now)
        val (amount, unit) = when {
            seconds >= 86_400 -> seconds / 86_400 to RelativeDateTimeFormatter.RelativeUnit.DAYS
            seconds >= 3_600 -> seconds / 3_600 to RelativeDateTimeFormatter.RelativeUnit.HOURS
            else -> seconds / 60 to RelativeDateTimeFormatter.RelativeUnit.MINUTES
        }
        return RelativeDateTimeFormatter.getInstance(Locale.getDefault())
            .format(amount.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
    }

    /** A calendar system's name in the current language, such as "Gregorian Calendar". */
    fun calendarName(type: String): String = runCatching {
        LocaleDisplayNames.getInstance(ULocale.forLocale(Locale.getDefault())).keyValueDisplayName("calendar", type)
    }.getOrNull()?.takeIf { it.isNotBlank() && it != type } ?: type.replaceFirstChar { it.uppercase() }

    /** LocalePreferences temperature codes ("celsius", "fahrenhe", "kelvin") as unit names. */
    fun temperatureName(code: String): String = when (code) {
        "celsius" -> "Celsius"
        "fahrenhe" -> "Fahrenheit"
        "kelvin" -> "Kelvin"
        else -> code.replaceFirstChar { it.uppercase() }
    }

    /** Joins items the way the current language does: "A, B, and C" in English. */
    fun list(items: List<String>): String = ListFormatter.getInstance(Locale.getDefault()).format(items)

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
