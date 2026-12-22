package app.glimpse.providers

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MicrophoneInfo
import android.os.Build
import android.os.LocaleList
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.format.DateFormat
import android.util.DisplayMetrics
import android.view.Display
import android.view.RoundedCorner
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.CaptioningManager
import android.view.inputmethod.InputMethodManager
import android.view.textclassifier.TextClassifier
import androidx.core.text.util.LocalePreferences
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.DisplayHint
import app.glimpse.model.Fmt
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.plural
import app.glimpse.model.str
import java.text.NumberFormat
import java.util.Calendar
import java.util.Currency
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlin.math.sqrt

object DisplayProvider : SignalProvider {
    override val category = SignalCategory.DISPLAY

    override suspend fun collect(ctx: Context): List<Signal> {
        val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            ?: return emptyList()
        val metrics = ctx.resources.displayMetrics
        val config = ctx.resources.configuration
        val mode = display.mode
        return buildSignals(category) {
            add("resolution", str(R.string.scr_display_resolution_name), str(R.string.scr_display_resolution_why)) {
                "${mode.physicalWidth} × ${mode.physicalHeight}"
            }
            pairs("density", str(R.string.scr_display_density_name), str(R.string.scr_display_density_why)) {
                listOf(
                    str(R.string.scr_display_density_density_label) to "${metrics.densityDpi} dpi",
                    str(R.string.scr_display_density_scale_label) to metrics.density,
                    str(R.string.scr_display_density_exact_x_label) to Fmt.num("%.2f dpi", metrics.xdpi),
                    str(R.string.scr_display_density_exact_y_label) to Fmt.num("%.2f dpi", metrics.ydpi),
                )
            }
            add("size", str(R.string.scr_display_size_name), str(R.string.scr_display_size_why)) {
                val w = mode.physicalWidth / metrics.xdpi
                val h = mode.physicalHeight / metrics.ydpi
                Fmt.num("%.1f in", sqrt(w * w + h * h))
            }
            add("refresh", str(R.string.scr_display_refresh_name), str(R.string.scr_display_refresh_why)) { Fmt.num("%.0f Hz", display.refreshRate) }
            tags("modes", str(R.string.scr_display_modes_name), str(R.string.scr_display_modes_why)) {
                display.supportedModes.map { "${it.physicalWidth}×${it.physicalHeight} @ ${Fmt.num("%.0f", it.refreshRate)} Hz" }.distinct()
            }
            tags("hdr", str(R.string.scr_display_hdr_name), str(R.string.scr_display_hdr_why)) {
                @Suppress("DEPRECATION")
                display.hdrCapabilities?.supportedHdrTypes?.map {
                    when (it) {
                        1 -> "Dolby Vision"
                        2 -> "HDR10"
                        3 -> "HLG"
                        4 -> "HDR10+"
                        else -> str(R.string.scr_display_hdr_other_value, it)
                    }
                } ?: emptyList()
            }
            pairs("color", str(R.string.scr_display_color_name), str(R.string.scr_display_color_why)) {
                listOf(
                    str(R.string.scr_display_color_wide_label) to display.isWideColorGamut,
                    "HDR" to display.isHdr,
                    str(R.string.scr_display_color_space_label) to
                        if (Build.VERSION.SDK_INT >= 29) display.preferredWideGamutColorSpace?.name else null,
                )
            }
            if (Build.VERSION.SDK_INT >= 29) {
                pairs("cutout", str(R.string.scr_display_cutout_name), str(R.string.scr_display_cutout_why)) {
                    val cutout = display.cutout
                    if (cutout == null) {
                        listOf(str(R.string.scr_display_cutout_cutout_label) to str(R.string.scr_display_cutout_none_value))
                    } else {
                        val shape = str(R.string.scr_display_cutout_shape_label)
                        listOf(
                            str(R.string.scr_display_cutout_top_label) to "${cutout.safeInsetTop} px",
                            str(R.string.scr_display_cutout_bottom_label) to "${cutout.safeInsetBottom} px",
                            str(R.string.scr_display_cutout_left_label) to "${cutout.safeInsetLeft} px",
                            str(R.string.scr_display_cutout_right_label) to "${cutout.safeInsetRight} px",
                        ) + cutout.boundingRects.map { shape to it.toShortString() }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 31) {
                pairs("corners", str(R.string.scr_display_corners_name), str(R.string.scr_display_corners_why), DisplayHint.COMPOUND) {
                    listOf(
                        str(R.string.scr_display_corners_top_label) to display.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius,
                        str(R.string.scr_display_corners_bottom_label) to display.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius,
                    )
                }
            }
            pairs("window", str(R.string.scr_display_window_name), str(R.string.scr_display_window_why), DisplayHint.COMPOUND) {
                listOf(
                    str(R.string.scr_display_window_width_label) to "${config.screenWidthDp} dp",
                    str(R.string.scr_display_window_height_label) to "${config.screenHeightDp} dp",
                    str(R.string.scr_display_window_smallest_label) to "${config.smallestScreenWidthDp} dp",
                )
            }
            add("name", str(R.string.scr_display_name_name), str(R.string.scr_display_name_why)) { display.name }
        }
    }
}

object AudioProvider : SignalProvider {
    override val category = SignalCategory.AUDIO

    fun typeName(type: Int): String = when (type) {
        1 -> str(R.string.scr_audio_type_earpiece_label)
        2 -> str(R.string.scr_audio_type_speaker_label)
        3 -> str(R.string.scr_audio_type_wired_headset_label)
        4 -> str(R.string.scr_audio_type_wired_headphones_label)
        7 -> str(R.string.scr_audio_type_bt_calls_label)
        8 -> "Bluetooth"
        9 -> "HDMI"
        11 -> str(R.string.scr_audio_type_usb_device_label)
        12 -> str(R.string.scr_audio_type_usb_accessory_label)
        13 -> str(R.string.scr_audio_type_dock_label)
        15 -> str(R.string.scr_audio_type_mic_label)
        16 -> str(R.string.scr_audio_type_fm_label)
        18 -> str(R.string.scr_audio_type_telephony_label)
        22 -> str(R.string.scr_audio_type_usb_headset_label)
        23 -> str(R.string.scr_audio_type_hearing_aid_label)
        24 -> str(R.string.scr_audio_type_speaker_safe_label)
        25 -> str(R.string.scr_audio_type_remote_submix_label)
        26 -> str(R.string.scr_audio_type_ble_headset_label)
        27 -> str(R.string.scr_audio_type_ble_speaker_label)
        30 -> str(R.string.scr_audio_type_ble_broadcast_label)
        else -> str(R.string.scr_audio_type_other_label, type)
    }

    /** Accessory types whose product name is set by the user or pairing, not the factory. */
    val personalTypes = setOf(7, 8, 22, 23, 26, 27)

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val am = ctx.getSystemService(AudioManager::class.java)
        pairs("outputs", str(R.string.scr_audio_outputs_name), str(R.string.scr_audio_outputs_why)) {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { typeName(it.type) to it.productName.toString() }
        }
        pairs("inputs", str(R.string.scr_audio_inputs_name), str(R.string.scr_audio_inputs_why)) {
            am.getDevices(AudioManager.GET_DEVICES_INPUTS).map { typeName(it.type) to it.productName.toString() }
        }
        pairs("volumes", str(R.string.scr_audio_volumes_name), str(R.string.scr_audio_volumes_why)) {
            listOf(
                AudioManager.STREAM_MUSIC to R.string.scr_audio_volumes_media_label,
                AudioManager.STREAM_RING to R.string.scr_audio_volumes_ring_label,
                AudioManager.STREAM_NOTIFICATION to R.string.scr_audio_volumes_notifications_label,
                AudioManager.STREAM_ALARM to R.string.scr_audio_volumes_alarm_label,
                AudioManager.STREAM_VOICE_CALL to R.string.scr_audio_volumes_calls_label,
                AudioManager.STREAM_SYSTEM to R.string.scr_audio_volumes_system_label,
            ).map { (stream, label) -> str(label) to "${am.getStreamVolume(stream)} / ${am.getStreamMaxVolume(stream)}" }
        }
        add("ringer", str(R.string.scr_audio_ringer_name), str(R.string.scr_audio_ringer_why)) {
            when (am.ringerMode) {
                AudioManager.RINGER_MODE_NORMAL -> str(R.string.scr_audio_ringer_sound_value)
                AudioManager.RINGER_MODE_VIBRATE -> str(R.string.scr_audio_ringer_vibrate_value)
                AudioManager.RINGER_MODE_SILENT -> str(R.string.scr_audio_ringer_silent_value)
                else -> str(R.string.common_unknown)
            }
        }
        add("playing", str(R.string.scr_audio_playing_name), str(R.string.scr_audio_playing_why)) { am.isMusicActive }
        pairs("engine", str(R.string.scr_audio_engine_name), str(R.string.scr_audio_engine_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.scr_audio_engine_sample_rate_label) to am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.let { "$it Hz" },
                str(R.string.scr_audio_engine_buffer_label) to am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.let { raw ->
                    raw.trim().toIntOrNull()?.let { frames -> plural(R.plurals.scr_audio_engine_buffer_value, frames, frames) } ?: raw
                },
            )
        }
        if (Build.VERSION.SDK_INT >= 28) {
            pairs("mics", str(R.string.scr_audio_mics_name), str(R.string.scr_audio_mics_why, noun)) {
                am.microphones.map { mic ->
                    val where = when (mic.location) {
                        MicrophoneInfo.LOCATION_MAINBODY -> R.string.scr_audio_mics_main_body_value
                        MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> R.string.scr_audio_mics_movable_value
                        MicrophoneInfo.LOCATION_PERIPHERAL -> R.string.scr_audio_mics_accessory_value
                        else -> R.string.scr_audio_mics_unknown_value
                    }
                    mic.description to str(where, mic.address)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 32) {
            pairs("spatial", str(R.string.scr_audio_spatial_name), str(R.string.scr_audio_spatial_why), DisplayHint.COMPOUND) {
                val sp = am.spatializer
                listOf(
                    str(R.string.scr_audio_spatial_available_label) to sp.isAvailable,
                    str(R.string.common_on) to sp.isEnabled,
                    str(R.string.scr_audio_spatial_head_tracking_label) to if (Build.VERSION.SDK_INT >= 33) sp.isHeadTrackerAvailable else null,
                )
            }
        }
        pairs("pro", str(R.string.scr_audio_pro_name), str(R.string.scr_audio_pro_why), DisplayHint.COMPOUND) {
            val pm = ctx.packageManager
            listOf(
                str(R.string.scr_audio_pro_low_latency_label) to pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY),
                str(R.string.scr_audio_pro_pro_label) to pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_PRO),
            )
        }
        add("vibrator", str(R.string.scr_audio_vibrator_name), str(R.string.scr_audio_vibrator_why)) {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                ctx.getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                ctx.getSystemService(Vibrator::class.java)
            }
            when {
                !v.hasVibrator() -> str(R.string.scr_audio_vibrator_none_value)
                v.hasAmplitudeControl() -> str(R.string.scr_audio_vibrator_amplitude_value)
                else -> str(R.string.scr_audio_vibrator_present_value)
            }
        }
    }

    /** Names of connected personal audio accessories, for the highlights screen. */
    fun accessoryNames(ctx: Context): List<String> {
        val am = ctx.getSystemService(AudioManager::class.java)
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in personalTypes }
            .map(AudioDeviceInfo::getProductName)
            .map { it.toString().trim() }
            // Android reports the phone's own model when a device has no name, which isn't the accessory.
            .filter { it.isNotEmpty() && !it.equals(Build.MODEL, ignoreCase = true) }
            .distinct()
    }
}

object AccessibilityProvider : SignalProvider {
    override val category = SignalCategory.ACCESSIBILITY

    /** Reads an undocumented accessibility flag. Newer Android versions may block some of these. */
    fun secureFlag(ctx: Context, name: String): Any =
        runCatching { Settings.Secure.getString(ctx.contentResolver, name) == "1" }.getOrElse { str(R.string.scr_a11y_hidden_value) }

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val config = ctx.resources.configuration
        val am = ctx.getSystemService(AccessibilityManager::class.java)
        add("fontScale", str(R.string.scr_a11y_font_scale_name), str(R.string.scr_a11y_font_scale_why)) {
            "${(config.fontScale * 100).roundToInt()}%"
        }
        add("displaySize", str(R.string.scr_a11y_display_size_name), str(R.string.scr_a11y_display_size_why)) {
            val stable = DisplayMetrics.DENSITY_DEVICE_STABLE
            str(R.string.scr_a11y_display_size_value, (config.densityDpi * 100.0 / stable).roundToInt(), config.densityDpi, stable)
        }
        if (Build.VERSION.SDK_INT >= 31) {
            add("bold", str(R.string.scr_a11y_bold_name), str(R.string.scr_a11y_bold_why)) {
                val adj = config.fontWeightAdjustment
                adj != Int.MAX_VALUE && adj > 0
            }
        }
        add("enabled", str(R.string.scr_a11y_enabled_name), str(R.string.scr_a11y_enabled_why)) { am.isEnabled }
        add("touch", str(R.string.scr_a11y_touch_name), str(R.string.scr_a11y_touch_why)) { am.isTouchExplorationEnabled }
        tags("services", str(R.string.scr_a11y_services_name), str(R.string.scr_a11y_services_why)) {
            am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .map { it.resolveInfo.loadLabel(ctx.packageManager).toString() }
                .distinct()
        }
        pairs("vision", str(R.string.scr_a11y_vision_name), str(R.string.scr_a11y_vision_why)) {
            listOf(
                str(R.string.scr_a11y_vision_high_contrast_label) to secureFlag(ctx, "high_text_contrast_enabled"),
                str(R.string.scr_a11y_vision_inversion_label) to secureFlag(ctx, "accessibility_display_inversion_enabled"),
                str(R.string.scr_a11y_vision_correction_label) to secureFlag(ctx, "accessibility_display_daltonizer_enabled"),
                str(R.string.scr_a11y_vision_magnification_label) to secureFlag(ctx, "accessibility_display_magnification_enabled"),
                str(R.string.scr_a11y_vision_extra_dim_label) to secureFlag(ctx, "reduce_bright_colors_activated"),
            )
        }
        pairs("animations", str(R.string.scr_a11y_animations_name), str(R.string.scr_a11y_animations_why)) {
            val cr = ctx.contentResolver
            listOf(
                str(R.string.scr_a11y_animations_animator_label) to (Settings.Global.getString(cr, Settings.Global.ANIMATOR_DURATION_SCALE) ?: "1.0"),
                str(R.string.scr_a11y_animations_transitions_label) to (Settings.Global.getString(cr, Settings.Global.TRANSITION_ANIMATION_SCALE) ?: "1.0"),
                str(R.string.scr_a11y_animations_windows_label) to (Settings.Global.getString(cr, Settings.Global.WINDOW_ANIMATION_SCALE) ?: "1.0"),
            )
        }
        pairs("captions", str(R.string.scr_a11y_captions_name), str(R.string.scr_a11y_captions_why), DisplayHint.COMPOUND) {
            val cm = ctx.getSystemService(CaptioningManager::class.java)
            listOf(
                str(R.string.common_on) to cm.isEnabled,
                str(R.string.scr_a11y_captions_size_label) to "${(cm.fontScale * 100).roundToInt()}%",
                str(R.string.scr_a11y_captions_language_label) to cm.locale?.toLanguageTag(),
            )
        }
        if (Build.VERSION.SDK_INT >= 29) {
            add("timeout", str(R.string.scr_a11y_timeout_name), str(R.string.scr_a11y_timeout_why)) {
                val ms = am.getRecommendedTimeoutMillis(0, AccessibilityManager.FLAG_CONTENT_TEXT)
                if (ms == 0) str(R.string.scr_a11y_timeout_default_value) else Fmt.duration(ms.toLong())
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            add("audioDescription", str(R.string.scr_a11y_audio_description_name), str(R.string.scr_a11y_audio_description_why)) {
                am.isAudioDescriptionRequested
            }
        }
    }
}

object LocaleProvider : SignalProvider {
    override val category = SignalCategory.LOCALE

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val locale = Locale.getDefault()
        val sample = GregorianCalendar(2026, Calendar.MAY, 27, 15, 45).time
        add("locale", str(R.string.scr_locale_locale_name), str(R.string.scr_locale_locale_why)) { locale.toLanguageTag() }
        tags("languages", str(R.string.scr_locale_languages_name), str(R.string.scr_locale_languages_why)) {
            LocaleList.getDefault().toLanguageTags().split(",")
        }
        add("region", str(R.string.scr_locale_region_name), str(R.string.scr_locale_region_why)) {
            locale.country.takeIf { it.isNotEmpty() }?.let { "${locale.displayCountry} ($it)" }
        }
        pairs("timezone", str(R.string.scr_locale_timezone_name), str(R.string.scr_locale_timezone_why)) {
            val tz = TimeZone.getDefault()
            val offset = tz.getOffset(System.currentTimeMillis()) / 60_000
            listOf(
                str(R.string.scr_locale_timezone_id_label) to tz.id,
                str(R.string.scr_locale_timezone_name_label) to tz.getDisplayName(tz.inDaylightTime(Date()), TimeZone.LONG),
                str(R.string.scr_locale_timezone_offset_label) to Fmt.num("UTC%+d:%02d", offset / 60, kotlin.math.abs(offset % 60)),
                str(R.string.scr_locale_timezone_dst_label) to tz.useDaylightTime(),
            )
        }
        add("clock", str(R.string.scr_locale_clock_name), str(R.string.scr_locale_clock_why)) {
            str(if (DateFormat.is24HourFormat(ctx)) R.string.scr_locale_clock_24h_value else R.string.scr_locale_clock_12h_value)
        }
        add("firstDay", str(R.string.scr_locale_first_day_name), str(R.string.scr_locale_first_day_why)) {
            java.text.DateFormatSymbols(Locale.getDefault()).weekdays[Calendar.getInstance().firstDayOfWeek]
        }
        pairs("regional", str(R.string.scr_locale_regional_name), str(R.string.scr_locale_regional_why)) {
            val ms = runCatching {
                when (Device.measurementSystem(locale)) {
                    "US" -> str(R.string.scr_locale_regional_measurement_us_value)
                    "SI" -> str(R.string.scr_locale_regional_measurement_metric_value)
                    else -> str(R.string.scr_locale_regional_measurement_uk_value)
                }
            }.getOrNull()
            listOf(
                str(R.string.scr_locale_regional_temperature_label) to Fmt.temperatureName(LocalePreferences.getTemperatureUnit()),
                str(R.string.scr_locale_regional_hour_cycle_label) to LocalePreferences.getHourCycle(),
                str(R.string.scr_locale_regional_first_day_label) to LocalePreferences.getFirstDayOfWeek(),
                str(R.string.scr_locale_regional_calendar_label) to Fmt.calendarName(LocalePreferences.getCalendarType()),
                str(R.string.scr_locale_regional_measurement_label) to ms,
            )
        }
        add("currency", str(R.string.scr_locale_currency_name), str(R.string.scr_locale_currency_why)) {
            Currency.getInstance(locale).let { "${it.currencyCode} (${it.symbol})" }
        }
        pairs("formats", str(R.string.scr_locale_formats_name), str(R.string.scr_locale_formats_why)) {
            listOf(
                str(R.string.scr_locale_formats_date_label) to DateFormat.getDateFormat(ctx).format(sample),
                str(R.string.scr_locale_formats_long_date_label) to DateFormat.getLongDateFormat(ctx).format(sample),
                str(R.string.scr_locale_formats_time_label) to DateFormat.getTimeFormat(ctx).format(sample),
                str(R.string.scr_locale_formats_number_label) to NumberFormat.getInstance().format(1234567.89),
            )
        }
        tags("keyboardLanguages", str(R.string.scr_locale_keyboard_languages_name), str(R.string.scr_locale_keyboard_languages_why)) {
            Keyboards.languages(ctx)
        }
        tags("keyboards", str(R.string.scr_locale_keyboards_name), str(R.string.scr_locale_keyboards_why)) { Keyboards.names(ctx) }
    }
}

object Keyboards {
    fun languages(ctx: Context): List<String> {
        val imm = ctx.getSystemService(InputMethodManager::class.java)
        return imm.enabledInputMethodList.flatMap { imi ->
            imm.getEnabledInputMethodSubtypeList(imi, true).mapNotNull { st ->
                val tag = if (Build.VERSION.SDK_INT >= 24) st.languageTag else ""
                @Suppress("DEPRECATION")
                tag.ifEmpty { st.locale }.ifEmpty { null }?.replace('_', '-')
            }
        }.distinct()
    }

    fun names(ctx: Context): List<String> {
        val imm = ctx.getSystemService(InputMethodManager::class.java)
        return imm.enabledInputMethodList.map { it.loadLabel(ctx.packageManager).toString() }.distinct()
    }
}

object ClipboardProvider : SignalProvider {
    override val category = SignalCategory.CLIPBOARD

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        val desc = cm.primaryClipDescription
        add("has", str(R.string.scr_clipboard_has_name), str(R.string.scr_clipboard_has_why)) { cm.hasPrimaryClip() }
        if (desc == null) {
            add("access", str(R.string.scr_clipboard_access_name), str(R.string.scr_clipboard_access_why)) {
                str(R.string.scr_clipboard_access_value)
            }
            return@buildSignals
        }
        add("copiedAt", str(R.string.scr_clipboard_copied_at_name), str(R.string.scr_clipboard_copied_at_why)) {
            "${Fmt.date(desc.timestamp)} (${Fmt.ago(desc.timestamp)})"
        }
        tags("types", str(R.string.scr_clipboard_types_name), str(R.string.scr_clipboard_types_why)) {
            (0 until desc.mimeTypeCount).map { desc.getMimeType(it) }
        }
        add("label", str(R.string.scr_clipboard_label_name), str(R.string.scr_clipboard_label_why)) {
            desc.label?.toString()?.takeIf { it.isNotBlank() } ?: str(R.string.common_none)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            add("sensitive", str(R.string.scr_clipboard_sensitive_name), str(R.string.scr_clipboard_sensitive_why)) {
                desc.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) ?: false
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            add("styled", str(R.string.scr_clipboard_styled_name), str(R.string.scr_clipboard_styled_why)) { desc.isStyledText }
            pairs("classified", str(R.string.scr_clipboard_classified_name), str(R.string.scr_clipboard_classified_why)) {
                if (desc.classificationStatus != ClipDescription.CLASSIFICATION_COMPLETE) {
                    listOf(str(R.string.scr_clipboard_classified_status_label) to str(R.string.scr_clipboard_classified_none_value))
                } else {
                    listOf(
                        TextClassifier.TYPE_URL to R.string.scr_clipboard_classified_link_label,
                        TextClassifier.TYPE_EMAIL to R.string.scr_clipboard_classified_email_label,
                        TextClassifier.TYPE_PHONE to R.string.scr_clipboard_classified_phone_label,
                        TextClassifier.TYPE_ADDRESS to R.string.scr_clipboard_classified_address_label,
                        TextClassifier.TYPE_DATE_TIME to R.string.scr_clipboard_classified_datetime_label,
                        TextClassifier.TYPE_FLIGHT_NUMBER to R.string.scr_clipboard_classified_flight_label,
                    ).mapNotNull { (type, label) ->
                        val score = desc.getConfidenceScore(type)
                        if (score > 0f) str(label) to "${(score * 100).roundToInt()}%" else null
                    }.ifEmpty {
                        listOf(str(R.string.scr_clipboard_classified_result_label) to str(R.string.scr_clipboard_classified_nothing_value))
                    }
                }
            }
        }
    }
}
