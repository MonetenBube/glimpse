package app.glimpse.providers

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.media.MediaDrm
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.Fmt
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID

// MARK: - Installed apps

object InstalledAppsProvider : SignalProvider {
    override val category = SignalCategory.INSTALLED_APPS

    /** A named app and the package IDs it ships under. Each package is also listed in the manifest's <queries>. */
    data class Probe(val name: String, val packages: List<String>)

    val probes: List<Probe> = listOf(
        Probe("WhatsApp", listOf("com.whatsapp")),
        Probe("Telegram", listOf("org.telegram.messenger")),
        Probe("Signal", listOf("org.thoughtcrime.securesms")),
        Probe("Facebook", listOf("com.facebook.katana")),
        Probe("Messenger", listOf("com.facebook.orca")),
        Probe("Instagram", listOf("com.instagram.android")),
        Probe("Threads", listOf("com.instagram.barcelona")),
        Probe("X", listOf("com.twitter.android")),
        Probe("TikTok", listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")),
        Probe("Snapchat", listOf("com.snapchat.android")),
        Probe("LinkedIn", listOf("com.linkedin.android")),
        Probe("Reddit", listOf("com.reddit.frontpage")),
        Probe("Discord", listOf("com.discord")),
        Probe("Slack", listOf("com.Slack")),
        Probe("Zoom", listOf("us.zoom.videomeetings")),
        Probe("Teams", listOf("com.microsoft.teams")),
        Probe("Tesla", listOf("com.teslamotors.tesla")),
        Probe("YouTube", listOf("com.google.android.youtube")),
        Probe("Spotify", listOf("com.spotify.music")),
        Probe("Netflix", listOf("com.netflix.mediaclient")),
        Probe("Google Maps", listOf("com.google.android.apps.maps")),
        Probe("Waze", listOf("com.waze")),
        Probe("Uber", listOf("com.ubercab")),
        Probe("Duolingo", listOf("com.duolingo")),
        Probe("Tinder", listOf("com.tinder")),
        Probe("Deliveroo", listOf("com.deliveroo.orderapp")),
        Probe("Chrome", listOf("com.android.chrome")),
        Probe("Firefox", listOf("org.mozilla.firefox")),
        Probe("Edge", listOf("com.microsoft.emmx")),
        Probe("DuckDuckGo", listOf("com.duckduckgo.mobile.android")),
        Probe("Brave", listOf("com.brave.browser")),
        Probe("Gmail", listOf("com.google.android.gm")),
        Probe("Outlook", listOf("com.microsoft.office.outlook")),
        Probe("Proton Mail", listOf("ch.protonmail.android")),
        Probe("PayPal", listOf("com.paypal.android.p2pmobile")),
        Probe("1Password", listOf("com.onepassword.android")),
        Probe("LastPass", listOf("com.lastpass.lpandroid")),
        Probe("Bitwarden", listOf("com.x8bit.bitwarden")),
        Probe("GitHub", listOf("com.github.android")),
        Probe("Pinterest", listOf("com.pinterest")),
        Probe("Amazon", listOf("com.amazon.mShop.android.shopping")),
        Probe("Bumble", listOf("com.bumble.app")),
        Probe("Hinge", listOf("co.hinge.app")),
        Probe("Grindr", listOf("com.grindrapp.android")),
        Probe("Venmo", listOf("com.venmo")),
        Probe("Cash App", listOf("com.squareup.cash")),
        Probe("Lyft", listOf("me.lyft.android")),
        Probe("DoorDash", listOf("com.dd.doordash")),
        Probe("Twitch", listOf("tv.twitch.android.app")),
        Probe("Steam", listOf("com.valvesoftware.android.steam.community")),
        Probe("Coinbase", listOf("com.coinbase.android")),
        Probe("Proton VPN", listOf("ch.protonvpn.android")),
        Probe("NordVPN", listOf("com.nordvpn.android")),
        Probe("Google Authenticator", listOf("com.google.android.apps.authenticator2")),
        Probe("Strava", listOf("com.strava")),
        Probe("Airbnb", listOf("com.airbnb.android")),
        Probe("Booking.com", listOf("com.booking")),
        Probe("Revolut", listOf("com.revolut.revolut")),
    )

    /** Probes that are installed, with the package info of the first matching package. */
    fun detected(ctx: Context): List<Pair<Probe, PackageInfo>> {
        val pm = ctx.packageManager
        return probes.mapNotNull { probe ->
            probe.packages.firstNotNullOfOrNull { pkg ->
                @Suppress("DEPRECATION")
                runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
            }?.let { probe to it }
        }
    }

    /** Every app with a home screen icon, in this profile. */
    @Suppress("DEPRECATION")
    fun launchable(ctx: Context): List<ApplicationInfo> =
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val pm = ctx.packageManager
        val installed = detected(ctx)
        val installedNames = installed.map { it.first.name }.toSet()
        tags("detected", str(R.string.adv_apps_detected_name), str(R.string.adv_apps_detected_why)) {
            installed.map { it.first.name }
        }
        pairs("dates", str(R.string.adv_apps_dates_name), str(R.string.adv_apps_dates_why)) {
            installed.sortedBy { it.second.firstInstallTime }.map { it.first.name to Fmt.day(it.second.firstInstallTime) }
        }
        tags("missing", str(R.string.adv_apps_missing_name), str(R.string.adv_apps_missing_why)) {
            probes.map { it.name }.filter { it !in installedNames }
        }
        val launchable = launchable(ctx)
        val userApps = launchable.filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
        add("allCount", str(R.string.adv_apps_all_count_name), str(R.string.adv_apps_all_count_why)) {
            launchable.size
        }
        add("userCount", str(R.string.adv_apps_user_count_name), str(R.string.adv_apps_user_count_why, noun)) { userApps.size }
        tags("userApps", str(R.string.adv_apps_user_apps_name), str(R.string.adv_apps_user_apps_why)) {
            userApps.map { pm.getApplicationLabel(it).toString() }.sortedBy { it.lowercase() }
        }
    }
}

// MARK: - WebView fingerprint

class WebViewBridge(private val result: CompletableDeferred<String?>) {
    @JavascriptInterface
    fun post(json: String) {
        result.complete(json)
    }
}

object WebViewProvider : SignalProvider {
    override val category = SignalCategory.WEBVIEW

    private val html = """
<!doctype html><html><head><meta name="viewport" content="width=device-width"></head><body><script>
(function () {
  var out = {};
  function safe(k, f) { try { out[k] = String(f()); } catch (e) { out[k] = 'error: ' + e; } }
  safe('userAgent', function () { return navigator.userAgent; });
  safe('brands', function () {
    var d = navigator.userAgentData;
    if (!d) return 'n/a';
    return d.brands.map(function (b) { return b.brand + ' ' + b.version; }).join(', ');
  });
  safe('platform', function () { return navigator.platform; });
  safe('languages', function () { return JSON.stringify(navigator.languages); });
  safe('hardwareConcurrency', function () { return navigator.hardwareConcurrency; });
  safe('deviceMemory', function () { return navigator.deviceMemory || 'n/a'; });
  safe('maxTouchPoints', function () { return navigator.maxTouchPoints; });
  safe('timezone', function () { return Intl.DateTimeFormat().resolvedOptions().timeZone; });
  safe('timezoneOffset', function () { return new Date().getTimezoneOffset(); });
  safe('screen', function () {
    return screen.width + 'x' + screen.height + ' @' + window.devicePixelRatio + 'x, ' + screen.colorDepth + '-bit';
  });
  safe('canvas', function () {
    var c = document.createElement('canvas'); c.width = 240; c.height = 60;
    var g = c.getContext('2d');
    g.textBaseline = 'top'; g.font = '16px Arial';
    g.fillStyle = '#f60'; g.fillRect(0, 0, 240, 60);
    g.fillStyle = '#069'; g.fillText('Glimpse, hello? 👀', 2, 4);
    g.fillStyle = 'rgba(102,204,0,0.7)'; g.font = '18px serif'; g.fillText('Fingerprint 1.0', 4, 30);
    g.strokeStyle = 'rgba(100,200,0,0.7)'; g.beginPath(); g.arc(200, 30, 20, 0, Math.PI * 2); g.stroke();
    return c.toDataURL();
  });
  safe('webgl', function () {
    var gl = document.createElement('canvas').getContext('webgl');
    if (!gl) return 'unavailable';
    var ext = gl.getExtension('WEBGL_debug_renderer_info');
    var vendor = ext ? gl.getParameter(ext.UNMASKED_VENDOR_WEBGL) : gl.getParameter(gl.VENDOR);
    var renderer = ext ? gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER);
    return vendor + ' / ' + renderer;
  });
  safe('webglExtensions', function () {
    var gl = document.createElement('canvas').getContext('webgl');
    return gl ? gl.getSupportedExtensions().length : 0;
  });
  safe('fonts', function () {
    var fonts = ['Roboto', 'Noto Sans', 'Google Sans', 'Product Sans', 'SamsungOne', 'Samsung Sans',
      'OnePlus Sans', 'MiSans', 'HarmonyOS Sans', 'Arial', 'Helvetica', 'Times New Roman', 'Courier New',
      'Georgia', 'Verdana', 'Comic Sans MS', 'Droid Sans', 'Noto Serif', 'Cutive Mono', 'Coming Soon',
      'Dancing Script', 'Carrois Gothic SC', 'Source Sans Pro'];
    var base = ['monospace', 'sans-serif', 'serif'];
    var span = document.createElement('span');
    span.style.fontSize = '72px';
    span.textContent = 'mmmmmmmmmmlli1WQ';
    document.body.appendChild(span);
    var widths = {};
    base.forEach(function (b) { span.style.fontFamily = b; widths[b] = span.offsetWidth + 'x' + span.offsetHeight; });
    var found = fonts.filter(function (f) {
      return base.some(function (b) {
        span.style.fontFamily = "'" + f + "'," + b;
        return (span.offsetWidth + 'x' + span.offsetHeight) !== widths[b];
      });
    });
    document.body.removeChild(span);
    return found.join('|');
  });
  var done = false;
  function finish() { if (done) return; done = true; GlimpseBridge.post(JSON.stringify(out)); }
  try {
    var Ctx = window.OfflineAudioContext || window.webkitOfflineAudioContext;
    var ac = new Ctx(1, 44100, 44100);
    var osc = ac.createOscillator();
    osc.type = 'triangle'; osc.frequency.value = 10000;
    var comp = ac.createDynamicsCompressor();
    comp.threshold.value = -50; comp.knee.value = 40; comp.ratio.value = 12;
    comp.attack.value = 0; comp.release.value = 0.25;
    osc.connect(comp); comp.connect(ac.destination); osc.start(0);
    ac.startRendering().then(function (buf) {
      var d = buf.getChannelData(0), s = 0;
      for (var i = 4500; i < 5000; i++) s += Math.abs(d[i]);
      out.audio = String(s); finish();
    }).catch(function (e) { out.audio = 'error: ' + e; finish(); });
    setTimeout(function () { if (!out.audio) out.audio = 'timed out'; finish(); }, 4000);
  } catch (e) { out.audio = 'error: ' + e; finish(); }
})();
</script></body></html>
"""

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun run(ctx: Context): JSONObject? = withContext(Dispatchers.Main) {
        val result = CompletableDeferred<String?>()
        val webView = WebView(ctx.applicationContext)
        try {
            webView.settings.javaScriptEnabled = true
            webView.webViewClient = object : WebViewClient() {
                // Android can end the page's own process, for example when memory is short.
                // Unless the app answers true here, Android closes the whole app with it.
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    result.complete(null)
                    return true
                }
            }
            webView.addJavascriptInterface(WebViewBridge(result), "GlimpseBridge")
            webView.layout(0, 0, 1080, 1920)
            webView.loadDataWithBaseURL("https://glimpse.invalid/", html, "text/html", "utf-8", null)
            withTimeoutOrNull(10_000) { result.await() }?.let { JSONObject(it) }
        } finally {
            webView.stopLoading()
            webView.destroy()
        }
    }

    override suspend fun collect(ctx: Context): List<Signal> {
        val p = run(ctx) ?: return buildSignals(category) {
            add("failed", "WebView", str(R.string.adv_webview_failed_why)) { str(R.string.adv_webview_failed_value) }
        }
        fun s(key: String): String? = p.optString(key).takeIf { it.isNotEmpty() }
        // The page reports a few fixed English words when a reading fails. Show those in the app's language.
        fun shown(key: String): String? = s(key)?.let { v ->
            when {
                v == "n/a" -> str(R.string.adv_webview_na_value)
                v == "unavailable" -> str(R.string.adv_webview_unavailable_value)
                v == "timed out" -> str(R.string.adv_webview_timed_out_value)
                v.startsWith("error: ") -> str(R.string.adv_webview_error_value, v.removePrefix("error: "))
                else -> v
            }
        }
        return buildSignals(category) {
            add("userAgent", "navigator.userAgent", str(R.string.adv_webview_user_agent_why)) { shown("userAgent") }
            add("brands", "navigator.userAgentData", str(R.string.adv_webview_brands_why)) { shown("brands") }
            add("platform", "navigator.platform", str(R.string.adv_webview_platform_why)) { shown("platform") }
            add("languages", "navigator.languages", str(R.string.adv_webview_languages_why)) { shown("languages") }
            pairs("hardware", str(R.string.adv_webview_hardware_name), str(R.string.adv_webview_hardware_why), app.glimpse.model.DisplayHint.COMPOUND) {
                listOf(
                    str(R.string.adv_webview_hardware_cores_label) to shown("hardwareConcurrency"),
                    str(R.string.adv_webview_hardware_memory_label) to shown("deviceMemory"),
                    str(R.string.adv_webview_hardware_touch_label) to shown("maxTouchPoints"),
                )
            }
            pairs("tz", str(R.string.adv_webview_tz_name), str(R.string.adv_webview_tz_why), app.glimpse.model.DisplayHint.COMPOUND) {
                listOf(str(R.string.adv_webview_tz_zone_label) to shown("timezone"), str(R.string.adv_webview_tz_offset_label) to shown("timezoneOffset"))
            }
            add("screen", "screen", str(R.string.adv_webview_screen_why)) { shown("screen") }
            add("canvas", str(R.string.adv_webview_canvas_name), str(R.string.adv_webview_canvas_why)) {
                s("canvas")?.let { Fmt.sha256(it.toByteArray()).take(32) }
            }
            add("audio", str(R.string.adv_webview_audio_name), str(R.string.adv_webview_audio_why)) { shown("audio") }
            add("webgl", str(R.string.adv_webview_webgl_name), str(R.string.adv_webview_webgl_why)) { shown("webgl") }
            add("webglExt", str(R.string.adv_webview_webgl_ext_name), str(R.string.adv_webview_webgl_ext_why)) { shown("webglExtensions") }
            tags("fonts", str(R.string.adv_webview_fonts_name), str(R.string.adv_webview_fonts_why)) {
                shown("fonts")?.split('|')?.filter { it.isNotBlank() }
            }
        }
    }
}

// MARK: - Reinstall tracking

/** A tiny install log kept in app storage and included in Android's app backup. */
object InstallLog {
    private const val PREFS = "install_log"

    fun record(ctx: Context): List<Long> {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val log = prefs.getString("installs", "").orEmpty()
            .split(',').mapNotNull { it.toLongOrNull() }.toMutableList()
        @Suppress("DEPRECATION")
        val current = ctx.packageManager.getPackageInfo(ctx.packageName, 0).firstInstallTime
        if (current !in log) {
            log += current
            prefs.edit().putString("installs", log.sorted().joinToString(",")).apply()
        }
        return log.sorted()
    }
}

object ReinstallProvider : SignalProvider {
    override val category = SignalCategory.REINSTALL

    private val widevine: UUID = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")

    /**
     * Google's own ID for this device, handed out by the Google Services Framework. Every app
     * gets the same one, unlike the Android ID. The permission it needs is granted at install.
     */
    private fun googleServicesId(ctx: Context): String? =
        ctx.contentResolver.query(Uri.parse("content://com.google.android.gsf.gservices"), null, null, arrayOf("android_id"), null)?.use { c ->
            val raw = if (c.moveToFirst() && c.columnCount > 1) c.getString(1) else null
            raw?.toLongOrNull()?.let { java.lang.Long.toHexString(it) } ?: raw
        }

    @SuppressLint("HardwareIds")
    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        add("androidId", str(R.string.adv_reinstall_android_id_name), str(R.string.adv_reinstall_android_id_why)) {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
        }
        add("googleId", str(R.string.adv_reinstall_google_id_name), str(R.string.adv_reinstall_google_id_why)) {
            googleServicesId(ctx) ?: str(R.string.adv_reinstall_google_id_none_value)
        }
        pairs("widevine", str(R.string.adv_reinstall_widevine_name), str(R.string.adv_reinstall_widevine_why)) {
            val drm = MediaDrm(widevine)
            try {
                fun prop(name: String) = runCatching { drm.getPropertyString(name) }.getOrNull()
                listOf(
                    str(R.string.adv_reinstall_widevine_device_id_label) to runCatching { Fmt.hex(drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)) }.getOrNull(),
                    str(R.string.adv_reinstall_widevine_security_level_label) to prop("securityLevel"),
                    str(R.string.adv_reinstall_widevine_system_id_label) to prop("systemId"),
                    str(R.string.adv_reinstall_widevine_vendor_label) to prop(MediaDrm.PROPERTY_VENDOR),
                    str(R.string.adv_reinstall_widevine_version_label) to prop(MediaDrm.PROPERTY_VERSION),
                    str(R.string.adv_reinstall_widevine_max_hdcp_label) to prop("maxHdcpLevel"),
                )
            } finally {
                if (Build.VERSION.SDK_INT >= 28) drm.close() else @Suppress("DEPRECATION") drm.release()
            }
        }
        val log = InstallLog.record(ctx)
        add("count", str(R.string.adv_reinstall_count_name), str(R.string.adv_reinstall_count_why)) {
            log.size
        }
        tags("history", str(R.string.adv_reinstall_history_name), str(R.string.adv_reinstall_history_why)) { log.map(Fmt::date) }
        add("setup", str(R.string.adv_reinstall_setup_name), str(R.string.adv_reinstall_setup_why, noun)) {
            Device.setupTimeMs(ctx)?.let(Fmt::date)
        }
    }
}
