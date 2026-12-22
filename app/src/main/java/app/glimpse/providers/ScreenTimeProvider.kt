package app.glimpse.providers

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.text.format.DateFormat
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.Fmt
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Usage access is a special permission: there is no prompt, the user switches it on for an
 * app in Settings. Android lists every app that declares PACKAGE_USAGE_STATS on that page.
 */
object UsageAccess {
    fun granted(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            ctx.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    /**
     * Android 15 and later gray out the switch for apps installed from a file until the user picks
     * "Allow restricted settings" in App info. An app can't ask whether that applies to it, only
     * where it came from, so this says where it can happen. Restricted settings exist since Android 13.
     */
    fun mayBeRestricted(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val source = runCatching { ctx.packageManager.getInstallSourceInfo(ctx.packageName).packageSource }.getOrNull()
        return source != PackageInstaller.PACKAGE_SOURCE_STORE
    }

    /** Opens Glimpse's own switch where Android supports that, or the list of apps otherwise. */
    fun openSettings(ctx: Context) {
        val own = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
        for (intent in listOf(own, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) {
            try {
                ctx.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
    }
}

/**
 * Turns the event log's screen changes into stretches of app use, one app at a time.
 *
 * An app can have several screens (activities). When one opens another, Android reports the first
 * as paused, the second as resumed, and only then the first as stopped. An app therefore counts
 * until its front screen is stopped, another app or the home screen takes over, or the display
 * turns off. A pause alone ends nothing: it also happens while the next screen opens or a dialog
 * is on top. Before Android 10 ([reportsStops] is false) there are no stop events, so pauses count.
 */
internal class AppSessions(private val homes: Set<String>, private val reportsStops: Boolean) {
    class Session(val pkg: String, val start: Long, val end: Long)

    val sessions = mutableListOf<Session>()
    private var pkg: String? = null
    private var screen: String? = null
    private var paused = false
    private var displayOn = true
    private var start: Long? = null

    fun resumed(t: Long, newPkg: String, newScreen: String?) {
        if (newPkg in overlays) return
        if (newPkg != pkg) {
            close(t)
            pkg = newPkg.takeUnless { it in homes }
        }
        screen = newScreen
        paused = false
        open(t)
    }

    fun paused(t: Long, oldPkg: String, oldScreen: String?) {
        if (oldPkg != pkg || oldScreen != screen) return
        paused = true
        if (!reportsStops) leave(t)
    }

    fun stopped(t: Long, oldPkg: String, oldScreen: String?) {
        // Without a pause first, this is an earlier screen of the same kind, not the one in front.
        if (oldPkg == pkg && oldScreen == screen && paused) leave(t)
    }

    fun displayOff(t: Long) {
        close(t)
        displayOn = false
    }

    /** After a short display-off, the app in front may carry on without being reported as resumed again. */
    fun displayOn(t: Long) {
        displayOn = true
        if (!paused) open(t)
    }

    fun shutdown(t: Long) {
        leave(t)
        displayOn = true
    }

    /** Ends the current stretch at [t]. */
    fun close(t: Long) {
        val from = start ?: return
        pkg?.let { if (t > from) sessions += Session(it, from, t) }
        start = null
    }

    private fun open(t: Long) {
        if (displayOn && pkg != null && start == null) start = t
    }

    private fun leave(t: Long) {
        close(t)
        pkg = null
    }

    private companion object {
        /** System screens that open on top of an app, such as the share sheet. */
        val overlays = setOf("com.android.systemui", "android")
    }
}

/**
 * Rebuilds screen time from Android's usage event log, which keeps roughly the last week of
 * app switches, screen on and off, and unlocks. Long-term totals come from the yearly
 * summaries, which Android keeps for about two years.
 */
object ScreenTimeProvider : SignalProvider {
    override val category = SignalCategory.SCREEN_TIME

    private const val DAYS = 7
    private const val TOP_APPS = 8
    private const val NIGHTS = 5
    private const val MIN_SLEEP_MS = 3 * 3_600_000L

    private class Log(
        val sessions: List<AppSessions.Session>,
        /** When the screen was on. Falls back to app sessions before Android 9, which has no screen events. */
        val awake: List<LongRange>,
        val unlocks: List<Long>,
        val firstEventMs: Long?,
    )

    override suspend fun collect(ctx: Context): List<Signal> {
        if (!UsageAccess.granted(ctx)) throw SecurityException("Usage access is off")
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val days = dayStarts(now)
        // Starting at noon the day before also covers the first evening, for the sleep estimate.
        val log = read(ctx, usm, days.first() - 12 * 3_600_000L, now)
        // Only days the log fully covers are shown; Android drops events after about a week.
        val firstMs = log.firstEventMs
        val covered = if (firstMs == null) emptyList() else days.indices.filter { i -> firstMs <= days[i] || i == days.lastIndex }
        val pm = ctx.packageManager
        val label = { pkg: String -> ManagementProvider.appLabel(pm, pkg) }
        val dayLabel = SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM"), Locale.getDefault())
        val time = DateFormat.getTimeFormat(ctx)
        val today = str(R.string.perm_screen_today_label)
        fun dayName(i: Int) = if (i == days.lastIndex) today else dayLabel.format(Date(days[i]))
        fun dayEnd(i: Int) = if (i == days.lastIndex) now else days[i + 1]
        fun dur(ms: Long) = Fmt.duration(ms, maxUnits = 2)

        return buildSignals(category) {
            add("today", str(R.string.perm_screen_today_name), str(R.string.perm_screen_today_why)) {
                dur(log.sessions.sumOf { overlap(it, days.last(), now) })
            }
            pairs("daily", str(R.string.perm_screen_daily_name), str(R.string.perm_screen_daily_why)) {
                covered.reversed().map { i -> dayName(i) to dur(log.sessions.sumOf { overlap(it, days[i], dayEnd(i)) }) }
            }
            pairs("topApps", str(R.string.perm_screen_top_apps_name), str(R.string.perm_screen_top_apps_why)) {
                val from = covered.firstOrNull()?.let { days[it] } ?: days.last()
                log.sessions.groupBy { it.pkg }
                    .mapValues { (_, list) -> list.sumOf { overlap(it, from, now) } }
                    .filterValues { it >= 60_000 }
                    .entries.sortedByDescending { it.value }
                    .take(TOP_APPS)
                    .map { (pkg, ms) -> label(pkg) to dur(ms) }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                pairs("unlocks", str(R.string.perm_screen_unlocks_name), str(R.string.perm_screen_unlocks_why, Device.noun)) {
                    val fullDays = covered.filter { it != days.lastIndex }
                    val average = if (fullDays.isEmpty()) null else fullDays.sumOf { i -> log.unlocks.count { it in days[i] until days[i + 1] } } / fullDays.size
                    listOf(
                        today to log.unlocks.count { it >= days.last() },
                        str(R.string.perm_screen_unlocks_average_label) to average,
                    )
                }
            }
            val nights = covered.reversed().take(NIGHTS).mapNotNull { i -> sleep(log, days[i], now)?.let { i to it } }
            pairs("sleep", str(R.string.perm_screen_sleep_name), str(R.string.perm_screen_sleep_why)) {
                nights.map { (i, gap) ->
                    dayName(i) to str(R.string.perm_screen_sleep_value, time.format(Date(gap.first)), time.format(Date(gap.last)), dur(gap.last - gap.first))
                }
            }
            pairs("firstApp", str(R.string.perm_screen_first_app_name), str(R.string.perm_screen_first_app_why)) {
                nights.mapNotNull { (i, gap) ->
                    val first = log.sessions.firstOrNull { it.start >= gap.last && it.start - gap.last < 2 * 3_600_000L } ?: return@mapNotNull null
                    dayName(i) to str(R.string.perm_screen_first_app_value, label(first.pkg), time.format(Date(first.start)))
                }
            }
            pairs("history", str(R.string.perm_screen_history_name), str(R.string.perm_screen_history_why)) {
                val yearly = usm.queryUsageStats(UsageStatsManager.INTERVAL_YEARLY, 0, now).filter { it.totalTimeInForeground > 0 }
                val since = yearly.minOfOrNull { it.firstTimeStamp } ?: return@pairs null
                listOf(
                    str(R.string.perm_screen_history_since_label) to "${java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(Date(since))} (${Fmt.ago(since)})",
                    str(R.string.perm_screen_history_apps_label) to yearly.map { it.packageName }.distinct().size,
                )
            }
        }
    }

    /** Midnight of today and the six days before it, oldest first. Calendar handles daylight saving shifts. */
    private fun dayStarts(now: Long): List<Long> = (DAYS - 1 downTo 0).map { back ->
        Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -back)
        }.timeInMillis
    }

    private fun overlap(s: AppSessions.Session, from: Long, to: Long): Long = (minOf(s.end, to) - maxOf(s.start, from)).coerceAtLeast(0)

    private fun read(ctx: Context, usm: UsageStatsManager, from: Long, now: Long): Log {
        // Time on the home screen isn't app use. Android's Settings app also counts as a home screen
        // on paper: it has a stand-in for the time before the first unlock, with a negative priority.
        val homes = ctx.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .filter { it.priority >= 0 }
            .map { it.activityInfo.packageName }
            .toSet()

        val apps = AppSessions(homes, reportsStops = Build.VERSION.SDK_INT >= 29)
        val screen = mutableListOf<LongRange>()
        val unlocks = mutableListOf<Long>()
        var first: Long? = null
        var screenOn: Long? = null

        fun closeScreen(t: Long) {
            screenOn?.let { if (t > it) screen += it..t }
            screenOn = null
        }

        val events = usm.queryEvents(from, now)
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            val t = e.timeStamp
            if (first == null) first = t
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> apps.resumed(t, e.packageName, e.className)
                UsageEvents.Event.ACTIVITY_PAUSED -> apps.paused(t, e.packageName, e.className)
                23 /* ACTIVITY_STOPPED */ -> apps.stopped(t, e.packageName, e.className)
                15 /* SCREEN_INTERACTIVE */ -> {
                    apps.displayOn(t)
                    if (screenOn == null) screenOn = t
                }
                16 /* SCREEN_NON_INTERACTIVE */ -> {
                    apps.displayOff(t)
                    closeScreen(t)
                }
                26 /* DEVICE_SHUTDOWN */ -> {
                    apps.shutdown(t)
                    closeScreen(t)
                }
                27 /* DEVICE_STARTUP */ -> apps.displayOn(t)
                18 /* KEYGUARD_HIDDEN */ -> {
                    apps.displayOn(t)
                    unlocks += t
                }
            }
        }
        apps.close(now)
        closeScreen(now)
        val awake = if (screen.isNotEmpty()) screen else apps.sessions.map { it.start..it.end }
        return Log(apps.sessions, awake, unlocks, first)
    }

    /**
     * The longest stretch without screen use between 6 pm the evening before [dayStart] and
     * 2 pm that day. Three hours or more counts as a night's sleep.
     */
    private fun sleep(log: Log, dayStart: Long, now: Long): LongRange? {
        val from = dayStart - 6 * 3_600_000L
        val to = minOf(dayStart + 14 * 3_600_000L, now)
        if (log.firstEventMs == null || log.firstEventMs > from || to <= from) return null
        var cursor = from
        var best: LongRange? = null
        fun consider(end: Long) {
            if (end - cursor > (best?.let { it.last - it.first } ?: 0L)) best = cursor..end
        }
        log.awake.filter { it.last > from && it.first < to }.sortedBy { it.first }.forEach { r ->
            consider(maxOf(r.first, from))
            cursor = maxOf(cursor, minOf(r.last, to))
        }
        if (to < now) consider(to)
        return best?.takeIf { it.last - it.first >= MIN_SLEEP_MS }
    }
}
