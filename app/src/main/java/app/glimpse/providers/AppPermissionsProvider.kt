package app.glimpse.providers

import android.Manifest
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str

/**
 * Lists which sensitive permissions the other apps on the device hold. Android returns the
 * grant state of every permission along with an app's package info, so any app that can see
 * another app can read it. Glimpse needs none of these permissions to do so.
 */
object AppPermissionsProvider : SignalProvider {
    override val category = SignalCategory.APP_PERMISSIONS

    private const val TOP_APPS = 8
    private const val MIN_FOR_TOP = 3

    /** One kind of access. An app has it when any of [permissions] is granted. */
    private class Access(
        val key: String,
        @StringRes val title: Int,
        @StringRes val why: Int,
        /** Short name for the summary of apps with the most access. Null keeps it out of that summary. */
        @StringRes val label: Int?,
        val permissions: List<String>,
    )

    private class App(val label: String, val granted: Set<String>) {
        fun has(access: Access) = access.permissions.any { it in granted }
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
    }

    override suspend fun collect(ctx: Context): List<Signal> {
        val pm = ctx.packageManager
        val apps = InstalledAppsProvider.launchable(ctx)
            .filter { it.packageName != ctx.packageName }
            .map { App(pm.getApplicationLabel(it).toString(), granted(pm, it.packageName)) }
            .sortedBy { it.label.lowercase() }
        return buildSignals(category) {
            pairs("most", str(R.string.adv_perms_most_name), str(R.string.adv_perms_most_why, Device.noun)) {
                apps.map { app -> app.label to accesses.filter { it.label != null && app.has(it) } }
                    .filter { (_, held) -> held.size >= MIN_FOR_TOP }
                    .sortedByDescending { (_, held) -> held.size }
                    .take(TOP_APPS)
                    .map { (label, held) -> label to held.mapNotNull { it.label }.joinToString(", ") { str(it) } }
            }
            accesses.forEach { access ->
                tags(access.key, str(access.title), str(access.why)) { apps.filter { it.has(access) }.map { it.label } }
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
