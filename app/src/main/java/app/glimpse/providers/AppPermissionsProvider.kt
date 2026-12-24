package app.glimpse.providers

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import androidx.annotation.StringRes
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str

/**
 * Whether Android lets [pkg] do [op]: one of AppOpsManager's MODE_ constants. Works for other apps
 * too, except on old Android versions such as 8, which throw a SecurityException for them.
 */
internal fun AppOpsManager.modeOf(op: String, uid: Int, pkg: String): Int =
    if (Build.VERSION.SDK_INT >= 29) {
        unsafeCheckOpNoThrow(op, uid, pkg)
    } else {
        @Suppress("DEPRECATION")
        checkOpNoThrow(op, uid, pkg)
    }

/**
 * Lists which sensitive permissions the other apps on the device hold. Android returns the
 * grant state of every permission along with an app's package info, so any app that can see
 * another app can read it. The same goes for special app access, the switches in Settings that
 * no prompt asks for. Glimpse needs none of these permissions to do so.
 */
object AppPermissionsProvider : SignalProvider {
    override val category = SignalCategory.APP_PERMISSIONS

    private const val TOP_APPS = 8
    private const val MIN_FOR_TOP = 3

    /**
     * One kind of access. An app has it when any of [permissions] is granted. Special app access
     * is a switch, kept as an app op: with an [op], the permissions only count while the switch
     * is untouched, which is how preinstalled apps get their access.
     */
    private class Access(
        val key: String,
        @StringRes val title: Int,
        @StringRes val why: Int,
        /** Short name for the summary of apps with the most access. Null keeps it out of that summary. */
        @StringRes val label: Int?,
        val permissions: List<String>,
        val op: String? = null,
    )

    private class App(val label: String, val pkg: String, val uid: Int, val granted: Set<String>) {
        fun has(access: Access, ops: AppOpsManager): Boolean {
            val holds = access.permissions.any { it in granted }
            if (access.op == null) return holds
            return when (ops.modeOf(access.op, uid, pkg)) {
                AppOpsManager.MODE_ALLOWED -> true
                AppOpsManager.MODE_DEFAULT -> holds
                else -> false
            }
        }
    }

    private val accesses: List<Access> = buildList {
        add(
            Access(
                "location", R.string.adv_perms_location_name, R.string.adv_perms_location_why, R.string.cat_location_title,
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            ),
        )
        if (Build.VERSION.SDK_INT >= 29) {
            // Always comes on top of the location access above, so the summary doesn't count it twice.
            add(
                Access(
                    "background", R.string.adv_perms_background_name, R.string.adv_perms_background_why, null,
                    listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                ),
            )
        }
        add(
            Access(
                "camera", R.string.adv_perms_camera_name, R.string.adv_perms_camera_why, R.string.adv_perms_camera_label,
                listOf(Manifest.permission.CAMERA),
            ),
        )
        add(
            Access(
                "microphone", R.string.adv_perms_microphone_name, R.string.adv_perms_microphone_why, R.string.adv_perms_microphone_label,
                listOf(Manifest.permission.RECORD_AUDIO),
            ),
        )
        add(
            Access(
                "photos", R.string.adv_perms_photos_name, R.string.adv_perms_photos_why, R.string.cat_photos_title,
                if (Build.VERSION.SDK_INT >= 33) {
                    listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                } else {
                    listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                },
            ),
        )
        add(
            Access(
                "contacts", R.string.adv_perms_contacts_name, R.string.adv_perms_contacts_why, R.string.cat_contacts_title,
                listOf(Manifest.permission.READ_CONTACTS),
            ),
        )
        add(
            Access(
                "calendar", R.string.adv_perms_calendar_name, R.string.adv_perms_calendar_why, R.string.cat_calendar_title,
                listOf(Manifest.permission.READ_CALENDAR),
            ),
        )
        add(
            Access(
                "sms", R.string.adv_perms_sms_name, R.string.adv_perms_sms_why, R.string.adv_perms_sms_label,
                listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS),
            ),
        )
        add(
            Access(
                "calls", R.string.adv_perms_calls_name, R.string.adv_perms_calls_why, R.string.adv_perms_calls_label,
                listOf(Manifest.permission.READ_CALL_LOG),
            ),
        )
        add(
            Access(
                "overlay", R.string.adv_perms_overlay_name, R.string.adv_perms_overlay_why, R.string.adv_perms_overlay_label,
                listOf(Manifest.permission.SYSTEM_ALERT_WINDOW), AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
            ),
        )
        if (Build.VERSION.SDK_INT >= 30) {
            add(
                Access(
                    "files", R.string.adv_perms_files_name, R.string.adv_perms_files_why, R.string.adv_perms_files_label,
                    listOf(Manifest.permission.MANAGE_EXTERNAL_STORAGE), "android:manage_external_storage",
                ),
            )
        }
        add(
            Access(
                "usage", R.string.adv_perms_usage_name, R.string.adv_perms_usage_why, R.string.adv_perms_usage_label,
                listOf(Manifest.permission.PACKAGE_USAGE_STATS), AppOpsManager.OPSTR_GET_USAGE_STATS,
            ),
        )
        add(
            Access(
                "install", R.string.adv_perms_install_name, R.string.adv_perms_install_why, R.string.adv_perms_install_label,
                // The preinstalled app store holds INSTALL_PACKAGES instead of using the switch.
                listOf(Manifest.permission.INSTALL_PACKAGES), "android:request_install_packages",
            ),
        )
        add(
            Access(
                "settings", R.string.adv_perms_settings_name, R.string.adv_perms_settings_why, R.string.adv_perms_settings_label,
                listOf(Manifest.permission.WRITE_SETTINGS), AppOpsManager.OPSTR_WRITE_SETTINGS,
            ),
        )
    }

    override suspend fun collect(ctx: Context): List<Signal> {
        val pm = ctx.packageManager
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        // Older Android versions don't know every op by name and throw. Those rows are left out.
        val known = accesses.filter { access ->
            access.op == null || runCatching { ops.modeOf(access.op, Process.myUid(), ctx.packageName) }.isSuccess
        }
        val apps = InstalledAppsProvider.launchable(ctx)
            .filter { it.packageName != ctx.packageName }
            .map { App(pm.getApplicationLabel(it).toString(), it.packageName, it.uid, granted(pm, it.packageName)) }
            .sortedBy { it.label.lowercase() }
        // Read one by one, so that an access Android won't tell about only blocks its own row.
        val holders = known.associateWith { access -> runCatching { apps.filter { it.has(access, ops) }.toSet() } }
        return buildSignals(category) {
            pairs("most", str(R.string.adv_perms_most_name), str(R.string.adv_perms_most_why, Device.noun)) {
                val summed = known.filter { it.label != null && holders.getValue(it).isSuccess }
                apps.map { app -> app.label to summed.filter { app in holders.getValue(it).getOrThrow() } }
                    .filter { (_, held) -> held.size >= MIN_FOR_TOP }
                    .sortedByDescending { (_, held) -> held.size }
                    .take(TOP_APPS)
                    .map { (label, held) -> label to held.mapNotNull { it.label }.joinToString(", ") { str(it) } }
            }
            known.forEach { access ->
                tags(access.key, str(access.title), str(access.why)) { holders.getValue(access).getOrThrow().map { it.label } }
            }
            tags("battery", str(R.string.adv_perms_battery_name), str(R.string.adv_perms_battery_why, Device.noun)) {
                val power = ctx.getSystemService(PowerManager::class.java)
                apps.filter { power.isIgnoringBatteryOptimizations(it.pkg) }.map { it.label }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun granted(pm: PackageManager, pkg: String): Set<String> {
        val info = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull() ?: return emptySet()
        val names = info.requestedPermissions ?: return emptySet()
        val flags = info.requestedPermissionsFlags ?: return emptySet()
        return names.filterIndexedTo(HashSet()) { i, _ -> (flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0 }
    }
}
