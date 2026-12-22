package app.glimpse.providers

import android.Manifest
import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.ExifInterface
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoTdscdma
import android.telephony.CellInfoWcdma
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.DisplayHint
import app.glimpse.model.Fmt
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.plural
import app.glimpse.model.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private fun Context.granted(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private inline fun <T> Cursor?.collectRows(block: (Cursor) -> T): List<T> {
    if (this == null) return emptyList()
    return use { c ->
        val out = ArrayList<T>(c.count)
        while (c.moveToNext()) out += block(c)
        out
    }
}

private fun Cursor.str(column: String): String? = getColumnIndex(column).takeIf { it >= 0 }?.let { getString(it) }
private fun Cursor.long(column: String): Long? =
    getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let { getLong(it) }

private fun <K> Map<K, Int>.topEntries(n: Int): List<Pair<K, Int>> =
    entries.sortedByDescending { it.value }.take(n).map { it.key to it.value }

// MARK: - Location

object LocationProvider : SignalProvider {
    override val category = SignalCategory.LOCATION

    /** One fresh fix from [provider], or null after a timeout. */
    @SuppressLint("MissingPermission")
    private suspend fun currentLocation(lm: LocationManager, provider: String, ctx: Context): Location? {
        if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) return null
        return withTimeoutOrNull(12_000) {
            suspendCancellableCoroutine { cont ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val signal = CancellationSignal()
                    lm.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(ctx)) {
                        if (cont.isActive) cont.resume(it)
                    }
                    cont.invokeOnCancellation { signal.cancel() }
                } else {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (cont.isActive) cont.resume(location)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
                        override fun onProviderEnabled(provider: String) = Unit
                        override fun onProviderDisabled(provider: String) = Unit
                    }
                    @Suppress("DEPRECATION")
                    lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                    cont.invokeOnCancellation { lm.removeUpdates(listener) }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun satellites(lm: LocationManager): Map<String, Pair<Int, Int>> {
        val latest = ConcurrentHashMap<String, Pair<Int, Int>>()
        val callback = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                val seen = mutableMapOf<String, Int>()
                val used = mutableMapOf<String, Int>()
                for (i in 0 until status.satelliteCount) {
                    val name = when (status.getConstellationType(i)) {
                        GnssStatus.CONSTELLATION_GPS -> "GPS"
                        GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
                        GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
                        GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
                        GnssStatus.CONSTELLATION_QZSS -> "QZSS"
                        GnssStatus.CONSTELLATION_SBAS -> "SBAS"
                        7 -> "NavIC"
                        else -> str(R.string.perm_location_constellation_other_label)
                    }
                    seen[name] = (seen[name] ?: 0) + 1
                    if (status.usedInFix(i)) used[name] = (used[name] ?: 0) + 1
                }
                latest.clear()
                seen.forEach { (k, v) -> latest[k] = v to (used[k] ?: 0) }
            }
        }
        withContext(Dispatchers.Main) {
            @Suppress("DEPRECATION")
            lm.registerGnssStatusCallback(callback, Handler(Looper.getMainLooper()))
        }
        try {
            delay(4_000)
        } finally {
            lm.unregisterGnssStatusCallback(callback)
        }
        return latest
    }

    private const val MAX_NETWORKS = 15
    private const val MAX_CELLS = 12

    /**
     * The networks Android heard in its last scan, strongest first. Getting a location makes
     * Android scan anyway, so this reads the results without starting a scan of its own.
     */
    @SuppressLint("MissingPermission")
    private fun wifiNetworks(ctx: Context): List<Pair<String, Any?>> {
        val found = ctx.applicationContext.getSystemService(WifiManager::class.java).scanResults.sortedByDescending { it.level }
        if (found.isEmpty()) return emptyList()
        val hidden = str(R.string.perm_location_wifi_hidden_label)
        return listOf(str(R.string.perm_location_wifi_count_label) to found.size) + found.take(MAX_NETWORKS).map {
            @Suppress("DEPRECATION")
            (it.SSID.orEmpty().ifBlank { hidden } to it.BSSID)
        }
    }

    /** Cells the modem hears. Neighbors often come without their full number, so those only count. */
    @SuppressLint("MissingPermission")
    private fun cells(ctx: Context): List<Pair<String, Any?>>? {
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return null
        val found = ctx.getSystemService(TelephonyManager::class.java).allCellInfo.orEmpty()
        if (found.isEmpty()) return emptyList()
        val numbered = found.sortedByDescending { it.isRegistered }.mapNotNull { info ->
            val (generation, number) = cellNumber(info) ?: return@mapNotNull null
            (if (info.isRegistered) str(R.string.perm_location_cells_connected_label, generation) else generation) to number
        }.distinct()
        return listOf(str(R.string.perm_location_cells_count_label) to found.size) + numbered.take(MAX_CELLS)
    }

    /** Network generation and "country-network / area / cell", or null when the modem doesn't know the number. */
    private fun cellNumber(info: CellInfo): Pair<String, String>? {
        val named = Build.VERSION.SDK_INT >= 28
        fun number(mcc: String?, mnc: String?, area: Int, cell: Long): String? {
            if (area == Int.MAX_VALUE || cell <= 0 || cell == Int.MAX_VALUE.toLong() || cell == Long.MAX_VALUE) return null
            return listOfNotNull(if (mcc != null && mnc != null) "$mcc-$mnc" else null, "$area", "$cell").joinToString(" / ")
        }
        return when {
            info is CellInfoLte -> with(info.cellIdentity) { "4G" to number(if (named) mccString else null, if (named) mncString else null, tac, ci.toLong()) }
            info is CellInfoWcdma -> with(info.cellIdentity) { "3G" to number(if (named) mccString else null, if (named) mncString else null, lac, cid.toLong()) }
            info is CellInfoGsm -> with(info.cellIdentity) { "2G" to number(if (named) mccString else null, if (named) mncString else null, lac, cid.toLong()) }
            Build.VERSION.SDK_INT >= 29 && info is CellInfoNr -> with(info.cellIdentity as CellIdentityNr) { "5G" to number(mccString, mncString, tac, nci) }
            Build.VERSION.SDK_INT >= 29 && info is CellInfoTdscdma -> with(info.cellIdentity) { "3G" to number(mccString, mncString, lac, cid.toLong()) }
            else -> null
        }?.let { (generation, number) -> number?.let { generation to it } }
    }

    @SuppressLint("MissingPermission")
    override suspend fun collect(ctx: Context): List<Signal> {
        val lm = ctx.getSystemService(LocationManager::class.java)
        val fine = ctx.granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            fine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> LocationManager.NETWORK_PROVIDER
        }
        val fresh = runCatching { currentLocation(lm, provider, ctx) }.getOrNull()
        val location = fresh ?: lm.getProviders(true).mapNotNull {
            runCatching { lm.getLastKnownLocation(it) }.getOrNull()
        }.maxByOrNull { it.time }
        val sats = if (fine) runCatching { satellites(lm) }.getOrDefault(emptyMap()) else emptyMap()
        val noun = Device.noun

        return buildSignals(category) {
            add("access", str(R.string.perm_location_access_name), str(R.string.perm_location_access_why)) {
                str(if (fine) R.string.perm_location_access_precise_value else R.string.perm_location_access_approximate_value)
            }
            if (location == null) {
                add("none", str(R.string.perm_location_none_name), str(R.string.perm_location_none_why)) { str(R.string.perm_location_none_value) }
            } else {
                pairs("coordinates", str(R.string.perm_location_coordinates_name), str(R.string.perm_location_coordinates_why), DisplayHint.COMPOUND) {
                    listOf(
                        str(R.string.perm_location_coordinates_latitude_label) to Fmt.num("%.6f", location.latitude),
                        str(R.string.perm_location_coordinates_longitude_label) to Fmt.num("%.6f", location.longitude),
                    )
                }
                add("accuracy", str(R.string.perm_location_accuracy_name), str(R.string.perm_location_accuracy_why)) { "± ${location.accuracy.roundToInt()} m" }
                if (location.hasAltitude()) {
                    add("altitude", str(R.string.perm_location_altitude_name), str(R.string.perm_location_altitude_why)) {
                        Fmt.num("%.1f m", location.altitude)
                    }
                }
                if (location.hasSpeed()) add("speed", str(R.string.perm_location_speed_name), str(R.string.perm_location_speed_why)) { Fmt.num("%.1f km/h", location.speed * 3.6) }
                add("source", str(R.string.perm_location_source_name), str(R.string.perm_location_source_why)) { location.provider }
                add("age", str(R.string.perm_location_age_name), str(R.string.perm_location_age_why)) { Fmt.ago(location.time) }
                add("mock", str(R.string.perm_location_mock_name), str(R.string.perm_location_mock_why)) {
                    if (Build.VERSION.SDK_INT >= 31) location.isMock else @Suppress("DEPRECATION") location.isFromMockProvider
                }
            }
            if (fine) {
                // Android shares both lists only with apps that hold precise location.
                pairs("wifi", str(R.string.perm_location_wifi_name), str(R.string.perm_location_wifi_why)) { wifiNetworks(ctx) }
                pairs("cells", str(R.string.perm_location_cells_name), str(R.string.perm_location_cells_why)) { cells(ctx) }
            }
            if (sats.isNotEmpty()) {
                pairs("satellites", str(R.string.perm_location_satellites_name), str(R.string.perm_location_satellites_why)) {
                    sats.entries.sortedByDescending { it.value.first }.map { (k, v) -> k to str(R.string.perm_location_satellites_value, v.first, v.second) }
                }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                pairs("gnss", str(R.string.perm_location_gnss_name), str(R.string.perm_location_gnss_why, noun), DisplayHint.COMPOUND) {
                    listOf(
                        str(R.string.perm_location_gnss_model_label) to lm.gnssHardwareModelName,
                        str(R.string.perm_location_gnss_year_label) to lm.gnssYearOfHardware.takeIf { it > 0 },
                    )
                }
            }
            tags("providers", str(R.string.perm_location_providers_name), str(R.string.perm_location_providers_why, noun)) { lm.allProviders }
        }
    }
}

// MARK: - Bluetooth

object BluetoothProvider : SignalProvider {
    override val category = SignalCategory.BLUETOOTH

    private val companies = mapOf(
        0x004C to "Apple", 0x0006 to "Microsoft", 0x0075 to "Samsung", 0x00E0 to "Google",
        0x0087 to "Garmin", 0x0157 to "Zepp (Amazfit)", 0x038F to "Xiaomi", 0x027D to "Huawei",
        0x0171 to "Amazon", 0x0059 to "Nordic Semiconductor", 0x02E5 to "Espressif", 0x0499 to "Ruuvi",
        0x012D to "Sony", 0x00D2 to "Bose", 0x0310 to "Sonos", 0x0131 to "Cypress", 0x000F to "Broadcom",
        0x001D to "Qualcomm", 0x0002 to "Intel", 0x0822 to "Oura", 0x01DA to "Logitech", 0x0BDA to "Tile",
    )

    private fun majorClass(cls: BluetoothClass?): String = when (cls?.majorDeviceClass) {
        BluetoothClass.Device.Major.AUDIO_VIDEO -> str(R.string.perm_bluetooth_class_audio_value)
        BluetoothClass.Device.Major.COMPUTER -> str(R.string.perm_bluetooth_class_computer_value)
        BluetoothClass.Device.Major.PHONE -> str(R.string.perm_bluetooth_class_phone_value)
        BluetoothClass.Device.Major.WEARABLE -> str(R.string.perm_bluetooth_class_wearable_value)
        BluetoothClass.Device.Major.PERIPHERAL -> str(R.string.perm_bluetooth_class_peripheral_value)
        BluetoothClass.Device.Major.HEALTH -> str(R.string.perm_bluetooth_class_health_value)
        BluetoothClass.Device.Major.TOY -> str(R.string.perm_bluetooth_class_toy_value)
        BluetoothClass.Device.Major.IMAGING -> str(R.string.perm_bluetooth_class_imaging_value)
        BluetoothClass.Device.Major.NETWORKING -> str(R.string.perm_bluetooth_class_networking_value)
        else -> str(R.string.perm_bluetooth_class_other_value)
    }

    private data class Seen(val name: String?, val rssi: Int, val makers: Set<Int>)

    @SuppressLint("MissingPermission")
    private suspend fun scan(manager: BluetoothManager): Map<String, Seen> {
        val scanner = manager.adapter?.bluetoothLeScanner ?: return emptyMap()
        val seen = ConcurrentHashMap<String, Seen>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord
                val makers = mutableSetOf<Int>()
                record?.manufacturerSpecificData?.let { data -> for (i in 0 until data.size()) makers += data.keyAt(i) }
                val previous = seen[result.device.address]
                seen[result.device.address] = Seen(
                    name = record?.deviceName ?: previous?.name,
                    rssi = result.rssi,
                    makers = makers + (previous?.makers ?: emptySet()),
                )
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(0, it) }
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        withContext(Dispatchers.Main) { scanner.startScan(null, settings, callback) }
        try {
            delay(6_000)
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
        return seen
    }

    @SuppressLint("MissingPermission")
    override suspend fun collect(ctx: Context): List<Signal> {
        val noun = Device.noun
        val manager = ctx.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter ?: return buildSignals(category) {
            add("none", "Bluetooth", str(R.string.perm_bluetooth_none_why, noun)) { str(R.string.common_not_present) }
        }
        val nearby = if (adapter.isEnabled) runCatching { scan(manager) }.getOrDefault(emptyMap()) else emptyMap()
        return buildSignals(category) {
            add("on", str(R.string.perm_bluetooth_on_name), str(R.string.perm_bluetooth_on_why)) { adapter.isEnabled }
            add("name", str(R.string.perm_bluetooth_name_name), str(R.string.perm_bluetooth_name_why)) { adapter.name }
            pairs("paired", str(R.string.perm_bluetooth_paired_name), str(R.string.perm_bluetooth_paired_why)) {
                adapter.bondedDevices.map { (it.name ?: it.address) to majorClass(it.bluetoothClass) }.sortedBy { it.first.lowercase() }
            }
            if (adapter.isEnabled) {
                add("nearbyCount", str(R.string.perm_bluetooth_nearby_name), str(R.string.perm_bluetooth_nearby_count_why)) {
                    nearby.size
                }
                tags("nearbyNames", str(R.string.perm_bluetooth_nearby_names_name), str(R.string.perm_bluetooth_nearby_names_why)) {
                    nearby.values.mapNotNull { it.name?.trim()?.takeIf { n -> n.isNotEmpty() } }.distinct().sorted()
                }
                pairs("makers", str(R.string.perm_bluetooth_makers_name), str(R.string.perm_bluetooth_makers_why)) {
                    val counts = mutableMapOf<String, Int>()
                    nearby.values.flatMap { it.makers }.forEach { id ->
                        val name = companies[id] ?: str(R.string.perm_bluetooth_makers_company_label, Fmt.num("%04X", id))
                        counts[name] = (counts[name] ?: 0) + 1
                    }
                    counts.topEntries(12).map { (k, v) -> k to plural(R.plurals.perm_bluetooth_makers_devices_value, v, v) }
                }
            } else {
                add("off", str(R.string.perm_bluetooth_nearby_name), str(R.string.perm_bluetooth_off_why)) { str(R.string.perm_bluetooth_off_value) }
            }
            pairs("features", str(R.string.perm_bluetooth_features_name), str(R.string.perm_bluetooth_features_why)) {
                listOf(
                    "LE Audio" to if (Build.VERSION.SDK_INT >= 33) adapter.isLeAudioSupported == android.bluetooth.BluetoothStatusCodes.FEATURE_SUPPORTED else null,
                    str(R.string.perm_bluetooth_features_long_range_label) to adapter.isLeCodedPhySupported,
                    "2M PHY" to adapter.isLe2MPhySupported,
                    str(R.string.perm_bluetooth_features_extended_adv_label) to adapter.isLeExtendedAdvertisingSupported,
                )
            }
        }
    }
}

// MARK: - Contacts

object ContactsProvider : SignalProvider {
    override val category = SignalCategory.CONTACTS

    // Built on each call, so the translated labels follow the current language.
    private fun accountNames(): Map<String, String> = mapOf(
        "com.google" to "Google",
        "com.whatsapp" to "WhatsApp",
        "org.telegram.messenger" to "Telegram",
        "org.thoughtcrime.securesms" to "Signal",
        "com.viber.voip" to "Viber",
        "vnd.sec.contact.phone" to str(R.string.perm_account_samsung_device_label),
        "com.osp.app.signin" to str(R.string.perm_account_samsung_label),
        "com.android.exchange" to "Exchange",
        "com.google.android.gm.exchange" to "Exchange",
        "com.microsoft.office.outlook.USER_ACCOUNT" to "Outlook",
        "com.skype.contacts.sync" to "Skype",
        "com.linkedin.android" to "LinkedIn",
    )

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val cr = ctx.contentResolver
        fun count(uri: Uri, selection: String? = null): Int =
            cr.query(uri, arrayOf(android.provider.BaseColumns._ID), selection, null, null)?.use { it.count } ?: 0

        add("total", str(R.string.perm_contacts_total_name), str(R.string.perm_contacts_total_why)) { count(ContactsContract.Contacts.CONTENT_URI) }
        pairs("breakdown", str(R.string.perm_contacts_breakdown_name), str(R.string.perm_contacts_breakdown_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.perm_contacts_breakdown_favorites_label) to count(ContactsContract.Contacts.CONTENT_URI, "${ContactsContract.Contacts.STARRED}=1"),
                str(R.string.perm_contacts_breakdown_number_label) to count(ContactsContract.Contacts.CONTENT_URI, "${ContactsContract.Contacts.HAS_PHONE_NUMBER}=1"),
                str(R.string.perm_contacts_breakdown_photo_label) to count(ContactsContract.Contacts.CONTENT_URI, "${ContactsContract.Contacts.PHOTO_ID} IS NOT NULL"),
            )
        }
        pairs("accounts", str(R.string.perm_contacts_accounts_name), str(R.string.perm_contacts_accounts_why)) {
            val names = accountNames()
            val local = str(R.string.perm_contacts_accounts_local_label)
            val counts = mutableMapOf<String, Int>()
            cr.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts.ACCOUNT_TYPE),
                "${ContactsContract.RawContacts.DELETED}=0", null, null,
            ).collectRows { it.str(ContactsContract.RawContacts.ACCOUNT_TYPE) }.forEach { type ->
                val label = type?.let { names[it] ?: it } ?: local
                counts[label] = (counts[label] ?: 0) + 1
            }
            counts.topEntries(20).map { (k, v) -> k to plural(R.plurals.perm_contacts_accounts_entries_value, v, v) }
        }
        tags("labels", str(R.string.perm_contacts_labels_name), str(R.string.perm_contacts_labels_why)) {
            val custom = cr.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.LABEL),
                "${ContactsContract.Data.MIMETYPE}=? AND ${ContactsContract.CommonDataKinds.Phone.TYPE}=?",
                arrayOf(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM.toString()),
                null,
            ).collectRows { it.str(ContactsContract.CommonDataKinds.Phone.LABEL) }
            val relations = cr.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Relation.TYPE, ContactsContract.CommonDataKinds.Relation.LABEL),
                "${ContactsContract.Data.MIMETYPE}=?",
                arrayOf(ContactsContract.CommonDataKinds.Relation.CONTENT_ITEM_TYPE),
                null,
            ).collectRows { c ->
                val type = c.long(ContactsContract.CommonDataKinds.Relation.TYPE)?.toInt() ?: 0
                ContactsContract.CommonDataKinds.Relation.getTypeLabel(
                    ctx.resources, type, c.str(ContactsContract.CommonDataKinds.Relation.LABEL),
                ).toString()
            }
            (custom + relations).filterNotNull().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }
        tags("groups", str(R.string.perm_contacts_groups_name), str(R.string.perm_contacts_groups_why)) {
            cr.query(
                ContactsContract.Groups.CONTENT_URI,
                arrayOf(ContactsContract.Groups.TITLE),
                "${ContactsContract.Groups.DELETED}=0", null, null,
            ).collectRows { it.str(ContactsContract.Groups.TITLE) }.filterNotNull().distinct()
        }
        add("lastEdit", str(R.string.perm_contacts_last_edit_name), str(R.string.perm_contacts_last_edit_why)) {
            cr.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP),
                null, null, "${ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP} DESC",
            )?.use { c -> if (c.moveToFirst()) c.long(ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP) else null }
                ?.let { "${Fmt.date(it)} (${Fmt.ago(it)})" }
        }
    }
}

// MARK: - Google Account

object GoogleAccountProvider : SignalProvider {
    override val category = SignalCategory.GOOGLE_ACCOUNT

    private const val GOOGLE = "com.google"

    /** Account types that only mark contacts stored on the phone or SIM, not a real sign-in. */
    private val localTypes = setOf(
        "LOCAL", "vnd.sec.contact.phone", "vnd.sec.contact.sim", "vnd.sec.contact.sim2",
        "com.android.localphone", "com.android.sim", "com.android.contacts.sim", "com.android.huawei.phone",
        "com.xiaomi", "com.oppo.contacts.device", "com.oneplus.contacts.device",
    )

    // Built on each call, so the translated labels follow the current language.
    private fun knownTypes(): Map<String, String> = mapOf(
        GOOGLE to "Google",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "org.thoughtcrime.securesms" to "Signal",
        "com.viber.voip" to "Viber",
        "com.osp.app.signin" to str(R.string.perm_account_samsung_label),
        "com.android.exchange" to "Exchange",
        "com.google.android.gm.exchange" to "Exchange",
        "com.microsoft.office.outlook.USER_ACCOUNT" to "Outlook",
        "com.microsoft.workaccount" to str(R.string.perm_account_microsoft_work_label),
        "com.facebook.auth.login" to "Facebook",
        "com.facebook.messenger" to "Messenger",
        "com.skype.contacts.sync" to "Skype",
        "com.linkedin.android" to "LinkedIn",
    )

    private data class Account(val name: String, val type: String)

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val cr = ctx.contentResolver
        val am = AccountManager.get(ctx)
        val pm = ctx.packageManager
        val known = knownTypes()

        // Which app registered each account type, so unknown types still get a readable name.
        val authenticators = runCatching { am.authenticatorTypes.toList() }.getOrDefault(emptyList())
        fun appLabel(pkg: String): String? = runCatching {
            @Suppress("DEPRECATION")
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()
        fun label(type: String): String = known[type]
            ?: authenticators.firstOrNull { it.type == type }?.let { appLabel(it.packageName) }
            ?: type

        // Since Android 8, the account list only shows accounts an app has been allowed to see.
        // An app that can read contacts also sees the accounts that sync contacts, Google included.
        val listed = runCatching { am.accounts.map { Account(it.name, it.type) } }.getOrDefault(emptyList())
        // Every contact is stored under the account it syncs with, and the account's name comes along.
        val fromContacts = cr.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts.ACCOUNT_NAME, ContactsContract.RawContacts.ACCOUNT_TYPE),
            "${ContactsContract.RawContacts.DELETED}=0", null, null,
        ).collectRows { c ->
            val name = c.str(ContactsContract.RawContacts.ACCOUNT_NAME)
            val type = c.str(ContactsContract.RawContacts.ACCOUNT_TYPE)
            if (name != null && type != null) Account(name, type) else null
        }.filterNotNull().distinct()
        // Calendars carry the same account names. Read them only if Calendar access was already given.
        val fromCalendar = if (ctx.granted(Manifest.permission.READ_CALENDAR)) {
            cr.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.ACCOUNT_TYPE),
                null, null, null,
            ).collectRows { c ->
                val name = c.str(CalendarContract.Calendars.ACCOUNT_NAME)
                val type = c.str(CalendarContract.Calendars.ACCOUNT_TYPE)
                if (name != null && type != null) Account(name, type) else null
            }.filterNotNull().distinct()
        } else {
            emptyList()
        }

        val accounts = (listed + fromContacts + fromCalendar)
            .filter { it.name.isNotBlank() && it.type !in localTypes && it.name != it.type }
            .distinct()
        val google = accounts.filter { it.type == GOOGLE }.map { it.name }
        val others = accounts.filter { it.type != GOOGLE }

        tags("google", str(R.string.perm_google_account_google_name), str(R.string.perm_google_account_google_why, noun)) {
            google
        }
        pairs("others", str(R.string.perm_google_account_others_name), str(R.string.perm_google_account_others_why, noun)) {
            others.map { label(it.type) to it.name }
        }
        add("name", str(R.string.perm_google_account_name_name), str(R.string.perm_google_account_name_why)) {
            cr.query(
                ContactsContract.Profile.CONTENT_URI,
                arrayOf(ContactsContract.Profile.DISPLAY_NAME),
                null, null, null,
            ).collectRows { it.str(ContactsContract.Profile.DISPLAY_NAME) }.firstOrNull { !it.isNullOrBlank() }
        }
        pairs("sources", str(R.string.perm_google_account_sources_name, str(R.string.app_name)), str(R.string.perm_google_account_sources_why), DisplayHint.COMPOUND) {
            listOfNotNull(
                str(R.string.perm_google_account_sources_list_label) to listed.size,
                str(R.string.perm_google_account_sources_contacts_label) to fromContacts.count { it.type !in localTypes },
                if (ctx.granted(Manifest.permission.READ_CALENDAR)) str(R.string.perm_google_account_sources_calendars_label) to fromCalendar.count { it.type !in localTypes } else null,
            )
        }
        tags("services", str(R.string.perm_google_account_services_name), str(R.string.perm_google_account_services_why, noun)) {
            authenticators.mapNotNull { appLabel(it.packageName) ?: known[it.type] }.distinct().sorted()
        }
    }
}

// MARK: - Photos

object PhotosProvider : SignalProvider {
    override val category = SignalCategory.PHOTOS

    /** Opening a photo takes a few milliseconds, so large libraries are only partly checked. */
    private const val MAX_OPENED = 500
    private const val OPEN_BUDGET_MS = 8_000L
    private const val WORKERS = 4
    private const val TOP_PLACES = 12

    private class Photo(val id: Long, val bucket: String?, val taken: Long?)

    /** What the camera wrote into one photo file. */
    private class Details(val camera: String? = null, val latitude: Double? = null, val longitude: Double? = null)

    private fun details(cr: ContentResolver, photo: Photo, unredacted: Boolean): Details {
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photo.id)
        val source = if (unredacted && Build.VERSION.SDK_INT >= 29) MediaStore.setRequireOriginal(uri) else uri
        return cr.openInputStream(source)?.use { stream ->
            val exif = ExifInterface(stream)
            val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
            val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
            val camera = when {
                model.isNullOrEmpty() -> null
                make.isNullOrEmpty() || model.startsWith(make, ignoreCase = true) -> model
                else -> "$make $model"
            }
            val position = FloatArray(2)
            // Some cameras write 0, 0 when they have no fix.
            if (exif.getLatLong(position) && position.any { it != 0f }) {
                Details(camera, position[0].toDouble(), position[1].toDouble())
            } else {
                Details(camera)
            }
        } ?: Details()
    }

    /** Reads the newest photos first and stops at the limit or when time is up. */
    private suspend fun openNewest(cr: ContentResolver, photos: List<Photo>, unredacted: Boolean): List<Pair<Photo, Details>> = coroutineScope {
        val out = arrayOfNulls<Details>(minOf(photos.size, MAX_OPENED))
        val next = AtomicInteger()
        val deadline = SystemClock.elapsedRealtime() + OPEN_BUDGET_MS
        List(WORKERS) {
            async(Dispatchers.IO) {
                while (isActive && SystemClock.elapsedRealtime() < deadline) {
                    val i = next.getAndIncrement()
                    if (i >= out.size) break
                    // If Android refuses the original, the copy without a position still names the camera.
                    out[i] = runCatching { details(cr, photos[i], unredacted) }
                        .recoverCatching { details(cr, photos[i], unredacted = false) }
                        .getOrDefault(Details())
                }
            }
        }.awaitAll()
        out.mapIndexedNotNull { i, d -> d?.let { photos[i] to it } }
    }

    override suspend fun collect(ctx: Context): List<Signal> {
        val cr = ctx.contentResolver
        val partial = Build.VERSION.SDK_INT >= 34 &&
            !ctx.granted(Manifest.permission.READ_MEDIA_IMAGES) &&
            ctx.granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        // Before Android 10, photos came with their GPS position and no extra permission.
        val locations = Build.VERSION.SDK_INT < 29 || ctx.granted(Manifest.permission.ACCESS_MEDIA_LOCATION)

        val photos = cr.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED,
            ),
            null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC",
        ).collectRows { c ->
            val taken = c.long(MediaStore.Images.Media.DATE_TAKEN)?.takeIf { it > 0 }
                ?: c.long(MediaStore.Images.Media.DATE_ADDED)?.times(1000)
            Photo(c.long(MediaStore.Images.Media._ID) ?: 0, c.str(MediaStore.Images.Media.BUCKET_DISPLAY_NAME), taken)
        }
        val opened = openNewest(cr, photos, unredacted = locations)
        val located = opened.filter { (_, d) -> d.latitude != null && d.longitude != null }

        return buildSignals(category) {
            add("access", str(R.string.perm_photos_access_name), str(R.string.perm_photos_access_why)) {
                str(if (partial) R.string.perm_photos_access_partial_value else R.string.perm_photos_access_full_value)
            }
            add("photos", str(R.string.perm_photos_photos_name), str(R.string.perm_photos_photos_why)) { photos.size }
            pairs("videos", str(R.string.perm_photos_videos_name), str(R.string.perm_photos_videos_why), DisplayHint.COMPOUND) {
                var total = 0L
                val n = cr.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Video.Media.DURATION), null, null, null,
                ).collectRows { it.long(MediaStore.Video.Media.DURATION) ?: 0 }.onEach { total += it }.size
                listOf(str(R.string.perm_photos_videos_count_label) to n, str(R.string.perm_photos_videos_length_label) to Fmt.duration(total, 2))
            }
            val dates = photos.mapNotNull { it.taken }
            if (dates.isNotEmpty()) {
                pairs("range", str(R.string.perm_photos_range_name), str(R.string.perm_photos_range_why), DisplayHint.COMPOUND) {
                    listOf(str(R.string.perm_photos_range_oldest_label) to Fmt.day(dates.min()), str(R.string.perm_photos_range_newest_label) to Fmt.day(dates.max()))
                }
            }
            val locatedName = str(R.string.perm_photos_located_name)
            val locatedWhy = str(R.string.perm_photos_located_why, str(R.string.app_name), MAX_OPENED)
            if (locations) {
                pairs("located", locatedName, locatedWhy, DisplayHint.COMPOUND) {
                    listOf(
                        str(R.string.perm_photos_located_checked_label) to opened.size,
                        str(R.string.perm_photos_located_found_label) to located.size,
                    )
                }
            } else {
                add("located", locatedName, locatedWhy) { str(R.string.perm_photos_located_blocked_value, str(R.string.app_name)) }
            }
            if (located.isNotEmpty()) {
                pairs("places", str(R.string.perm_photos_places_name), str(R.string.perm_photos_places_why)) {
                    located.groupBy { (_, d) -> "${rounded(d.latitude!!)}, ${rounded(d.longitude!!)}" }
                        .entries.sortedByDescending { it.value.size }.take(TOP_PLACES)
                        .map { (place, found) ->
                            val last = found.mapNotNull { (photo, _) -> photo.taken }.maxOrNull()?.let(Fmt::day) ?: str(R.string.common_unknown)
                            place to plural(R.plurals.perm_photos_places_count_value, found.size, found.size, last)
                        }
                }
            }
            pairs("albums", str(R.string.perm_photos_albums_name), str(R.string.perm_photos_albums_why)) {
                val counts = mutableMapOf<String, Int>()
                val noAlbum = str(R.string.perm_photos_albums_none_label)
                photos.forEach { p -> val b = p.bucket ?: noAlbum; counts[b] = (counts[b] ?: 0) + 1 }
                counts.topEntries(25).map { (k, v) -> k to "$v" }
            }
            tags("cameras", str(R.string.perm_photos_cameras_name), str(R.string.perm_photos_cameras_why)) {
                opened.take(30).mapNotNull { (_, d) -> d.camera }.distinct()
            }
        }
    }

    /** Two decimals, about a kilometer: enough to show the point without printing a home address. */
    private fun rounded(degrees: Double): String = Fmt.num("%.2f", (degrees * 100).roundToInt() / 100.0)
}

// MARK: - Calendar

object CalendarProvider : SignalProvider {
    override val category = SignalCategory.CALENDAR

    private fun accountLabel(type: String?): String = when (type) {
        "com.google" -> "Google"
        "com.android.exchange", "com.google.android.gm.exchange", "com.microsoft.exchange" -> "Exchange"
        "com.osp.app.signin" -> "Samsung"
        "LOCAL" -> str(R.string.perm_calendar_account_local_value)
        null -> str(R.string.common_unknown)
        else -> type
    }

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val cr = ctx.contentResolver
        data class Cal(val name: String?, val account: String?, val type: String?)

        val calendars = cr.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
            ),
            null, null, null,
        ).collectRows { c ->
            Cal(
                c.str(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME),
                c.str(CalendarContract.Calendars.ACCOUNT_NAME),
                c.str(CalendarContract.Calendars.ACCOUNT_TYPE),
            )
        }
        pairs("calendars", str(R.string.perm_calendar_calendars_name), str(R.string.perm_calendar_calendars_why, noun)) {
            calendars.map { (it.name ?: str(R.string.perm_calendar_calendars_unnamed_label)) to accountLabel(it.type) }
        }
        tags("accounts", str(R.string.perm_calendar_accounts_name), str(R.string.perm_calendar_accounts_why)) {
            calendars.mapNotNull { it.account }.distinct()
        }
        add("events", str(R.string.perm_calendar_events_name), str(R.string.perm_calendar_events_why)) {
            cr.query(
                CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID),
                "${CalendarContract.Events.DELETED}=0", null, null,
            )?.use { it.count }
        }
        pairs("busy", str(R.string.perm_calendar_busy_name), str(R.string.perm_calendar_busy_why), DisplayHint.COMPOUND) {
            val now = System.currentTimeMillis()
            val month = 30L * 86_400_000
            fun instances(from: Long, to: Long) = CalendarContract.Instances.query(
                cr, arrayOf(CalendarContract.Instances.EVENT_ID), from, to,
            )?.use { it.count } ?: 0
            listOf(
                str(R.string.perm_calendar_busy_past_label) to instances(now - month, now),
                str(R.string.perm_calendar_busy_next_label) to instances(now, now + month),
            )
        }
        add("oldest", str(R.string.perm_calendar_oldest_name), str(R.string.perm_calendar_oldest_why)) {
            cr.query(
                CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events.DTSTART),
                "${CalendarContract.Events.DELETED}=0 AND ${CalendarContract.Events.DTSTART}>0", null,
                "${CalendarContract.Events.DTSTART} ASC",
            )?.use { c -> if (c.moveToFirst()) c.long(CalendarContract.Events.DTSTART) else null }?.let(Fmt::day)
        }
    }
}

// MARK: - Phone & SIM

object PhoneProvider : SignalProvider {
    override val category = SignalCategory.PHONE

    private fun networkType(type: Int): String = when (type) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
        TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
        TelephonyManager.NETWORK_TYPE_IWLAN -> str(R.string.perm_phone_network_wifi_calling_value)
        TelephonyManager.NETWORK_TYPE_UNKNOWN -> str(R.string.common_unknown)
        else -> str(R.string.perm_phone_network_type_code_value, type)
    }

    @SuppressLint("MissingPermission", "HardwareIds")
    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        val sm = ctx.getSystemService(SubscriptionManager::class.java)
        if (tm == null || !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            add("none", str(R.string.perm_phone_none_name), str(R.string.perm_phone_none_why, noun)) { str(R.string.common_not_present) }
            return@buildSignals
        }
        val subs = runCatching { sm?.activeSubscriptionInfoList }.getOrNull().orEmpty()
        add("number", str(R.string.perm_phone_number_name), str(R.string.perm_phone_number_why, noun)) {
            @Suppress("DEPRECATION")
            tm.line1Number?.takeIf { it.isNotBlank() } ?: str(R.string.perm_phone_number_not_stored_value)
        }
        add("sims", str(R.string.perm_phone_sims_name), str(R.string.perm_phone_sims_why)) { subs.size }
        subs.forEach { s ->
            pairs("sim.${s.subscriptionId}", str(R.string.perm_phone_sim_name, s.simSlotIndex + 1), str(R.string.perm_phone_sim_why)) {
                val number = if (Build.VERSION.SDK_INT >= 33) {
                    runCatching { sm?.getPhoneNumber(s.subscriptionId) }.getOrNull()
                } else {
                    @Suppress("DEPRECATION")
                    s.number
                }
                listOf(
                    str(R.string.perm_phone_sim_display_name_label) to s.displayName,
                    str(R.string.perm_phone_sim_carrier_label) to s.carrierName,
                    str(R.string.perm_phone_sim_country_label) to s.countryIso?.uppercase(),
                    str(R.string.perm_phone_sim_network_code_label) to if (Build.VERSION.SDK_INT >= 29) "${s.mccString}-${s.mncString}" else {
                        @Suppress("DEPRECATION")
                        "${s.mcc}-${s.mnc}"
                    },
                    "eSIM" to if (Build.VERSION.SDK_INT >= 28) s.isEmbedded else null,
                    str(R.string.perm_phone_sim_number_label) to number?.takeIf { it.isNotBlank() },
                )
            }
        }
        add("networkType", str(R.string.perm_phone_network_type_name), str(R.string.perm_phone_network_type_why)) { networkType(tm.dataNetworkType) }
        if (Build.VERSION.SDK_INT >= 28) {
            add("signal", str(R.string.perm_phone_signal_name), str(R.string.perm_phone_signal_why)) {
                tm.signalStrength?.let { s ->
                    val dbm = if (Build.VERSION.SDK_INT >= 29) s.cellSignalStrengths.firstOrNull()?.dbm else null
                    if (dbm != null) {
                        str(R.string.perm_phone_signal_level_dbm_value, s.level, dbm)
                    } else {
                        str(R.string.perm_phone_signal_level_value, s.level)
                    }
                }
            }
        }
        pairs("data", str(R.string.perm_phone_data_name), str(R.string.perm_phone_data_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.common_on) to tm.isDataEnabled,
                str(R.string.perm_phone_data_roaming_label) to if (Build.VERSION.SDK_INT >= 29) tm.isDataRoamingEnabled else null,
            )
        }
        add("voicemail", str(R.string.perm_phone_voicemail_name), str(R.string.perm_phone_voicemail_why)) { tm.voiceMailNumber?.takeIf { it.isNotBlank() } }
        add("imei", "IMEI", str(R.string.perm_phone_imei_why)) {
            @Suppress("DEPRECATION")
            tm.imei
        }
    }
}

// MARK: - Music

object MusicProvider : SignalProvider {
    override val category = SignalCategory.MUSIC

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val cr = ctx.contentResolver
        data class Track(val artist: String?, val album: String?, val duration: Long, val year: Int?, val genre: String?)

        val projection = buildList {
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.YEAR)
            if (Build.VERSION.SDK_INT >= 30) add(MediaStore.Audio.Media.GENRE)
        }.toTypedArray()
        val tracks = cr.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection,
            "${MediaStore.Audio.Media.IS_MUSIC}!=0", null, null,
        ).collectRows { c ->
            Track(
                c.str(MediaStore.Audio.Media.ARTIST)?.takeIf { it != MediaStore.UNKNOWN_STRING },
                c.str(MediaStore.Audio.Media.ALBUM),
                c.long(MediaStore.Audio.Media.DURATION) ?: 0,
                c.long(MediaStore.Audio.Media.YEAR)?.toInt()?.takeIf { it > 1900 },
                if (Build.VERSION.SDK_INT >= 30) c.str(MediaStore.Audio.Media.GENRE) else null,
            )
        }
        add("tracks", str(R.string.perm_music_tracks_name), str(R.string.perm_music_tracks_why, noun)) { tracks.size }
        if (tracks.isEmpty()) return@buildSignals
        pairs("library", str(R.string.perm_music_library_name), str(R.string.perm_music_library_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.perm_music_library_length_label) to Fmt.duration(tracks.sumOf { it.duration }, 2),
                str(R.string.perm_music_library_albums_label) to tracks.mapNotNull { it.album }.distinct().size,
                str(R.string.perm_music_library_artists_label) to tracks.mapNotNull { it.artist }.distinct().size,
            )
        }
        pairs("artists", str(R.string.perm_music_artists_name), str(R.string.perm_music_artists_why)) {
            val counts = mutableMapOf<String, Int>()
            tracks.mapNotNull { it.artist }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
            counts.topEntries(10).map { (k, v) -> k to plural(R.plurals.perm_music_songs_value, v, v) }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            pairs("genres", str(R.string.perm_music_genres_name), str(R.string.perm_music_genres_why)) {
                val counts = mutableMapOf<String, Int>()
                tracks.mapNotNull { it.genre?.takeIf { g -> g.isNotBlank() } }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
                counts.topEntries(8).map { (k, v) -> k to plural(R.plurals.perm_music_songs_value, v, v) }
            }
        }
        val years = tracks.mapNotNull { it.year }
        if (years.isNotEmpty()) {
            pairs("years", str(R.string.perm_music_years_name), str(R.string.perm_music_years_why), DisplayHint.COMPOUND) {
                val counts = mutableMapOf<Int, Int>()
                years.forEach { y -> val decade = y / 10 * 10; counts[decade] = (counts[decade] ?: 0) + 1 }
                listOf(
                    str(R.string.perm_music_years_oldest_label) to years.min(),
                    str(R.string.perm_music_years_newest_label) to years.max(),
                    str(R.string.perm_music_years_top_decade_label) to counts.maxByOrNull { it.value }?.key?.let { str(R.string.perm_music_years_decade_value, it) },
                )
            }
        }
    }
}
