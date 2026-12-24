package app.glimpse.providers

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.location.LocationManager
import android.media.RingtoneManager
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings
import android.text.format.DateUtils
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.DisplayHint
import app.glimpse.model.Fmt
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.Locale
import kotlin.math.roundToInt

object DeviceIdentityProvider : SignalProvider {
    override val category = SignalCategory.DEVICE_IDENTITY

    @SuppressLint("HardwareIds")
    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        add("manufacturer", str(R.string.dev_identity_manufacturer_name), str(R.string.dev_identity_manufacturer_why, noun)) { Build.MANUFACTURER }
        add("model", str(R.string.dev_identity_model_name), str(R.string.dev_identity_model_why)) { Build.MODEL }
        pairs("codenames", str(R.string.dev_identity_codenames_name), str(R.string.dev_identity_codenames_why)) {
            listOf(
                str(R.string.dev_identity_codenames_brand_label) to Build.BRAND,
                str(R.string.dev_identity_codenames_device_label) to Build.DEVICE,
                str(R.string.dev_identity_codenames_product_label) to Build.PRODUCT,
                str(R.string.dev_identity_codenames_hardware_label) to Build.HARDWARE,
                str(R.string.dev_identity_codenames_board_label) to Build.BOARD,
            )
        }
        if (Build.VERSION.SDK_INT >= 31) {
            pairs("soc", str(R.string.dev_identity_soc_name), str(R.string.dev_identity_soc_why), DisplayHint.COMPOUND) {
                listOf(
                    str(R.string.dev_identity_soc_maker_label) to Build.SOC_MANUFACTURER,
                    str(R.string.dev_identity_soc_model_label) to Build.SOC_MODEL,
                )
            }
        }
        add("deviceName", str(R.string.dev_identity_device_name_name), str(R.string.dev_identity_device_name_why)) {
            Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)
        }
        add("androidId", str(R.string.dev_identity_android_id_name), str(R.string.dev_identity_android_id_why, noun)) {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
        }
        add("setup", str(R.string.dev_identity_setup_name), str(R.string.dev_identity_setup_why)) {
            Device.setupTimeMs(ctx)?.let { Fmt.date(it) }
        }
        add("fingerprint", str(R.string.dev_identity_fingerprint_name), str(R.string.dev_identity_fingerprint_why)) { Build.FINGERPRINT }
        tags("abis", str(R.string.dev_identity_abis_name), str(R.string.dev_identity_abis_why)) { Build.SUPPORTED_ABIS.toList() }
        add("bootloader", str(R.string.dev_identity_bootloader_name), str(R.string.dev_identity_bootloader_why)) {
            Build.BOOTLOADER.takeIf { it != Build.UNKNOWN }
        }
        add("radio", str(R.string.dev_identity_radio_name), str(R.string.dev_identity_radio_why)) {
            Build.getRadioVersion()?.takeIf { it.isNotBlank() }
        }
        add("buildTime", str(R.string.dev_identity_build_time_name), str(R.string.dev_identity_build_time_why, noun)) { Fmt.date(Build.TIME) }
    }
}

object SystemInfoProvider : SignalProvider {
    override val category = SignalCategory.SYSTEM_INFO

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val am = ctx.getSystemService(ActivityManager::class.java)
        add("version", str(R.string.dev_sysinfo_version_name), str(R.string.dev_sysinfo_version_why)) {
            "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        }
        add("patch", str(R.string.dev_sysinfo_patch_name), str(R.string.dev_sysinfo_patch_why)) { Build.VERSION.SECURITY_PATCH }
        pairs("build", str(R.string.dev_sysinfo_build_name), str(R.string.dev_sysinfo_build_why, noun)) {
            listOf(
                str(R.string.dev_sysinfo_build_id_label) to Build.ID,
                str(R.string.dev_sysinfo_build_incremental_label) to Build.VERSION.INCREMENTAL,
                str(R.string.dev_sysinfo_build_type_label) to Build.TYPE,
                str(R.string.dev_sysinfo_build_tags_label) to Build.TAGS,
            )
        }
        add("kernel", str(R.string.dev_sysinfo_kernel_name), str(R.string.dev_sysinfo_kernel_why)) { System.getProperty("os.version") }
        add("uptime", str(R.string.dev_sysinfo_uptime_name), str(R.string.dev_sysinfo_uptime_why, noun)) {
            Fmt.duration(SystemClock.elapsedRealtime())
        }
        add("bootTime", str(R.string.dev_sysinfo_boot_time_name), str(R.string.dev_sysinfo_boot_time_why, noun)) {
            Fmt.date(Device.bootTimeMs())
        }
        add("cores", str(R.string.dev_sysinfo_cores_name), str(R.string.dev_sysinfo_cores_why)) { Runtime.getRuntime().availableProcessors() }
        pairs("freq", str(R.string.dev_sysinfo_freq_name), str(R.string.dev_sysinfo_freq_why)) {
            (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i ->
                val khz = runCatching {
                    File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
                }.getOrNull() ?: return@mapNotNull null
                str(R.string.dev_sysinfo_freq_core_label, i) to Fmt.num("%.2f GHz", khz / 1_000_000.0)
            }
        }
        pairs("memory", str(R.string.dev_sysinfo_memory_name), str(R.string.dev_sysinfo_memory_why), DisplayHint.COMPOUND) {
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            listOf(
                str(R.string.dev_sysinfo_memory_total_label) to Fmt.bytes(mi.totalMem),
                str(R.string.dev_sysinfo_memory_available_label) to Fmt.bytes(mi.availMem),
            )
        }
        add("lowRam", str(R.string.dev_sysinfo_low_ram_name), str(R.string.dev_sysinfo_low_ram_why)) { am.isLowRamDevice }
        if (Build.VERSION.SDK_INT >= 31) {
            add("perfClass", str(R.string.dev_sysinfo_perf_class_name), str(R.string.dev_sysinfo_perf_class_why)) {
                Build.VERSION.MEDIA_PERFORMANCE_CLASS
            }
        }
        add("root", str(R.string.dev_sysinfo_root_name), str(R.string.dev_sysinfo_root_why)) {
            val paths = listOf(
                "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
                "/data/local/xbin/su", "/data/local/bin/su", "/system/app/Superuser.apk",
                "/data/adb/magisk",
            )
            paths.filter { File(it).exists() }.ifEmpty { listOf(str(R.string.dev_sysinfo_root_none_value)) }
        }
        add("runtime", str(R.string.dev_sysinfo_runtime_name), str(R.string.dev_sysinfo_runtime_why)) {
            "${System.getProperty("java.vm.name")} ${System.getProperty("java.vm.version")}"
        }
        tags("features", str(R.string.dev_sysinfo_features_name), str(R.string.dev_sysinfo_features_why, noun)) {
            ctx.packageManager.systemAvailableFeatures
                .mapNotNull { it.name }
                .map { it.removePrefix("android.hardware.").removePrefix("android.software.") }
                .sorted()
        }
    }
}

object SystemSettingsProvider : SignalProvider {
    override val category = SignalCategory.SYSTEM_SETTINGS

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val cr = ctx.contentResolver
        fun global(name: String) = Settings.Global.getString(cr, name)
        fun system(name: String) = Settings.System.getString(cr, name)
        fun on(value: String?) = value == "1"

        add("bootCount", str(R.string.dev_settings_boot_count_name), str(R.string.dev_settings_boot_count_why, noun)) {
            global(Settings.Global.BOOT_COUNT)
        }
        add("developer", str(R.string.dev_settings_developer_name), str(R.string.dev_settings_developer_why)) {
            on(global(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED))
        }
        add("adb", str(R.string.dev_settings_adb_name), str(R.string.dev_settings_adb_why, noun)) { on(global(Settings.Global.ADB_ENABLED)) }
        add("lock", str(R.string.dev_settings_lock_name), str(R.string.dev_settings_lock_why, noun)) {
            ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure
        }
        if (Build.VERSION.SDK_INT >= 36) {
            add("advancedProtection", str(R.string.dev_settings_advanced_protection_name), str(R.string.dev_settings_advanced_protection_why)) {
                advancedProtection(ctx)?.let { str(if (it) R.string.common_on else R.string.common_off) }
            }
        }
        pairs("alarm", str(R.string.dev_settings_alarm_name), str(R.string.dev_settings_alarm_why)) { nextAlarm(ctx) }
        add("timeout", str(R.string.dev_settings_timeout_name), str(R.string.dev_settings_timeout_why)) {
            system(Settings.System.SCREEN_OFF_TIMEOUT)?.toLongOrNull()?.let { Fmt.duration(it) }
        }
        pairs("brightness", str(R.string.dev_settings_brightness_name), str(R.string.dev_settings_brightness_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.dev_settings_brightness_level_label) to system(Settings.System.SCREEN_BRIGHTNESS)?.let { "$it / 255" },
                str(R.string.dev_settings_brightness_adaptive_label) to on(system(Settings.System.SCREEN_BRIGHTNESS_MODE)),
            )
        }
        add("rotation", str(R.string.dev_settings_rotation_name), str(R.string.dev_settings_rotation_why, noun)) {
            on(system(Settings.System.ACCELEROMETER_ROTATION))
        }
        pairs("feedback", str(R.string.dev_settings_feedback_name), str(R.string.dev_settings_feedback_why)) {
            listOf(
                str(R.string.dev_settings_feedback_haptic_label) to on(system(Settings.System.HAPTIC_FEEDBACK_ENABLED)),
                str(R.string.dev_settings_feedback_touch_sounds_label) to on(system(Settings.System.SOUND_EFFECTS_ENABLED)),
                str(R.string.dev_settings_feedback_dtmf_label) to on(system(Settings.System.DTMF_TONE_WHEN_DIALING)),
            )
        }
        pairs("sounds", str(R.string.dev_settings_sounds_name), str(R.string.dev_settings_sounds_why)) {
            fun title(setting: String): String {
                val raw = system(setting) ?: return str(R.string.dev_settings_sounds_silent_value)
                return runCatching { RingtoneManager.getRingtone(ctx, Uri.parse(raw))?.getTitle(ctx) }.getOrNull() ?: raw
            }
            listOf(
                str(R.string.dev_settings_sounds_ringtone_label) to title(Settings.System.RINGTONE),
                str(R.string.dev_settings_sounds_notifications_label) to title(Settings.System.NOTIFICATION_SOUND),
                str(R.string.dev_settings_sounds_alarm_label) to title(Settings.System.ALARM_ALERT),
            )
        }
        pairs("time", str(R.string.dev_settings_time_name), str(R.string.dev_settings_time_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.dev_settings_time_time_label) to on(global(Settings.Global.AUTO_TIME)),
                str(R.string.dev_settings_time_zone_label) to on(global(Settings.Global.AUTO_TIME_ZONE)),
            )
        }
        pairs("radios", str(R.string.dev_settings_radios_name), str(R.string.dev_settings_radios_why)) {
            listOf(
                str(R.string.dev_settings_radios_airplane_label) to on(global(Settings.Global.AIRPLANE_MODE_ON)),
                "Wi-Fi" to (global(Settings.Global.WIFI_ON)?.let { it != "0" }),
                "Bluetooth" to on(global(Settings.Global.BLUETOOTH_ON)),
                "NFC" to (NfcAdapter.getDefaultAdapter(ctx)?.isEnabled ?: str(R.string.common_not_present)),
                str(R.string.dev_settings_radios_location_label) to if (Build.VERSION.SDK_INT >= 28) ctx.getSystemService(LocationManager::class.java).isLocationEnabled else null,
                str(R.string.dev_settings_radios_roaming_label) to on(global(Settings.Global.DATA_ROAMING)),
            )
        }
        add("dnd", str(R.string.dev_settings_dnd_name), str(R.string.dev_settings_dnd_why)) {
            when (ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter) {
                NotificationManager.INTERRUPTION_FILTER_ALL -> str(R.string.common_off)
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> str(R.string.dev_settings_dnd_priority_value)
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> str(R.string.dev_settings_dnd_alarms_value)
                NotificationManager.INTERRUPTION_FILTER_NONE -> str(R.string.dev_settings_dnd_silence_value)
                else -> str(R.string.common_unknown)
            }
        }
        add("dark", str(R.string.dev_settings_dark_name), str(R.string.dev_settings_dark_why, noun)) {
            (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        add("wallpaperId", str(R.string.dev_settings_wallpaper_id_name), str(R.string.dev_settings_wallpaper_id_why)) {
            WallpaperManager.getInstance(ctx).getWallpaperId(WallpaperManager.FLAG_SYSTEM).takeIf { it >= 0 }
        }
        add("liveWallpaper", str(R.string.dev_settings_live_wallpaper_name), str(R.string.dev_settings_live_wallpaper_why)) {
            WallpaperManager.getInstance(ctx).wallpaperInfo?.loadLabel(ctx.packageManager)?.toString()
                ?: str(R.string.dev_settings_live_wallpaper_none_value)
        }
        if (Build.VERSION.SDK_INT >= 27) {
            pairs("wallpaperColors", str(R.string.dev_settings_wallpaper_colors_name), str(R.string.dev_settings_wallpaper_colors_why)) {
                val wm = WallpaperManager.getInstance(ctx)
                val home = wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM) ?: return@pairs null
                // The lock screen only has its own colors when it uses a different wallpaper.
                val lock = wm.getWallpaperColors(WallpaperManager.FLAG_LOCK)
                val dark = if (Build.VERSION.SDK_INT >= 31) home.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_THEME != 0 else null
                listOf(
                    str(R.string.dev_settings_wallpaper_colors_main_label) to hexColor(home.primaryColor.toArgb()),
                    str(R.string.dev_settings_wallpaper_colors_second_label) to home.secondaryColor?.let { hexColor(it.toArgb()) },
                    str(R.string.dev_settings_wallpaper_colors_third_label) to home.tertiaryColor?.let { hexColor(it.toArgb()) },
                    str(R.string.dev_settings_wallpaper_colors_lock_label) to lock?.let { hexColor(it.primaryColor.toArgb()) },
                    str(R.string.dev_settings_wallpaper_colors_dark_label) to dark,
                )
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            pairs("themeColors", str(R.string.dev_settings_theme_colors_name), str(R.string.dev_settings_theme_colors_why)) {
                listOf(
                    R.string.dev_settings_theme_colors_accent_label to android.R.color.system_accent1_500,
                    R.string.dev_settings_theme_colors_accent2_label to android.R.color.system_accent2_500,
                    R.string.dev_settings_theme_colors_accent3_label to android.R.color.system_accent3_500,
                    R.string.dev_settings_theme_colors_neutral_label to android.R.color.system_neutral1_500,
                ).map { (label, color) -> str(label) to hexColor(ctx.getColor(color)) }
            }
        }
    }

    /** When the next alarm rings and the app that set it, which Android tells any app. Empty when no alarm is set. */
    private fun nextAlarm(ctx: Context): List<Pair<String, String?>> {
        val alarm = ctx.getSystemService(AlarmManager::class.java).nextAlarmClock ?: return emptyList()
        val format = DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
        val pm = ctx.packageManager
        // The app's name is only visible for apps with a home screen icon, so fall back to its package name.
        val app = alarm.showIntent?.creatorPackage?.let { pkg ->
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        }
        return listOf(
            str(R.string.dev_settings_alarm_time_label) to DateUtils.formatDateTime(ctx, alarm.triggerTime, format),
            str(R.string.dev_settings_alarm_app_label) to app,
        )
    }

    /** Android 16's AdvancedProtectionManager, called by name because Glimpse is compiled against Android 15. */
    private fun advancedProtection(ctx: Context): Boolean? {
        val type = Class.forName("android.security.advancedprotection.AdvancedProtectionManager")
        val manager = ctx.getSystemService(type) ?: return null
        return try {
            type.getMethod("isAdvancedProtectionEnabled").invoke(manager) as? Boolean
        } catch (e: InvocationTargetException) {
            throw e.cause ?: e
        }
    }

    private fun hexColor(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)
}

object BatteryProvider : SignalProvider {
    override val category = SignalCategory.BATTERY

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pm = ctx.getSystemService(PowerManager::class.java)
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else null

        add("level", str(R.string.dev_battery_level_name), str(R.string.dev_battery_level_why, noun)) {
            pct?.let { "$it%" }
        }
        add("status", str(R.string.dev_battery_status_name), str(R.string.dev_battery_status_why)) {
            val status = when (intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
                BatteryManager.BATTERY_STATUS_CHARGING -> str(R.string.dev_battery_status_charging_value)
                BatteryManager.BATTERY_STATUS_DISCHARGING -> str(R.string.dev_battery_status_discharging_value)
                BatteryManager.BATTERY_STATUS_FULL -> str(R.string.dev_battery_status_full_value)
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> str(R.string.dev_battery_not_charging_value)
                else -> str(R.string.common_unknown)
            }
            val plug = when (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
                BatteryManager.BATTERY_PLUGGED_AC -> str(R.string.dev_battery_plug_ac_value)
                BatteryManager.BATTERY_PLUGGED_USB -> "USB"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> str(R.string.dev_battery_plug_wireless_value)
                BatteryManager.BATTERY_PLUGGED_DOCK -> str(R.string.dev_battery_plug_dock_value)
                else -> null
            }
            plug?.let { str(R.string.dev_battery_status_with_plug_value, status, it) } ?: status
        }
        add("health", str(R.string.dev_battery_health_name), str(R.string.dev_battery_health_why)) {
            when (intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
                BatteryManager.BATTERY_HEALTH_GOOD -> str(R.string.dev_battery_health_good_value)
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> str(R.string.dev_battery_health_overheat_value)
                BatteryManager.BATTERY_HEALTH_DEAD -> str(R.string.dev_battery_health_dead_value)
                BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> str(R.string.dev_battery_health_over_voltage_value)
                BatteryManager.BATTERY_HEALTH_COLD -> str(R.string.dev_battery_health_cold_value)
                BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> str(R.string.dev_battery_health_failure_value)
                else -> str(R.string.common_unknown)
            }
        }
        if (Build.VERSION.SDK_INT >= 34) {
            add("cycles", str(R.string.dev_battery_cycles_name), str(R.string.dev_battery_cycles_why, noun)) {
                intent?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)?.takeIf { it >= 0 }
            }
        }
        add("capacity", str(R.string.dev_battery_capacity_name), str(R.string.dev_battery_capacity_why)) {
            val counter = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            if (counter > 0 && pct != null && pct > 0) "${(counter / 1000.0 / (pct / 100.0)).roundToInt()} mAh" else null
        }
        pairs("electrical", str(R.string.dev_battery_electrical_name), str(R.string.dev_battery_electrical_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.dev_battery_electrical_temperature_label) to intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                    ?.takeIf { it != Int.MIN_VALUE }?.let { Fmt.num("%.1f °C", it / 10.0) },
                str(R.string.dev_battery_electrical_voltage_label) to intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                    ?.takeIf { it > 0 }?.let { "$it mV" },
                str(R.string.dev_battery_electrical_current_label) to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                    .takeIf { it != Int.MIN_VALUE && it != 0 }?.let { "${it / 1000} mA" },
            )
        }
        add("technology", str(R.string.dev_battery_technology_name), str(R.string.dev_battery_technology_why)) {
            intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            add("chargeTime", str(R.string.dev_battery_charge_time_name), str(R.string.dev_battery_charge_time_why)) {
                bm.computeChargeTimeRemaining().takeIf { it > 0 }?.let { Fmt.duration(it, 2) } ?: str(R.string.dev_battery_not_charging_value)
            }
        }
        pairs("power", str(R.string.dev_battery_power_name), str(R.string.dev_battery_power_why)) {
            listOf(
                str(R.string.dev_battery_power_saver_label) to pm.isPowerSaveMode,
                str(R.string.dev_battery_power_doze_label) to pm.isDeviceIdleMode,
                str(R.string.dev_battery_power_screen_on_label) to pm.isInteractive,
                str(R.string.dev_battery_power_unrestricted_label) to pm.isIgnoringBatteryOptimizations(ctx.packageName),
            )
        }
        if (Build.VERSION.SDK_INT >= 29) {
            add("thermal", str(R.string.dev_battery_thermal_name), str(R.string.dev_battery_thermal_why, noun)) {
                when (pm.currentThermalStatus) {
                    PowerManager.THERMAL_STATUS_NONE -> str(R.string.dev_battery_thermal_normal_value)
                    PowerManager.THERMAL_STATUS_LIGHT -> str(R.string.dev_battery_thermal_light_value)
                    PowerManager.THERMAL_STATUS_MODERATE -> str(R.string.dev_battery_thermal_moderate_value)
                    PowerManager.THERMAL_STATUS_SEVERE -> str(R.string.dev_battery_thermal_severe_value)
                    PowerManager.THERMAL_STATUS_CRITICAL -> str(R.string.dev_battery_thermal_critical_value)
                    PowerManager.THERMAL_STATUS_EMERGENCY -> str(R.string.dev_battery_thermal_emergency_value)
                    PowerManager.THERMAL_STATUS_SHUTDOWN -> str(R.string.dev_battery_thermal_shutdown_value)
                    else -> str(R.string.common_unknown)
                }
            }
        }
    }
}

object StorageProvider : SignalProvider {
    override val category = SignalCategory.STORAGE

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val stats = ctx.getSystemService(StorageStatsManager::class.java)
        val sm = ctx.getSystemService(StorageManager::class.java)
        val total = runCatching { stats.getTotalBytes(StorageManager.UUID_DEFAULT) }.getOrNull()
            ?: StatFs(Environment.getDataDirectory().path).totalBytes

        add("tier", str(R.string.dev_storage_tier_name), str(R.string.dev_storage_tier_why, noun)) { "${Device.storageTierGb(total)} GB" }
        add("exact", str(R.string.dev_storage_exact_name), str(R.string.dev_storage_exact_why)) { str(R.string.dev_storage_exact_value, total) }
        add("free", str(R.string.dev_storage_free_name), str(R.string.dev_storage_free_why)) {
            val free = runCatching { stats.getFreeBytes(StorageManager.UUID_DEFAULT) }.getOrNull()
                ?: StatFs(Environment.getDataDirectory().path).availableBytes
            str(R.string.dev_storage_free_value, Fmt.bytes(free), free)
        }
        pairs("volumes", str(R.string.dev_storage_volumes_name), str(R.string.dev_storage_volumes_why)) {
            sm.storageVolumes.map { v ->
                val traits = listOfNotNull(
                    if (v.isPrimary) str(R.string.dev_storage_volumes_primary_value) else null,
                    if (v.isRemovable) str(R.string.dev_storage_volumes_removable_value) else null,
                    if (v.isEmulated) str(R.string.dev_storage_volumes_emulated_value) else null,
                    v.state,
                    v.uuid?.let { str(R.string.dev_storage_volumes_id_value, it) },
                )
                v.getDescription(ctx) to traits.joinToString(", ")
            }
        }
        add("external", str(R.string.dev_storage_external_name), str(R.string.dev_storage_external_why)) { Environment.getExternalStorageState() }
    }
}
