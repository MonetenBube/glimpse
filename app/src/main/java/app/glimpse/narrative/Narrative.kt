package app.glimpse.narrative

import android.os.UserManager
import android.app.admin.DevicePolicyManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.icu.text.DateTimePatternGenerator
import android.icu.util.ULocale
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import android.text.format.DateFormat
import android.util.DisplayMetrics
import android.view.accessibility.AccessibilityManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Luggage
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Work
import app.glimpse.providers.AdvertisingId
import app.glimpse.providers.Certificates
import app.glimpse.providers.ManagementProvider
import app.glimpse.providers.Origin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.annotation.StringRes
import androidx.core.text.util.LocalePreferences
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.Fmt
import app.glimpse.model.plural
import app.glimpse.model.str
import app.glimpse.providers.AccessibilityProvider
import app.glimpse.providers.AudioProvider
import app.glimpse.providers.InstalledAppsProvider
import app.glimpse.providers.Keyboards
import java.text.NumberFormat
import java.util.Calendar
import java.util.Currency
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

data class NarrativeItem(
    val id: String,
    val icon: ImageVector,
    val headline: String,
    val basis: String,
)

/**
 * Turns passive readings into one-line, plain-English claims for the
 * highlights screen. Each builder returns null when the reading isn't
 * meaningful, so cards hide themselves. No prompts, no network.
 */
object Narrative {
    private val noun get() = Device.noun

    suspend fun items(ctx: Context): List<NarrativeItem> = listOfNotNull(runCatching { advertisingId(ctx) }.getOrNull()) +
        listOf<(Context) -> NarrativeItem?>(
            ::country,
            ::languages,
            ::travel,
            ::birthday,
            ::deviceName,
            ::origin,
            ::headphones,
            ::regionMismatch,
            ::readingVision,
            ::clipboard,
            ::developer,
            ::profiles,
            ::managed,
            ::certificates,
            ::bootCount,
        ).mapNotNull { builder -> runCatching { builder(ctx) }.getOrNull() }

    fun uptimeItem(nowMs: Long): NarrativeItem = NarrativeItem(
        id = "uptime",
        icon = Icons.Outlined.Schedule,
        headline = str(R.string.nar_uptime_headline, noun, Fmt.duration(nowMs - Device.bootTimeMs())),
        basis = str(R.string.nar_uptime_basis),
    )

    /** A compact line that strings the passive readings together. */
    fun fingerprintChip(ctx: Context): String {
        val parts = mutableListOf<String>()
        parts += Device.marketingName
        runCatching {
            val stats = ctx.getSystemService(android.app.usage.StorageStatsManager::class.java)
            parts += "${Device.storageTierGb(stats.getTotalBytes(android.os.storage.StorageManager.UUID_DEFAULT))} GB"
        }
        Device.setupTimeMs(ctx)?.let { parts += Fmt.day(it) }
        parts += "Android ${Build.VERSION.RELEASE}"
        val locale = Locale.getDefault()
        locale.country.takeIf { it.isNotEmpty() }?.let { parts += it }
        runCatching { parts += Currency.getInstance(locale).currencyCode }
        parts += LocaleList.getDefault().toLanguageTags()
        val firstDay = java.text.DateFormatSymbols(Locale.US).shortWeekdays[Calendar.getInstance().firstDayOfWeek]
        parts += "$firstDay/${if (DateFormat.is24HourFormat(ctx)) "24h" else "12h"}"
        parts += TimeZone.getDefault().id
        parts += "boot:${Device.bootTimeMs() / 1000}"
        Settings.Global.getString(ctx.contentResolver, Settings.Global.BOOT_COUNT)?.let { parts += "boots:$it" }
        return parts.joinToString(" · ")
    }

    // MARK: - Cards

    private fun country(ctx: Context): NarrativeItem? {
        val locale = Locale.getDefault()
        if (locale.country.isEmpty()) return null
        return NarrativeItem(
            "country", Icons.Outlined.Public,
            str(R.string.nar_country_headline, locale.displayCountry.ifEmpty { locale.country }),
            str(R.string.nar_country_basis, noun),
        )
    }

    private fun languages(ctx: Context): NarrativeItem? {
        val keyboards = Keyboards.languages(ctx).map { Locale.forLanguageTag(it).language }.filter { it.isNotEmpty() }.distinct()
        val fromKeyboards = keyboards.size >= 2
        val codes = if (fromKeyboards) {
            keyboards
        } else {
            LocaleList.getDefault().toLanguageTags().split(",").map { Locale.forLanguageTag(it).language }.distinct()
        }
        val names = codes.map { Locale.forLanguageTag(it).displayLanguage }.filter { it.isNotBlank() }.distinct()
        if (names.size < 2) return null
        return if (fromKeyboards) {
            NarrativeItem("languages", Icons.Outlined.Translate, str(R.string.nar_languages_keyboards_headline, Fmt.list(names)), str(R.string.nar_languages_keyboards_basis))
        } else {
            NarrativeItem("languages", Icons.Outlined.Translate, str(R.string.nar_languages_settings_headline, Fmt.list(names)), str(R.string.nar_languages_settings_basis))
        }
    }

    private fun travel(ctx: Context): NarrativeItem? {
        val home = Locale.getDefault().country.takeIf { it.isNotEmpty() } ?: return null
        val tzId = TimeZone.getDefault().id
        val tzRegion = runCatching { android.icu.util.TimeZone.getRegion(tzId) }.getOrNull() ?: return null
        if (tzRegion == "001" || tzRegion.equals(home, ignoreCase = true)) return null
        val name = Locale.Builder().setRegion(tzRegion).build().displayCountry.ifEmpty { return null }
        return NarrativeItem(
            "travel", Icons.Outlined.Flight,
            str(R.string.nar_travel_headline, name),
            str(R.string.nar_travel_basis, tzId, noun),
        )
    }

    private fun birthday(ctx: Context): NarrativeItem? {
        val setup = Device.setupTimeMs(ctx) ?: return null
        return NarrativeItem(
            "birthday", Icons.Outlined.Cake,
            str(R.string.nar_birthday_headline, noun, Fmt.longDate(setup)),
            str(R.string.nar_birthday_basis, Device.marketingName),
        )
    }

    private fun deviceName(ctx: Context): NarrativeItem? {
        val name = Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: return null
        val basis = str(R.string.nar_device_name_basis, noun)
        OwnerName.extract(name)?.let { owner ->
            return NarrativeItem("deviceName", Icons.Outlined.Badge, str(R.string.nar_device_name_owner_headline, noun, name, owner), basis)
        }
        if (name.equals(Build.MODEL, ignoreCase = true) || name.equals(Device.marketingName, ignoreCase = true)) return null
        return NarrativeItem("deviceName", Icons.Outlined.Badge, str(R.string.nar_device_name_headline, noun, name), basis)
    }

    private fun headphones(ctx: Context): NarrativeItem? {
        val names = AudioProvider.accessoryNames(ctx)
        val basis = str(R.string.nar_headphones_basis)
        for (name in names) {
            OwnerName.extract(name)?.let { owner ->
                return NarrativeItem("owner", Icons.Outlined.Headphones, str(R.string.nar_headphones_owner_headline, name, owner), basis)
            }
        }
        return names.firstOrNull()?.let {
            NarrativeItem("owner", Icons.Outlined.Headphones, str(R.string.nar_headphones_headline, it), basis)
        }
    }

    private fun regionMismatch(ctx: Context): NarrativeItem? {
        val current = Locale.getDefault()
        val region = current.country.takeIf { it.isNotEmpty() } ?: return null
        val baseline = Locale.Builder().setLanguage(current.language).setRegion(region).build()
        val clauses = mutableListOf<String>()

        runCatching {
            val cur = LocalePreferences.getCalendarType(current)
            val base = LocalePreferences.getCalendarType(baseline)
            if (cur.isNotEmpty() && base.isNotEmpty() && cur != base) {
                clauses += str(R.string.nar_region_calendar_clause, Fmt.calendarName(cur), Fmt.calendarName(base))
            }
        }

        val userIs24 = DateFormat.is24HourFormat(ctx)
        val baseIs24 = DateTimePatternGenerator.getInstance(baseline).getBestPattern("j").let { 'H' in it || 'k' in it }
        if (userIs24 != baseIs24) {
            clauses += str(if (userIs24) R.string.nar_region_clock_24_clause else R.string.nar_region_clock_12_clause)
        }

        val curFirst = android.icu.util.Calendar.getInstance(ULocale.forLocale(current)).firstDayOfWeek
        val baseFirst = android.icu.util.Calendar.getInstance(ULocale.forLocale(baseline)).firstDayOfWeek
        if (curFirst != baseFirst) {
            val days = java.text.DateFormatSymbols(Locale.getDefault()).weekdays
            clauses += str(R.string.nar_region_week_clause, days[curFirst], days[baseFirst])
        }

        runCatching {
            @StringRes
            fun ms(l: Locale): Int = when (Device.measurementSystem(l)) {
                "US" -> R.string.nar_units_imperial
                "SI" -> R.string.nar_units_metric
                else -> R.string.nar_units_imperial_uk
            }
            if (ms(current) != ms(baseline)) clauses += str(R.string.nar_region_units_clause, str(ms(current)), str(ms(baseline)))
        }

        runCatching {
            val cur = LocalePreferences.getTemperatureUnit(current)
            val base = LocalePreferences.getTemperatureUnit(baseline)
            if (cur.isNotEmpty() && base.isNotEmpty() && cur != base) {
                clauses += str(R.string.nar_region_temperature_clause, Fmt.temperatureName(cur), Fmt.temperatureName(base))
            }
        }

        val sample = GregorianCalendar(2026, Calendar.MAY, 27).time
        val curDate = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, current).format(sample)
        val baseDate = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, baseline).format(sample)
        if (curDate != baseDate) clauses += str(R.string.nar_region_dates_clause, curDate, baseDate)

        val curNum = NumberFormat.getInstance(current).format(1234.5)
        val baseNum = NumberFormat.getInstance(baseline).format(1234.5)
        if (curNum != baseNum) clauses += str(R.string.nar_region_numbers_clause, curNum, baseNum)

        if (clauses.isEmpty()) return null
        return NarrativeItem(
            "regionMismatch", Icons.Outlined.Tune,
            str(R.string.nar_region_headline, current.displayCountry.ifEmpty { region }, Fmt.list(clauses)),
            str(R.string.nar_region_basis),
        )
    }

    private fun readingVision(ctx: Context): NarrativeItem? {
        val config = ctx.resources.configuration
        val labels = mutableListOf<String>()
        when {
            config.fontScale >= 1.3f -> labels += str(R.string.nar_vision_very_large_text)
            config.fontScale > 1.01f -> labels += str(R.string.nar_vision_larger_text)
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val adj = config.fontWeightAdjustment
            if (adj != Int.MAX_VALUE && adj > 0) labels += str(R.string.nar_vision_bold_text)
        }
        if (config.densityDpi > DisplayMetrics.DENSITY_DEVICE_STABLE) labels += str(R.string.nar_vision_display_size)
        if (AccessibilityProvider.secureFlag(ctx, "high_text_contrast_enabled") == true) labels += str(R.string.nar_vision_high_contrast)
        if (AccessibilityProvider.secureFlag(ctx, "accessibility_display_inversion_enabled") == true) labels += str(R.string.nar_vision_inversion)
        if (AccessibilityProvider.secureFlag(ctx, "accessibility_display_daltonizer_enabled") == true) labels += str(R.string.nar_vision_correction)
        if (Settings.Global.getString(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE) == "0.0") labels += str(R.string.nar_vision_no_animations)
        if (ctx.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) labels += str(R.string.nar_vision_screen_reader)
        if (labels.isEmpty()) return null
        return NarrativeItem(
            "readingVision", Icons.Outlined.FormatSize,
            str(R.string.nar_vision_headline, Fmt.list(labels)),
            str(R.string.nar_vision_basis),
        )
    }

    private fun clipboard(ctx: Context): NarrativeItem? {
        // From the application context, for Android 8. See GlimpseApplication.
        val desc = ctx.applicationContext.getSystemService(ClipboardManager::class.java).primaryClipDescription ?: return null
        val ts = desc.timestamp.takeIf { it > 0 } ?: return null
        val sensitive = Build.VERSION.SDK_INT >= 33 && desc.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        return NarrativeItem(
            "clipboard", Icons.Outlined.ContentPaste,
            str(if (sensitive) R.string.nar_clipboard_headline_sensitive else R.string.nar_clipboard_headline, Fmt.ago(ts)),
            str(R.string.nar_clipboard_basis),
        )
    }

    private fun developer(ctx: Context): NarrativeItem? {
        val cr = ctx.contentResolver
        if (Settings.Global.getString(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED) != "1") return null
        val adb = Settings.Global.getString(cr, Settings.Global.ADB_ENABLED) == "1"
        return NarrativeItem(
            "developer", Icons.Outlined.DeveloperMode,
            str(if (adb) R.string.nar_developer_adb_headline else R.string.nar_developer_headline, noun),
            str(R.string.nar_developer_basis),
        )
    }

    // MARK: - Android-only cards

    private suspend fun advertisingId(ctx: Context): NarrativeItem? {
        val result = AdvertisingId.read(ctx)
        if (result.problem != null) return null
        return if (result.deleted) {
            NarrativeItem(
                "adId", Icons.Outlined.Campaign,
                str(R.string.nar_ad_id_deleted_headline),
                str(R.string.nar_ad_id_deleted_basis),
            )
        } else {
            NarrativeItem(
                "adId", Icons.Outlined.Campaign,
                str(R.string.nar_ad_id_headline),
                str(R.string.nar_ad_id_basis, result.id.orEmpty().take(8)),
            )
        }
    }

    private fun origin(ctx: Context): NarrativeItem? {
        val api = Origin.firstApi ?: return null
        val year = Origin.year(api)
        val sold = Origin.salesCode?.let { Origin.salesLabel(it) }
        val version = Origin.versionName(api)
        return NarrativeItem(
            "origin", Icons.Outlined.History,
            if (year != null) str(R.string.nar_origin_headline_year, noun, version, year) else str(R.string.nar_origin_headline, noun, version),
            if (sold != null) str(R.string.nar_origin_basis_sales, sold) else str(R.string.nar_origin_basis),
        )
    }

    private fun profiles(ctx: Context): NarrativeItem? {
        val n = ctx.getSystemService(UserManager::class.java).userProfiles.size
        if (n < 2) return null
        return NarrativeItem(
            "profiles", Icons.Outlined.Work,
            plural(R.plurals.nar_profiles_headline, n, noun, n),
            str(R.string.nar_profiles_basis),
        )
    }

    private fun managed(ctx: Context): NarrativeItem? {
        val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
        val owner = dpm.activeAdmins.orEmpty().map { it.packageName }
            .firstOrNull { runCatching { dpm.isDeviceOwnerApp(it) }.getOrDefault(false) } ?: return null
        return NarrativeItem(
            "managed", Icons.Outlined.Work,
            str(R.string.nar_managed_headline, noun, ManagementProvider.appLabel(ctx.packageManager, owner)),
            str(R.string.nar_managed_basis, noun),
        )
    }

    private fun certificates(ctx: Context): NarrativeItem? {
        val added = Certificates.read().added
        if (added.isEmpty()) return null
        val certName = Certificates.name(added.first())
        return NarrativeItem(
            "certificates", Icons.Outlined.VerifiedUser,
            plural(R.plurals.nar_certificates_headline, added.size, added.size, noun),
            str(if (added.size == 1) R.string.nar_certificates_basis_single else R.string.nar_certificates_basis_multiple, certName),
        )
    }

    private fun bootCount(ctx: Context): NarrativeItem? {
        val n = Settings.Global.getString(ctx.contentResolver, Settings.Global.BOOT_COUNT)?.toIntOrNull() ?: return null
        if (n <= 0) return null
        return NarrativeItem(
            "bootCount", Icons.Outlined.RestartAlt,
            plural(R.plurals.nar_boot_count_headline, n, "%,d".format(n), noun),
            str(R.string.nar_boot_count_basis),
        )
    }
}

/**
 * Accessory and device names often carry their owner's first name. The grammar
 * differs by language, so each known shape is tried in order. Ported from Loupe.
 */
object OwnerName {
    private val patterns = listOf(
        // English possessive: "Sam's Pixel Buds".
        Regex("""^([\p{Lu}][\p{L}'’‘\-]*)['’‘]s\s"""),
        // Turkish possessive: "Sam'ın Kulaklığı".
        Regex("""^(\p{L}[\p{L}\-]*)['’](?:ın|in|un|ün|nın|nin|nun|nün)\s""", RegexOption.IGNORE_CASE),
        // Japanese and Chinese particle: "SamのAirPods", "Sam的AirPods".
        Regex("""^(\S.{0,23}?)(?:の|的)\S"""),
        // Name at the end: "AirPods de Sam", "Galaxy Buds di Sam", "AirPods von Sam", "AirPods của Sam".
        Regex("""(?:\sde\s|\sdi\s|\sd['’]|\svon\s|\scủa\s)([\p{Lu}][\p{L}'’‘\-]*(?:\s[\p{Lu}][\p{L}'’‘\-]*)?)\s*$"""),
        // German genitive before a known product: "Sams AirPods".
        Regex("""^([\p{Lu}][\p{L}\-]+)s\s(?=AirPods|Beats|EarPods|Powerbeats|Galaxy|Pixel|Buds)"""),
        // Arabic: "AirPods الخاصة بـSam".
        Regex("""الخاصة\s*بـ?\s*(\S+)\s*$"""),
    )

    fun extract(name: String): String? = patterns.firstNotNullOfOrNull { regex ->
        regex.find(name)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/** Guesses interests from which well-known apps are installed. Ported from Loupe. */
object AppInference {
    private data class Rule(
        val id: String,
        val icon: ImageVector,
        @StringRes val headline: Int,
        val apps: List<String>,
        val threshold: Int,
    )

    private val rules = listOf(
        Rule("privacy", Icons.Outlined.Lock, R.string.nar_infer_privacy_headline, listOf("Signal", "Proton Mail", "Proton VPN", "DuckDuckGo", "Brave", "1Password", "LastPass", "Bitwarden", "NordVPN"), 2),
        Rule("dating", Icons.Outlined.FavoriteBorder, R.string.nar_infer_dating_headline, listOf("Tinder", "Bumble", "Hinge", "Grindr"), 1),
        Rule("gaming", Icons.Outlined.SportsEsports, R.string.nar_infer_gaming_headline, listOf("Steam", "Twitch", "Discord"), 2),
        Rule("developer", Icons.Outlined.Code, R.string.nar_infer_developer_headline, listOf("GitHub", "Slack"), 2),
        Rule("finance", Icons.Outlined.Payments, R.string.nar_infer_finance_headline, listOf("Coinbase", "PayPal", "Venmo", "Cash App", "Revolut"), 2),
        Rule("learner", Icons.Outlined.School, R.string.nar_infer_learner_headline, listOf("Duolingo"), 1),
        Rule("tesla", Icons.Outlined.DirectionsCar, R.string.nar_infer_tesla_headline, listOf("Tesla"), 1),
        Rule("travel", Icons.Outlined.Luggage, R.string.nar_infer_travel_headline, listOf("Airbnb", "Booking.com"), 1),
        Rule("fitness", Icons.AutoMirrored.Outlined.DirectionsRun, R.string.nar_infer_fitness_headline, listOf("Strava"), 1),
        Rule("social", Icons.Outlined.Groups, R.string.nar_infer_social_headline, listOf("Facebook", "Instagram", "TikTok", "Snapchat", "X", "Threads", "Reddit", "Pinterest", "LinkedIn", "YouTube"), 3),
    )

    fun items(ctx: Context): List<NarrativeItem> =
        infer(InstalledAppsProvider.detected(ctx).map { it.first.name }.toSet())

    fun infer(detected: Set<String>): List<NarrativeItem> {
        val covered = mutableSetOf<String>()
        val items = rules.mapNotNull { rule ->
            val matched = rule.apps.filter { it in detected }
            if (matched.size < rule.threshold) return@mapNotNull null
            covered += matched
            NarrativeItem("inference.${rule.id}", rule.icon, str(rule.headline), str(R.string.nar_infer_basis, Fmt.list(matched)))
        }.toMutableList()
        val remaining = InstalledAppsProvider.probes.map { it.name }.filter { it in detected && it !in covered }
        if (remaining.isNotEmpty()) {
            items += NarrativeItem(
                "inference.other", Icons.Outlined.GridView,
                str(R.string.nar_infer_other_headline),
                str(R.string.nar_infer_other_basis, Fmt.list(remaining)),
            )
        }
        return items
    }
}
