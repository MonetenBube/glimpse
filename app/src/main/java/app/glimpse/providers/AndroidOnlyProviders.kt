package app.glimpse.providers

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.Fmt
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.plural
import app.glimpse.model.str
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread

// MARK: - Advertising ID

/**
 * Reads Google's advertising ID by talking to Google Play services directly, the
 * same way ad SDKs do. The only requirement is the AD_ID permission in the
 * manifest, which Android grants at install without asking.
 */
object AdvertisingId {
    data class Result(val id: String?, val limited: Boolean?, val problem: String?) {
        val deleted: Boolean get() = problem == null && (id == null || id == ZEROS)
    }

    const val ZEROS = "00000000-0000-0000-0000-000000000000"
    private const val ACTION = "com.google.android.gms.ads.identifier.service.START"
    private const val GMS = "com.google.android.gms"
    private const val DESCRIPTOR = "com.google.android.gms.ads.identifier.internal.IAdvertisingIdService"

    suspend fun read(ctx: Context): Result {
        val app = ctx.applicationContext
        val connected = CompletableDeferred<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) {
                connected.complete(service)
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val bound = try {
            app.bindService(Intent(ACTION).setPackage(GMS), connection, Context.BIND_AUTO_CREATE)
        } catch (e: SecurityException) {
            false
        }
        try {
            if (!bound) return Result(null, null, str(R.string.ao_adid_problem_no_gms, Device.noun))
            val binder = withTimeoutOrNull(5_000) { connected.await() }
                ?: return Result(null, null, str(R.string.ao_adid_problem_no_answer))
            return withContext(Dispatchers.IO) {
                val id = call(binder, 1) { it.readString() }
                val limited = runCatching { call(binder, 2, { it.writeInt(1) }) { it.readInt() != 0 } }.getOrNull()
                Result(id, limited, null)
            }
        } finally {
            runCatching { app.unbindService(connection) }
        }
    }

    private fun <T> call(binder: IBinder, code: Int, write: (Parcel) -> Unit = {}, read: (Parcel) -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            write(data)
            binder.transact(code, data, reply, 0)
            reply.readException()
            return read(reply)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

object AdvertisingProvider : SignalProvider {
    override val category = SignalCategory.ADVERTISING

    override suspend fun collect(ctx: Context): List<Signal> {
        val result = AdvertisingId.read(ctx)
        val noun = Device.noun
        return buildSignals(category) {
            add(
                "id", str(R.string.ao_adid_id_name),
                str(R.string.ao_adid_id_why),
            ) {
                when {
                    result.problem != null -> result.problem
                    result.deleted -> str(R.string.ao_adid_id_deleted_value)
                    else -> result.id
                }
            }
            add(
                "limited", str(R.string.ao_adid_limited_name),
                str(R.string.ao_adid_limited_why, noun),
            ) { result.limited?.let { str(if (it) R.string.ao_adid_limited_opted_out_value else R.string.ao_adid_limited_allowed_value) } }
            if (Build.MANUFACTURER.equals("Amazon", ignoreCase = true)) {
                add("fire", str(R.string.ao_adid_fire_name), str(R.string.ao_adid_fire_why)) {
                    runCatching { Settings.Secure.getString(ctx.contentResolver, "advertising_id") }.getOrNull()
                }
            }
        }
    }
}

// MARK: - Right now

/**
 * Listens for camera, microphone, call, audio, flashlight, screen, unlock, charger, and
 * headphone changes for as long as Glimpse's process is alive. Android sends these to any
 * app that asks. Events stay in memory only and disappear when Android closes the app.
 *
 * Since Android 14, the system freezes apps that sit in the background and holds their
 * callbacks and broadcasts until they come back. A held event arrives late, so its real
 * time is only known to fall somewhere in the window while Glimpse was frozen. A heartbeat
 * thread detects those windows, and such events carry [Event.heldFromMs].
 */
object ActivityMonitor {
    /** [heldFromMs] is set when Android held the event back; it happened between then and [atMs]. */
    data class Event(val atMs: Long, val text: String, val heldFromMs: Long? = null)

    data class Snapshot(
        val startedAtMs: Long,
        val events: List<Event>,
        val camerasInUse: List<String>,
        val torchOn: Boolean,
    )

    private const val MAX_EVENTS = 40
    private val lock = Any()
    private val events = ArrayDeque<Event>()
    private val cameraInUse = HashMap<String, Boolean>()
    private val torchOn = HashMap<String, Boolean>()
    private var cameraNames: Map<String, String> = emptyMap()
    private var recording: Set<String> = emptySet()
    private var playback: Set<String> = emptySet()
    private var mode = AudioManager.MODE_NORMAL
    private var startedAtMs = 0L
    private val audioDevices = HashMap<Int, String>()

    // Heartbeat on uptime, which pauses in deep sleep but keeps running while Glimpse alone is frozen.
    // It beats every five seconds, which is enough to notice a freeze and easy on the battery.
    private const val BEAT_MS = 5_000L
    private const val HELD_GAP_MS = 8_000L
    private const val CATCH_UP_MS = 2_000L
    @Volatile private var beatUptime = 0L
    @Volatile private var beatWall = 0L
    @Volatile private var resumedUptime = 0L
    @Volatile private var frozenFromWall = 0L

    /** Accessory types worth logging when they come and go: headphones, headsets, hearing aids. */
    private val accessoryTypes = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_USB_HEADSET, 23, 26, 27,
    )

    fun start(ctx: Context) {
        synchronized(lock) {
            if (startedAtMs != 0L) return
            startedAtMs = System.currentTimeMillis()
        }
        val app = ctx.applicationContext
        startHeartbeat()
        val handler = Handler(HandlerThread("glimpse-monitor").apply { start() }.looper)
        handler.post {
            val cm = app.getSystemService(CameraManager::class.java)
            val am = app.getSystemService(AudioManager::class.java)
            synchronized(lock) {
                cameraNames = runCatching { cm.cameraIdList.associateWith { cameraName(cm, it) } }.getOrDefault(emptyMap())
                mode = am.mode
                recording = runCatching { sources(am.activeRecordingConfigurations) }.getOrDefault(emptySet())
                playback = runCatching { usages(am.activePlaybackConfigurations) }.getOrDefault(emptySet())
            }
            runCatching {
                cm.registerAvailabilityCallback(object : CameraManager.AvailabilityCallback() {
                    override fun onCameraAvailable(cameraId: String) = onCamera(cameraId, false)
                    override fun onCameraUnavailable(cameraId: String) = onCamera(cameraId, true)
                }, handler)
            }
            runCatching {
                cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) = onTorch(cameraId, enabled)
                }, handler)
            }
            runCatching {
                am.registerAudioRecordingCallback(object : AudioManager.AudioRecordingCallback() {
                    override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) =
                        onRecording(sources(configs.orEmpty()))
                }, handler)
            }
            runCatching {
                am.registerAudioPlaybackCallback(object : AudioManager.AudioPlaybackCallback() {
                    override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                        onPlayback(usages(configs.orEmpty()))
                        onMode(am.mode)
                    }
                }, handler)
            }
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching { am.addOnModeChangedListener(Executor { handler.post(it) }) { onMode(it) } }
            }
            runCatching {
                synchronized(lock) {
                    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter(::isAccessory).forEach { audioDevices[it.id] = accessoryName(it) }
                }
                // The first callback lists what is already connected; those are known above and not logged.
                am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = onAccessories(added, true)
                    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = onAccessories(removed, false)
                }, handler)
            }
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                }
                // System broadcasts still reach a receiver that other apps can't send to.
                ContextCompat.registerReceiver(app, SystemEvents, filter, null, handler, ContextCompat.RECEIVER_NOT_EXPORTED)
            }
        }
    }

    private object SystemEvents : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val text = when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> R.string.ao_now_event_screen_off
                Intent.ACTION_SCREEN_ON -> R.string.ao_now_event_screen_on
                Intent.ACTION_USER_PRESENT -> R.string.ao_now_event_unlocked
                Intent.ACTION_POWER_CONNECTED -> R.string.ao_now_event_power_connected
                Intent.ACTION_POWER_DISCONNECTED -> R.string.ao_now_event_power_disconnected
                else -> return
            }
            synchronized(lock) { log(str(text)) }
        }
    }

    private fun startHeartbeat() {
        beatUptime = SystemClock.uptimeMillis()
        beatWall = System.currentTimeMillis()
        thread(isDaemon = true, name = "glimpse-heartbeat") {
            while (true) {
                Thread.sleep(BEAT_MS)
                val now = SystemClock.uptimeMillis()
                if (now - beatUptime > HELD_GAP_MS) {
                    frozenFromWall = beatWall
                    resumedUptime = now
                }
                beatUptime = now
                beatWall = System.currentTimeMillis()
            }
        }
    }

    /** When Glimpse was frozen until a moment ago, the time the freeze began. Null for events that arrived live. */
    private fun heldSince(): Long? {
        val now = SystemClock.uptimeMillis()
        return when {
            now - beatUptime > HELD_GAP_MS -> beatWall
            resumedUptime != 0L && now - resumedUptime < CATCH_UP_MS -> frozenFromWall
            else -> null
        }
    }

    private fun isAccessory(d: AudioDeviceInfo) = d.isSink && d.type in accessoryTypes

    private fun accessoryName(d: AudioDeviceInfo): String =
        d.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() && !it.equals(Build.MODEL, ignoreCase = true) }
            ?: AudioProvider.typeName(d.type)

    private fun onAccessories(devices: Array<out AudioDeviceInfo>, added: Boolean) = synchronized(lock) {
        devices.filter(::isAccessory).mapNotNull { d ->
            if (added) accessoryName(d).takeIf { audioDevices.put(d.id, it) == null } else audioDevices.remove(d.id)
        }.distinct().forEach { name ->
            log(str(if (added) R.string.ao_now_event_accessory_connected else R.string.ao_now_event_accessory_disconnected, name))
        }
    }

    /** Android 14 and later tell an app when its own screen is captured. Called by [app.glimpse.MainActivity]. */
    fun onScreenshot() = synchronized(lock) { log(str(R.string.ao_now_event_screenshot)) }

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            startedAtMs,
            events.toList(),
            cameraInUse.filterValues { it }.keys.map { cameraNames[it] ?: str(R.string.ao_now_camera_fallback_label, it) }.sorted(),
            torchOn.values.any { it },
        )
    }

    private fun onCamera(id: String, inUse: Boolean) = synchronized(lock) {
        // The first callback for each camera reports its state when listening began; only changes after that are events.
        val before = cameraInUse.put(id, inUse)
        if (before != null && before != inUse) {
            val name = cameraNames[id] ?: str(R.string.ao_now_camera_fallback_label, id)
            log(str(if (inUse) R.string.ao_now_event_camera_opened else R.string.ao_now_event_camera_closed, name))
        }
    }

    private fun onTorch(id: String, on: Boolean) = synchronized(lock) {
        val before = torchOn.put(id, on)
        if (before != null && before != on) log(str(if (on) R.string.ao_now_event_torch_on else R.string.ao_now_event_torch_off))
    }

    private fun onRecording(now: Set<String>) = synchronized(lock) {
        if (now == recording) return@synchronized
        (now - recording).forEach { log(str(R.string.ao_now_event_mic_in_use, it)) }
        if (now.isEmpty()) log(str(R.string.ao_now_event_mic_stopped))
        recording = now
    }

    private fun onPlayback(now: Set<String>) = synchronized(lock) {
        if (now == playback) return@synchronized
        (now - playback).forEach { log(str(R.string.ao_now_event_audio_opened, it)) }
        (playback - now).forEach { log(str(R.string.ao_now_event_audio_closed, it)) }
        playback = now
    }

    private fun onMode(now: Int) = synchronized(lock) {
        if (now == mode) return@synchronized
        val wasCall = mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_RINGTONE
        log(
            when {
                now == AudioManager.MODE_NORMAL && wasCall -> str(R.string.ao_now_event_call_ended)
                now == AudioManager.MODE_NORMAL -> str(R.string.ao_now_event_ringing_stopped)
                else -> describeMode(now)
            },
        )
        mode = now
    }

    private fun log(text: String) {
        events.addFirst(Event(System.currentTimeMillis(), text, heldSince()))
        while (events.size > MAX_EVENTS) events.removeLast()
    }

    private fun cameraName(cm: CameraManager, id: String): String {
        val facing = runCatching { cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) }.getOrNull()
        val label = when (facing) {
            CameraCharacteristics.LENS_FACING_BACK -> R.string.ao_now_camera_back_label
            CameraCharacteristics.LENS_FACING_FRONT -> R.string.ao_now_camera_front_label
            CameraCharacteristics.LENS_FACING_EXTERNAL -> R.string.ao_now_camera_external_label
            else -> R.string.ao_now_camera_other_label
        }
        return str(label, id)
    }

    private fun sources(configs: List<AudioRecordingConfiguration>) = configs.map { sourceName(it.clientAudioSource) }.toSet()
    private fun usages(configs: List<AudioPlaybackConfiguration>) = configs.map { usageName(it.audioAttributes.usage) }.toSet()

    fun describeMode(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> str(R.string.ao_now_mode_normal_value)
        AudioManager.MODE_RINGTONE -> str(R.string.ao_now_mode_ringtone_value)
        AudioManager.MODE_IN_CALL -> str(R.string.ao_now_mode_in_call_value)
        AudioManager.MODE_IN_COMMUNICATION -> str(R.string.ao_now_mode_in_communication_value)
        4 -> str(R.string.ao_now_mode_screening_value)
        5, 6 -> str(R.string.ao_now_mode_handed_over_value)
        else -> str(R.string.ao_now_mode_other_value, mode)
    }

    fun sourceName(source: Int): String = when (source) {
        0, 1 -> str(R.string.ao_now_source_mic_value)
        2, 3, 4 -> str(R.string.ao_now_source_call_value)
        5 -> str(R.string.ao_now_source_video_value)
        6 -> str(R.string.ao_now_source_assistant_value)
        7 -> str(R.string.ao_now_source_voip_value)
        9 -> str(R.string.ao_now_source_raw_value)
        10 -> str(R.string.ao_now_source_performance_value)
        1999 -> str(R.string.ao_now_source_hotword_value)
        else -> str(R.string.ao_now_source_other_value, source)
    }

    fun usageName(usage: Int): String = when (usage) {
        1 -> str(R.string.ao_now_usage_media_value)
        2 -> str(R.string.ao_now_usage_call_value)
        3 -> str(R.string.ao_now_usage_call_tones_value)
        4 -> str(R.string.ao_now_usage_alarm_value)
        5, 7, 8, 9, 10 -> str(R.string.ao_now_usage_notification_value)
        6 -> str(R.string.ao_now_usage_ringtone_value)
        11 -> str(R.string.ao_now_usage_accessibility_value)
        12 -> str(R.string.ao_now_usage_navigation_value)
        13 -> str(R.string.ao_now_usage_system_value)
        14 -> str(R.string.ao_now_usage_game_value)
        16 -> str(R.string.ao_now_usage_assistant_value)
        else -> str(R.string.ao_now_usage_other_value)
    }
}

object RightNowProvider : SignalProvider {
    override val category = SignalCategory.RIGHT_NOW

    private val clock get() = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val minutes get() = SimpleDateFormat("HH:mm", Locale.US)

    /** An exact time, or a range for events Android held back while Glimpse was frozen. */
    private fun whenText(e: ActivityMonitor.Event): String {
        val from = e.heldFromMs ?: return clock.format(Date(e.atMs))
        val start = minutes.format(Date(from))
        val end = minutes.format(Date(e.atMs))
        return if (start == end) clock.format(Date(e.atMs)) else "$start\u2013$end"
    }

    /**
     * Keyboards, mice, and controllers connected from outside, with the start of the ID Android
     * derives for each. That ID stays the same whenever the same device connects again.
     */
    private fun inputDevices(ctx: Context): List<Pair<String, String>> {
        val im = ctx.getSystemService(InputManager::class.java)
        return im.inputDeviceIds.toList().mapNotNull { im.getInputDevice(it) }
            .filter { !it.isVirtual && if (Build.VERSION.SDK_INT >= 29) it.isExternal else it.vendorId != 0 }
            .distinctBy { it.descriptor }
            .map { it.name to it.descriptor.take(16) }
    }

    override suspend fun collect(ctx: Context): List<Signal> {
        val am = ctx.getSystemService(AudioManager::class.java)
        val snap = ActivityMonitor.snapshot()
        val appName = str(R.string.app_name)
        return buildSignals(category) {
            add(
                "call", str(R.string.ao_now_call_name),
                str(R.string.ao_now_call_why),
            ) { ActivityMonitor.describeMode(am.mode) }
            add(
                "cameras", str(R.string.ao_now_cameras_name),
                str(R.string.ao_now_cameras_why),
            ) { if (snap.camerasInUse.isEmpty()) str(R.string.ao_now_cameras_none_value) else Fmt.list(snap.camerasInUse) }
            add(
                "mic", str(R.string.ao_now_mic_name),
                str(R.string.ao_now_mic_why),
            ) {
                val sources = am.activeRecordingConfigurations.map { ActivityMonitor.sourceName(it.clientAudioSource) }.distinct()
                if (sources.isEmpty()) str(R.string.ao_now_mic_not_in_use_value) else str(R.string.ao_now_mic_in_use_value, Fmt.list(sources))
            }
            tags(
                "audio", str(R.string.ao_now_audio_name),
                str(R.string.ao_now_audio_why),
            ) { am.activePlaybackConfigurations.map { ActivityMonitor.usageName(it.audioAttributes.usage) }.distinct().sorted() }
            add("playing", str(R.string.ao_now_playing_name), str(R.string.ao_now_playing_why)) { am.isMusicActive }
            add("torch", str(R.string.ao_now_torch_name), str(R.string.ao_now_torch_why)) {
                str(if (snap.torchOn) R.string.common_on else R.string.common_off)
            }
            tags(
                "screens", str(R.string.ao_now_screens_name),
                str(R.string.ao_now_screens_why),
            ) {
                ctx.getSystemService(DisplayManager::class.java)
                    .getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                    .map { it.name }
            }
            pairs("inputs", str(R.string.ao_now_inputs_name), str(R.string.ao_now_inputs_why)) { inputDevices(ctx) }
            val logWhy = str(R.string.ao_now_log_why, appName, clock.format(Date(snap.startedAtMs)))
            pairs(
                "log", str(R.string.ao_now_log_name, appName),
                if (Build.VERSION.SDK_INT >= 34) logWhy + " " + str(R.string.ao_now_log_why_screenshots, appName) else logWhy,
            ) {
                if (snap.events.isEmpty()) {
                    listOf(str(R.string.ao_now_log_empty_label) to str(R.string.ao_now_log_empty_value))
                } else {
                    snap.events.map { whenText(it) to it.text }
                }
            }
        }
    }
}

// MARK: - Certificates

object Certificates {
    data class Info(val systemCount: Int, val added: List<X509Certificate>, val listHash: String)

    fun read(): Info {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val aliases = store.aliases().toList().sorted()
        val added = aliases.filter { it.startsWith("user:") }.mapNotNull { store.getCertificate(it) as? X509Certificate }
        return Info(
            systemCount = aliases.count { it.startsWith("system:") },
            added = added,
            listHash = Fmt.sha256(aliases.joinToString("\n").toByteArray()).take(16),
        )
    }

    /** Reads one field, such as CN or O, from an X.500 name. */
    fun field(principal: X500Principal, key: String): String? =
        principal.getName(X500Principal.RFC2253)
            .split(Regex("""(?<!\\),"""))
            .map { it.trim() }
            .firstOrNull { it.startsWith("$key=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.replace("\\,", ",")
            ?.takeIf { it.isNotBlank() }

    fun name(cert: X509Certificate): String =
        field(cert.subjectX500Principal, "CN") ?: field(cert.subjectX500Principal, "O") ?: cert.subjectX500Principal.name
}

object CertificatesProvider : SignalProvider {
    override val category = SignalCategory.CERTIFICATES

    override suspend fun collect(ctx: Context): List<Signal> {
        val info = runCatching { Certificates.read() }
        val noun = Device.noun
        return buildSignals(category) {
            add(
                "system", str(R.string.ao_certs_system_name),
                str(R.string.ao_certs_system_why),
            ) { info.getOrThrow().systemCount.let { plural(R.plurals.ao_certs_system_count_value, it, it) } }
            pairs(
                "added", str(R.string.ao_certs_added_name),
                str(R.string.ao_certs_added_why),
            ) {
                val added = info.getOrThrow().added
                if (added.isEmpty()) {
                    listOf(str(R.string.ao_certs_added_none_label) to str(R.string.ao_certs_added_none_value, noun))
                } else {
                    added.map { cert ->
                        val issuer = Certificates.field(cert.issuerX500Principal, "O") ?: Certificates.field(cert.issuerX500Principal, "CN")
                        val expires = Fmt.day(cert.notAfter.time)
                        val details = issuer?.let { str(R.string.ao_certs_added_issuer_value, it, expires) }
                            ?: str(R.string.ao_certs_added_expires_value, expires)
                        Certificates.name(cert) to details
                    }
                }
            }
            add(
                "hash", str(R.string.ao_certs_hash_name),
                str(R.string.ao_certs_hash_why),
            ) { info.getOrThrow().listHash }
        }
    }
}

// MARK: - Work and management

object ManagementProvider : SignalProvider {
    override val category = SignalCategory.MANAGEMENT

    private val restrictionLabels = mapOf(
        "no_install_unknown_sources" to R.string.ao_mgmt_restr_unknown_sources_value,
        "no_install_unknown_sources_globally" to R.string.ao_mgmt_restr_unknown_sources_value,
        "no_install_apps" to R.string.ao_mgmt_restr_install_apps_value,
        "no_uninstall_apps" to R.string.ao_mgmt_restr_uninstall_apps_value,
        "no_factory_reset" to R.string.ao_mgmt_restr_factory_reset_value,
        "no_debugging_features" to R.string.ao_mgmt_restr_debugging_value,
        "no_add_user" to R.string.ao_mgmt_restr_add_user_value,
        "no_modify_accounts" to R.string.ao_mgmt_restr_modify_accounts_value,
        "no_config_vpn" to R.string.ao_mgmt_restr_config_vpn_value,
        "no_config_wifi" to R.string.ao_mgmt_restr_config_wifi_value,
        "no_config_bluetooth" to R.string.ao_mgmt_restr_config_bluetooth_value,
        "no_share_location" to R.string.ao_mgmt_restr_share_location_value,
        "no_usb_file_transfer" to R.string.ao_mgmt_restr_usb_transfer_value,
        "no_config_date_time" to R.string.ao_mgmt_restr_date_time_value,
        "no_safe_boot" to R.string.ao_mgmt_restr_safe_boot_value,
        "no_outgoing_calls" to R.string.ao_mgmt_restr_outgoing_calls_value,
        "no_sms" to R.string.ao_mgmt_restr_sms_value,
        "no_config_private_dns" to R.string.ao_mgmt_restr_private_dns_value,
    )

    override suspend fun collect(ctx: Context): List<Signal> {
        val um = ctx.getSystemService(UserManager::class.java)
        val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
        val pm = ctx.packageManager
        val noun = Device.noun
        return buildSignals(category) {
            add(
                "profiles", str(R.string.ao_mgmt_profiles_name, noun),
                str(R.string.ao_mgmt_profiles_why, noun),
            ) {
                when (val n = um.userProfiles.size) {
                    1 -> str(R.string.ao_mgmt_profiles_single_value)
                    else -> str(R.string.ao_mgmt_profiles_more_value, n)
                }
            }
            if (Build.VERSION.SDK_INT >= 30) {
                add("this", str(R.string.ao_mgmt_this_name, str(R.string.app_name)), str(R.string.ao_mgmt_this_why)) {
                    str(if (um.isManagedProfile) R.string.ao_mgmt_this_work_value else R.string.ao_mgmt_this_personal_value)
                }
            }
            otherProfileApps(ctx, um, noun)
            pairs(
                "admins", str(R.string.ao_mgmt_admins_name),
                str(R.string.ao_mgmt_admins_why, noun),
            ) {
                dpm.activeAdmins.orEmpty().map { admin ->
                    val pkg = admin.packageName
                    val role = when {
                        runCatching { dpm.isDeviceOwnerApp(pkg) }.getOrDefault(false) -> str(R.string.ao_mgmt_admins_owner_value, noun)
                        runCatching { dpm.isProfileOwnerApp(pkg) }.getOrDefault(false) -> str(R.string.ao_mgmt_admins_profile_owner_value)
                        else -> str(R.string.ao_mgmt_admins_admin_value)
                    }
                    appLabel(pm, pkg) to role
                }
            }
            tags(
                "notificationAccess", str(R.string.ao_mgmt_notif_name),
                str(R.string.ao_mgmt_notif_why),
            ) {
                // The same list AndroidX reads for its own helpers; Android lets every app see it.
                NotificationManagerCompat.getEnabledListenerPackages(ctx).map { appLabel(pm, it) }.distinct().sorted()
            }
            tags(
                "restrictions", str(R.string.ao_mgmt_restrictions_name),
                str(R.string.ao_mgmt_restrictions_why),
            ) {
                val bundle = runCatching { um.userRestrictions }.getOrNull()
                val keys = bundle?.keySet()?.filter { bundle.getBoolean(it) }
                    ?: restrictionLabels.keys.filter { runCatching { um.hasUserRestriction(it) }.getOrDefault(false) }
                keys.map { key ->
                    restrictionLabels[key]?.let { str(it) }
                        ?: str(R.string.ao_mgmt_restr_other_value, key.removePrefix("no_").replace('_', ' ').replaceFirstChar { c -> c.uppercase() })
                }.distinct().sorted()
            }
            add("camera", str(R.string.ao_mgmt_camera_name), str(R.string.ao_mgmt_camera_why)) { dpm.getCameraDisabled(null) }
            add("screenshots", str(R.string.ao_mgmt_screenshots_name), str(R.string.ao_mgmt_screenshots_why)) { dpm.getScreenCaptureDisabled(null) }
            add("encryption", str(R.string.ao_mgmt_encryption_name), str(R.string.ao_mgmt_encryption_why, noun)) {
                when (dpm.storageEncryptionStatus) {
                    DevicePolicyManager.ENCRYPTION_STATUS_UNSUPPORTED -> str(R.string.ao_mgmt_encryption_unsupported_value)
                    DevicePolicyManager.ENCRYPTION_STATUS_INACTIVE -> str(R.string.common_off)
                    DevicePolicyManager.ENCRYPTION_STATUS_ACTIVATING -> str(R.string.ao_mgmt_encryption_activating_value)
                    DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE -> str(R.string.common_on)
                    DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE_DEFAULT_KEY -> str(R.string.ao_mgmt_encryption_default_key_value)
                    DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE_PER_USER -> str(R.string.ao_mgmt_encryption_per_user_value)
                    else -> str(R.string.common_unknown)
                }
            }
        }
    }

    fun appLabel(pm: PackageManager, pkg: String): String =
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private enum class ProfileKind { WORK, CLONE, PRIVATE, OTHER }

    /**
     * Android 15 names the profile type. Before Android 14, the only kind of extra profile an
     * app could see was a work profile. Android 14 added clone profiles without a public way
     * to tell them apart.
     */
    private fun kindOf(la: LauncherApps, user: UserHandle): ProfileKind {
        if (Build.VERSION.SDK_INT >= 35) {
            val type = runCatching { la.getLauncherUserInfo(user)?.userType }.getOrNull().orEmpty()
            return when {
                type.endsWith(".MANAGED") -> ProfileKind.WORK
                type.endsWith(".CLONE") -> ProfileKind.CLONE
                type.endsWith(".PRIVATE") -> ProfileKind.PRIVATE
                else -> ProfileKind.OTHER
            }
        }
        return if (Build.VERSION.SDK_INT < 34) ProfileKind.WORK else ProfileKind.OTHER
    }

    /**
     * Lists the home-screen apps in every other profile through LauncherApps, the service
     * launchers use. No permission is involved. A private space (Android 15) is left out of
     * the profile list for every app except the default launcher.
     */
    private fun SignalBuilder.otherProfileApps(ctx: Context, um: UserManager, noun: String) {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val others = runCatching { la.profiles.filter { it != Process.myUserHandle() } }.getOrDefault(emptyList())
        val why = str(R.string.ao_mgmt_other_apps_why)
        if (others.isEmpty()) {
            add("otherApps", str(R.string.ao_mgmt_other_apps_name), why) { str(R.string.ao_mgmt_other_apps_none_value, noun) }
            return
        }
        others.forEachIndexed { i, user ->
            val kind = kindOf(la, user)
            val name = when (kind) {
                ProfileKind.WORK -> R.string.ao_mgmt_work_apps_name
                ProfileKind.CLONE -> R.string.ao_mgmt_clone_apps_name
                ProfileKind.PRIVATE -> R.string.ao_mgmt_private_apps_name
                ProfileKind.OTHER -> R.string.ao_mgmt_other_apps_name
            }
            tags("otherApps$i", str(name), why) {
                la.getActivityList(null, user).map { it.label.toString() }.distinct().sortedBy { it.lowercase() }
            }
            if (kind == ProfileKind.WORK || kind == ProfileKind.OTHER) {
                val paused = if (kind == ProfileKind.WORK) R.string.ao_mgmt_paused_work_name else R.string.ao_mgmt_paused_other_name
                add("paused$i", str(paused), str(R.string.ao_mgmt_paused_why)) { um.isQuietModeEnabled(user) }
            }
        }
    }
}

// MARK: - Origin and age

/** System properties, read once through the getprop tool that every app can run. */
object SystemProps {
    @Volatile private var cache: Map<String, String>? = null

    fun all(): Map<String, String> = cache ?: read().also { cache = it }

    fun get(key: String): String? = all()[key]?.trim()?.takeIf { it.isNotEmpty() && it != "unknown" }

    private fun read(): Map<String, String> = runCatching {
        val process = ProcessBuilder("getprop").redirectErrorStream(true).start()
        val line = Regex("""^\[(.+?)]: \[(.*)]$""")
        val out = HashMap<String, String>()
        process.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { l -> line.find(l)?.let { out[it.groupValues[1]] = it.groupValues[2] } }
        }
        process.waitFor(3, TimeUnit.SECONDS)
        process.destroy()
        out
    }.getOrDefault(emptyMap())
}

object Origin {
    private val versions = mapOf(
        21 to ("5.0" to 2014), 22 to ("5.1" to 2015), 23 to ("6" to 2015), 24 to ("7.0" to 2016), 25 to ("7.1" to 2016),
        26 to ("8.0" to 2017), 27 to ("8.1" to 2017), 28 to ("9" to 2018), 29 to ("10" to 2019), 30 to ("11" to 2020),
        31 to ("12" to 2021), 32 to ("12L" to 2022), 33 to ("13" to 2022), 34 to ("14" to 2023), 35 to ("15" to 2024),
        36 to ("16" to 2025), 37 to ("17" to 2026),
    )

    /** Common Samsung sales codes. The code itself is shown either way. */
    private val samsungCodes = mapOf(
        "XAA" to R.string.ao_origin_sales_xaa_value, "VZW" to R.string.ao_origin_sales_vzw_value,
        "ATT" to R.string.ao_origin_sales_att_value, "TMB" to R.string.ao_origin_sales_tmb_value,
        "SPR" to R.string.ao_origin_sales_spr_value, "USC" to R.string.ao_origin_sales_usc_value,
        "XAC" to R.string.ao_origin_sales_xac_value, "BTU" to R.string.ao_origin_sales_btu_value,
        "EUX" to R.string.ao_origin_sales_eux_value, "DBT" to R.string.ao_origin_sales_dbt_value,
        "XEF" to R.string.ao_origin_sales_xef_value, "ITV" to R.string.ao_origin_sales_itv_value,
        "PHE" to R.string.ao_origin_sales_phe_value, "XEO" to R.string.ao_origin_sales_xeo_value,
        "INS" to R.string.ao_origin_sales_ins_value, "XSA" to R.string.ao_origin_sales_xsa_value,
        "KOO" to R.string.ao_origin_sales_koo_value, "TGY" to R.string.ao_origin_sales_tgy_value,
        "CHC" to R.string.ao_origin_sales_chc_value, "ZTO" to R.string.ao_origin_sales_zto_value,
        "XME" to R.string.ao_origin_sales_xme_value, "THL" to R.string.ao_origin_sales_thl_value,
        "XTC" to R.string.ao_origin_sales_xtc_value,
    )

    private val carrierPrefixes = listOf(
        "com.vzw.", "com.verizon.", "com.motricity.verizon", "com.att.", "com.tmobile.", "com.sprint.", "com.tracfone.",
        "com.cricketwireless.", "com.mizmowireless.", "com.uscellular", "com.metropcs.", "com.vodafone.", "de.telekom.",
        "com.telekom.", "com.orange.", "uk.co.ee.", "com.telstra.", "au.com.optus", "com.rogers.", "com.telus.", "ca.bell.",
        "com.nttdocomo.", "jp.co.nttdocomo.", "com.kddi.", "jp.softbank.", "com.sktelecom.", "com.lguplus.",
    )

    val firstApi: Int? get() = SystemProps.get("ro.product.first_api_level")?.toIntOrNull()?.takeIf { it > 0 }

    fun versionName(api: Int): String = versions[api]?.first ?: "API $api"
    fun year(api: Int): Int? = versions[api]?.second

    val salesCode: String? get() = SystemProps.get("ro.csc.sales_code")
    fun salesLabel(code: String): String? = samsungCodes[code.uppercase()]?.let { str(it) }

    /** System property keys paired with the string resource for their row label. */
    val regionKeys = listOf(
        "ro.boot.hwc" to R.string.ao_origin_region_hwc_label,
        "ro.csc.country_code" to R.string.ao_origin_region_csc_country_label,
        "ro.miui.region" to R.string.ao_origin_region_miui_label,
        "ro.product.locale" to R.string.ao_origin_region_locale_label,
        "ro.carrier" to R.string.ao_origin_region_carrier_label,
        "ro.com.google.clientidbase" to R.string.ao_origin_region_clientid_label,
        "ro.boot.hardware.sku" to R.string.ao_origin_region_sku_label,
    )

    fun otherRegionHints(): List<Pair<String, String>> {
        val shown = regionKeys.map { it.first }.toSet() + "ro.csc.sales_code"
        val pattern = Regex("region|country|sales_code|clientidbase|\\.cust|channel|market", RegexOption.IGNORE_CASE)
        return SystemProps.all()
            .filterKeys { it !in shown && pattern.containsMatchIn(it) && !it.startsWith("gsm.") && !it.startsWith("persist.sys.") && !it.startsWith("ril.") }
            .filterValues { it.isNotBlank() && it.length <= 60 }
            .toSortedMap()
            .entries.take(15)
            .map { it.key to it.value }
    }

    fun carrierApps(ctx: Context): List<String> {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val apps = pm.getInstalledApplications(0)
        return apps
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && carrierPrefixes.any(it.packageName::startsWith) }
            .map { pm.getApplicationLabel(it).toString() }
            .distinct().sorted()
    }
}

object OriginProvider : SignalProvider {
    override val category = SignalCategory.ORIGIN

    override suspend fun collect(ctx: Context): List<Signal> {
        val noun = Device.noun
        return buildSignals(category) {
            add(
                "shipped", str(R.string.ao_origin_shipped_name),
                str(R.string.ao_origin_shipped_why),
            ) {
                Origin.firstApi?.let { api ->
                    val version = Origin.versionName(api)
                    Origin.year(api)?.let { year -> str(R.string.ao_origin_shipped_year_value, version, year, Build.VERSION.RELEASE) }
                        ?: str(R.string.ao_origin_shipped_value, version, Build.VERSION.RELEASE)
                }
            }
            add("setup", str(R.string.ao_origin_setup_name), str(R.string.ao_origin_setup_why, noun)) {
                Device.setupTimeMs(ctx)?.let { "${Fmt.longDate(it)} (${Fmt.ago(it)})" }
            }
            add(
                "sales", str(R.string.ao_origin_sales_name),
                str(R.string.ao_origin_sales_why),
            ) { Origin.salesCode?.let { code -> Origin.salesLabel(code)?.let { "$code ($it)" } ?: code } }
            pairs(
                "region", str(R.string.ao_origin_region_name),
                str(R.string.ao_origin_region_why, noun),
            ) {
                val sku = if (Build.VERSION.SDK_INT >= 31) {
                    listOf(str(R.string.ao_origin_region_sku_android_label) to Build.SKU.takeIf { it != Build.UNKNOWN })
                } else {
                    emptyList()
                }
                Origin.regionKeys.map { (key, label) -> str(label) to SystemProps.get(key) } + sku
            }
            pairs(
                "other", str(R.string.ao_origin_other_name),
                str(R.string.ao_origin_other_why),
            ) { Origin.otherRegionHints().ifEmpty { null } }
            tags(
                "carrierApps", str(R.string.ao_origin_carrier_apps_name),
                str(R.string.ao_origin_carrier_apps_why, noun),
            ) { Origin.carrierApps(ctx) }
        }
    }
}
