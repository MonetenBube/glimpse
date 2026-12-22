package app.glimpse.model

import android.Manifest
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.HourglassBottom
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Work
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Web
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import app.glimpse.R

// MARK: - Sensitivity tiers

/** How much it costs an app to read a signal. Mirrors Loupe's three tiers. */
enum class Sensitivity(@StringRes val titleRes: Int, val icon: ImageVector, val tint: Color) {
    PASSIVE(R.string.tier_passive_title, Icons.Outlined.Visibility, Color(0xFF2E9E5B)),
    PERMISSIONED(R.string.tier_permissioned_title, Icons.Outlined.Shield, Color(0xFFE5791B)),
    ADVANCED(R.string.tier_advanced_title, Icons.Outlined.Science, Color(0xFFD63F77));

    val title: String get() = str(titleRes)

    val blurb: String
        get() = when (this) {
            PASSIVE -> str(R.string.tier_passive_blurb, Device.noun)
            PERMISSIONED -> str(R.string.tier_permissioned_blurb)
            ADVANCED -> str(R.string.tier_advanced_blurb)
        }
}

// MARK: - Signals

/** How a signal's value is laid out in its card. */
enum class DisplayHint { PLAIN, KEY_VALUE, AXIS, TAGS, COMPOUND }

data class SignalEntry(val label: String, val value: String = "")

/** One reading: a name, its raw value, and why it helps recognize you. */
data class Signal(
    val id: String,
    val name: String,
    val value: String,
    val rationale: String,
    val hint: DisplayHint = DisplayHint.PLAIN,
    val entries: List<SignalEntry>? = null,
)

sealed interface LoadState {
    data object Idle : LoadState
    data object Loading : LoadState
    data object Loaded : LoadState
    data class Denied(val reason: String) : LoadState
}

// MARK: - Categories

/**
 * Every fingerprinting surface the app shows. Order here is display order
 * within each tier on the home screen.
 */
enum class SignalCategory(
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    val icon: ImageVector,
    val sensitivity: Sensitivity,
    /** When set, the detail screen re-reads the category on this interval. */
    val liveIntervalMs: Long? = null,
    /** Re-read every time the detail screen opens (values that change often). */
    val refreshOnOpen: Boolean = false,
) {
    DEVICE_IDENTITY(R.string.cat_device_identity_title, R.string.cat_device_identity_subtitle, Icons.Outlined.PhoneAndroid, Sensitivity.PASSIVE, refreshOnOpen = true),
    ADVERTISING(R.string.cat_advertising_title, R.string.cat_advertising_subtitle, Icons.Outlined.Campaign, Sensitivity.PASSIVE, refreshOnOpen = true),
    RIGHT_NOW(R.string.cat_right_now_title, R.string.cat_right_now_subtitle, Icons.Outlined.Videocam, Sensitivity.PASSIVE, liveIntervalMs = 1000),
    SYSTEM_INFO(R.string.cat_system_info_title, R.string.cat_system_info_subtitle, Icons.Outlined.Memory, Sensitivity.PASSIVE),
    ORIGIN(R.string.cat_origin_title, R.string.cat_origin_subtitle, Icons.Outlined.Public, Sensitivity.PASSIVE),
    SYSTEM_SETTINGS(R.string.cat_system_settings_title, R.string.cat_system_settings_subtitle, Icons.Outlined.Tune, Sensitivity.PASSIVE, refreshOnOpen = true),
    MANAGEMENT(R.string.cat_management_title, R.string.cat_management_subtitle, Icons.Outlined.Work, Sensitivity.PASSIVE, refreshOnOpen = true),
    CERTIFICATES(R.string.cat_certificates_title, R.string.cat_certificates_subtitle, Icons.Outlined.VerifiedUser, Sensitivity.PASSIVE, refreshOnOpen = true),
    BATTERY(R.string.cat_battery_title, R.string.cat_battery_subtitle, Icons.Outlined.BatteryChargingFull, Sensitivity.PASSIVE, liveIntervalMs = 2000),
    STORAGE(R.string.cat_storage_title, R.string.cat_storage_subtitle, Icons.Outlined.Storage, Sensitivity.PASSIVE),
    DISPLAY(R.string.cat_display_title, R.string.cat_display_subtitle, Icons.Outlined.AspectRatio, Sensitivity.PASSIVE),
    AUDIO(R.string.cat_audio_title, R.string.cat_audio_subtitle, Icons.AutoMirrored.Outlined.VolumeUp, Sensitivity.PASSIVE, refreshOnOpen = true),
    LOCALE(R.string.cat_locale_title, R.string.cat_locale_subtitle, Icons.Outlined.Language, Sensitivity.PASSIVE),
    ACCESSIBILITY(R.string.cat_accessibility_title, R.string.cat_accessibility_subtitle, Icons.Outlined.Accessibility, Sensitivity.PASSIVE, refreshOnOpen = true),
    CLIPBOARD(R.string.cat_clipboard_title, R.string.cat_clipboard_subtitle, Icons.Outlined.ContentPaste, Sensitivity.PASSIVE, refreshOnOpen = true),
    SENSORS(R.string.cat_sensors_title, R.string.cat_sensors_subtitle, Icons.Outlined.ScreenRotation, Sensitivity.PASSIVE, liveIntervalMs = 500),
    NETWORK(R.string.cat_network_title, R.string.cat_network_subtitle, Icons.Outlined.NetworkCheck, Sensitivity.PASSIVE, refreshOnOpen = true),
    CARRIER(R.string.cat_carrier_title, R.string.cat_carrier_subtitle, Icons.Outlined.SignalCellularAlt, Sensitivity.PASSIVE),
    CAMERAS(R.string.cat_cameras_title, R.string.cat_cameras_subtitle, Icons.Outlined.CameraAlt, Sensitivity.PASSIVE),
    GRAPHICS(R.string.cat_graphics_title, R.string.cat_graphics_subtitle, Icons.Outlined.DeveloperBoard, Sensitivity.PASSIVE),
    FONTS(R.string.cat_fonts_title, R.string.cat_fonts_subtitle, Icons.Outlined.TextFields, Sensitivity.PASSIVE),
    VOICES(R.string.cat_voices_title, R.string.cat_voices_subtitle, Icons.Outlined.RecordVoiceOver, Sensitivity.PASSIVE),
    DEFAULT_APPS(R.string.cat_default_apps_title, R.string.cat_default_apps_subtitle, Icons.Outlined.Widgets, Sensitivity.PASSIVE),
    APP_INFO(R.string.cat_app_info_title, R.string.cat_app_info_subtitle, Icons.Outlined.Info, Sensitivity.PASSIVE),

    ACTIVITY(R.string.cat_activity_title, R.string.cat_activity_subtitle, Icons.AutoMirrored.Outlined.DirectionsWalk, Sensitivity.PERMISSIONED, liveIntervalMs = 1000),
    SCREEN_TIME(R.string.cat_screen_time_title, R.string.cat_screen_time_subtitle, Icons.Outlined.HourglassBottom, Sensitivity.PERMISSIONED, refreshOnOpen = true),
    LOCATION(R.string.cat_location_title, R.string.cat_location_subtitle, Icons.Outlined.LocationOn, Sensitivity.PERMISSIONED),
    BLUETOOTH(R.string.cat_bluetooth_title, R.string.cat_bluetooth_subtitle, Icons.Outlined.Bluetooth, Sensitivity.PERMISSIONED),
    GOOGLE_ACCOUNT(R.string.cat_google_account_title, R.string.cat_google_account_subtitle, Icons.Outlined.AccountCircle, Sensitivity.PERMISSIONED),
    CONTACTS(R.string.cat_contacts_title, R.string.cat_contacts_subtitle, Icons.Outlined.Contacts, Sensitivity.PERMISSIONED),
    PHOTOS(R.string.cat_photos_title, R.string.cat_photos_subtitle, Icons.Outlined.PhotoLibrary, Sensitivity.PERMISSIONED),
    CALENDAR(R.string.cat_calendar_title, R.string.cat_calendar_subtitle, Icons.Outlined.Event, Sensitivity.PERMISSIONED),
    PHONE(R.string.cat_phone_title, R.string.cat_phone_subtitle, Icons.Outlined.SimCard, Sensitivity.PERMISSIONED),
    MUSIC(R.string.cat_music_title, R.string.cat_music_subtitle, Icons.Outlined.LibraryMusic, Sensitivity.PERMISSIONED),

    INSTALLED_APPS(R.string.cat_installed_apps_title, R.string.cat_installed_apps_subtitle, Icons.Outlined.Apps, Sensitivity.ADVANCED),
    APP_PERMISSIONS(R.string.cat_app_permissions_title, R.string.cat_app_permissions_subtitle, Icons.Outlined.Key, Sensitivity.ADVANCED, refreshOnOpen = true),
    WEBVIEW(R.string.cat_webview_title, R.string.cat_webview_subtitle, Icons.Outlined.Web, Sensitivity.ADVANCED),
    REINSTALL(R.string.cat_reinstall_title, R.string.cat_reinstall_subtitle, Icons.Outlined.History, Sensitivity.ADVANCED),
    LOCAL_NETWORK(R.string.cat_local_network_title, R.string.cat_local_network_subtitle, Icons.Outlined.Router, Sensitivity.ADVANCED);

    val title: String get() = str(titleRes)
    val subtitle: String get() = str(subtitleRes)

    val key: String get() = name.lowercase()

    /**
     * Screen time needs Usage access, a special permission the user switches on in Settings
     * rather than through a prompt. See [app.glimpse.providers.UsageAccess].
     */
    val usesUsageAccess: Boolean get() = this == SCREEN_TIME

    /** Runtime permissions this category asks for on this Android version. Empty means none. */
    val permissions: List<String>
        get() {
            val sdk = Build.VERSION.SDK_INT
            return when (this) {
                ACTIVITY -> if (sdk >= 29) listOf(Manifest.permission.ACTIVITY_RECOGNITION) else emptyList()
                LOCATION -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                BLUETOOTH -> if (sdk >= 31) {
                    listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
                } else {
                    listOf(Manifest.permission.ACCESS_FINE_LOCATION)
                }
                GOOGLE_ACCOUNT, CONTACTS -> listOf(Manifest.permission.READ_CONTACTS)
                PHOTOS -> when {
                    sdk >= 34 -> listOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                    )
                    sdk >= 33 -> listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                    else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                CALENDAR -> listOf(Manifest.permission.READ_CALENDAR)
                PHONE -> listOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS)
                MUSIC -> if (sdk >= 33) {
                    listOf(Manifest.permission.READ_MEDIA_AUDIO)
                } else {
                    listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                else -> emptyList()
            }
        }

    /**
     * Asked for together with [permissions]; the category works without them, with less to show.
     * Android strips the GPS position from photos unless the app also holds ACCESS_MEDIA_LOCATION.
     */
    val extraPermissions: List<String>
        get() = if (this == PHOTOS && Build.VERSION.SDK_INT >= 29) listOf(Manifest.permission.ACCESS_MEDIA_LOCATION) else emptyList()

    val permissionTitle: String
        get() = when (this) {
            ACTIVITY -> str(R.string.cat_activity_perm_title)
            LOCATION -> str(R.string.cat_location_perm_title)
            BLUETOOTH -> if (Build.VERSION.SDK_INT >= 31) {
                str(R.string.cat_bluetooth_perm_title)
            } else {
                str(R.string.cat_bluetooth_perm_title_legacy)
            }
            GOOGLE_ACCOUNT, CONTACTS -> str(R.string.cat_contacts_perm_title)
            PHOTOS -> str(R.string.cat_photos_perm_title)
            CALENDAR -> str(R.string.cat_calendar_perm_title)
            PHONE -> str(R.string.cat_phone_perm_title)
            MUSIC -> str(R.string.cat_music_perm_title)
            SCREEN_TIME -> str(R.string.cat_screen_time_perm_title)
            else -> title
        }

    val permissionRationale: String
        get() = when (this) {
            ACTIVITY -> str(R.string.cat_activity_perm_why, Device.noun)
            LOCATION -> str(R.string.cat_location_perm_why)
            BLUETOOTH -> str(R.string.cat_bluetooth_perm_why)
            GOOGLE_ACCOUNT -> str(R.string.cat_google_account_perm_why)
            CONTACTS -> str(R.string.cat_contacts_perm_why)
            PHOTOS -> str(R.string.cat_photos_perm_why)
            CALENDAR -> str(R.string.cat_calendar_perm_why)
            PHONE -> str(R.string.cat_phone_perm_why, Device.noun)
            MUSIC -> str(R.string.cat_music_perm_why)
            SCREEN_TIME -> str(R.string.cat_screen_time_perm_why, Device.noun)
            else -> ""
        }

    companion object {
        private val byTier by lazy { entries.groupBy { it.sensitivity } }

        fun forTier(tier: Sensitivity): List<SignalCategory> = byTier[tier].orEmpty()
        fun fromKey(key: String): SignalCategory? = entries.firstOrNull { it.key == key }
    }
}
