package app.glimpse.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.glimpse.R
import app.glimpse.model.SignalCategory

/**
 * What the user can do about a category. [pages] are settings screens to try in order: some
 * are missing on some phones. Empty when Android has no page that helps. [note] is a second paragraph.
 */
private class Tip(@StringRes val text: Int, vararg val pages: String, @StringRes val note: Int? = null)

/** Google Play services' page for resetting or deleting the advertising ID. */
private const val GOOGLE_ADS_SETTINGS = "com.google.android.gms.settings.ADS_PRIVACY"

/** Android's list of certificates the user added. */
private const val USER_CERTIFICATES = "com.android.settings.TRUSTED_CREDENTIALS_USER"

/** Android's "Privacy controls" page. Several system screens answer to it, see [CONTROLS_WITH_MANAGER]. */
private const val PRIVACY_CONTROLS = "android.settings.PRIVACY_CONTROLS"

/** The one version of that page that starts with the permission manager (Android 17). The others only hold switches. */
private const val CONTROLS_WITH_MANAGER = "com.android.settings.Settings\$SafetyCenterActivity"

/**
 * The closest ways to the permission manager, which only system apps can open directly. The privacy
 * settings lead there since Android 10, and the app list before that.
 */
private val PERMISSION_PAGES =
    arrayOf(PRIVACY_CONTROLS, Settings.ACTION_PRIVACY_SETTINGS, Settings.ACTION_APPLICATION_SETTINGS)

private fun tipFor(category: SignalCategory, context: Context): Tip = when (category) {
    SignalCategory.DEVICE_IDENTITY -> Tip(R.string.ui_tip_device_identity, Settings.ACTION_DEVICE_INFO_SETTINGS)
    SignalCategory.ADVERTISING -> Tip(R.string.ui_tip_advertising, GOOGLE_ADS_SETTINGS, Settings.ACTION_PRIVACY_SETTINGS)
    SignalCategory.RIGHT_NOW -> Tip(R.string.ui_tip_right_now, Settings.ACTION_APPLICATION_SETTINGS)
    SignalCategory.SYSTEM_INFO -> Tip(R.string.ui_tip_system_info, Settings.ACTION_DEVICE_INFO_SETTINGS)
    // The developer options page refuses to open while those options are off.
    SignalCategory.SYSTEM_SETTINGS -> if (developerOptionsOn(context)) {
        Tip(R.string.ui_tip_system_settings, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    } else {
        Tip(R.string.ui_tip_system_settings, Settings.ACTION_SECURITY_SETTINGS)
    }
    SignalCategory.MANAGEMENT -> Tip(R.string.ui_tip_management, Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    SignalCategory.CERTIFICATES -> Tip(R.string.ui_tip_certificates, USER_CERTIFICATES, Settings.ACTION_SECURITY_SETTINGS)
    SignalCategory.ACCESSIBILITY -> Tip(R.string.ui_tip_accessibility, Settings.ACTION_ACCESSIBILITY_SETTINGS)
    SignalCategory.CLIPBOARD -> Tip(R.string.ui_tip_clipboard)
    SignalCategory.SENSORS -> Tip(R.string.ui_tip_sensors)
    SignalCategory.NETWORK -> Tip(R.string.ui_tip_network, Settings.ACTION_VPN_SETTINGS)

    SignalCategory.ACTIVITY -> Tip(R.string.ui_tip_activity, *PERMISSION_PAGES)
    SignalCategory.SCREEN_TIME -> Tip(R.string.ui_tip_screen_time, Settings.ACTION_USAGE_ACCESS_SETTINGS)
    SignalCategory.LOCATION -> Tip(R.string.ui_tip_location, Settings.ACTION_LOCATION_SOURCE_SETTINGS)
    SignalCategory.BLUETOOTH -> Tip(R.string.ui_tip_bluetooth, Settings.ACTION_BLUETOOTH_SETTINGS)
    SignalCategory.GOOGLE_ACCOUNT -> Tip(R.string.ui_tip_google_account, *PERMISSION_PAGES)
    SignalCategory.CONTACTS -> Tip(R.string.ui_tip_contacts, *PERMISSION_PAGES)
    SignalCategory.PHOTOS -> Tip(R.string.ui_tip_photos, *PERMISSION_PAGES)
    SignalCategory.CALENDAR -> Tip(R.string.ui_tip_calendar, *PERMISSION_PAGES)
    SignalCategory.PHONE -> Tip(R.string.ui_tip_phone, *PERMISSION_PAGES)
    SignalCategory.MUSIC -> Tip(R.string.ui_tip_music, *PERMISSION_PAGES)

    SignalCategory.INSTALLED_APPS -> Tip(R.string.ui_tip_installed_apps, Settings.ACTION_SECURITY_SETTINGS)
    SignalCategory.APP_PERMISSIONS -> Tip(R.string.ui_tip_app_permissions, *PERMISSION_PAGES, note = R.string.ui_tip_app_permissions_special)
    SignalCategory.WEBVIEW -> Tip(R.string.ui_tip_webview)
    SignalCategory.REINSTALL -> Tip(R.string.ui_tip_reinstall)
    // Android 17 asks first, but only for apps that target it. Once Glimpse does, the text for 17 is wrong.
    SignalCategory.LOCAL_NETWORK -> if (Build.VERSION.SDK_INT >= 37) {
        Tip(R.string.ui_tip_local_network, *PERMISSION_PAGES, note = R.string.ui_tip_local_network_since_17)
    } else {
        Tip(R.string.ui_tip_local_network, note = R.string.ui_tip_local_network_before_17)
    }

    SignalCategory.ORIGIN, SignalCategory.BATTERY, SignalCategory.STORAGE, SignalCategory.DISPLAY,
    SignalCategory.AUDIO, SignalCategory.LOCALE, SignalCategory.CARRIER, SignalCategory.CAMERAS,
    SignalCategory.GRAPHICS, SignalCategory.FONTS, SignalCategory.VOICES, SignalCategory.DEFAULT_APPS,
    SignalCategory.APP_INFO,
    -> Tip(R.string.ui_tip_none)
}

private fun developerOptionsOn(context: Context) =
    Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

private fun controlsHavePermissionManager(context: Context) =
    context.packageManager.resolveActivity(Intent(PRIVACY_CONTROLS), 0)?.activityInfo?.name == CONTROLS_WITH_MANAGER

/** Opens the first page this phone has, or the main Settings screen when it has none of them. */
private fun openFirst(context: Context, pages: Array<out String>) {
    for (page in listOf(*pages, Settings.ACTION_SETTINGS)) {
        if (page == PRIVACY_CONTROLS && !controlsHavePermissionManager(context)) continue
        try {
            context.startActivity(Intent(page))
            return
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
}

@Composable
fun TipCard(category: SignalCategory) {
    val context = LocalContext.current
    val tip = tipFor(category, context)
    SectionCard {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ui_tip_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(tip.text), style = MaterialTheme.typography.bodyMedium)
            tip.note?.let {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium)
            }
            if (tip.pages.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { openFirst(context, tip.pages) }) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ui_gate_open_settings))
                }
            }
        }
    }
}
