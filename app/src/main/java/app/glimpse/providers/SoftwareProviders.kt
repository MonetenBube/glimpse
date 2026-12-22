package app.glimpse.providers

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.fonts.SystemFonts
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.view.autofill.AutofillManager
import android.webkit.WebView
import androidx.core.content.pm.PackageInfoCompat
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.DisplayHint
import app.glimpse.model.Fmt
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

object FontsProvider : SignalProvider {
    override val category = SignalCategory.FONTS

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val files: List<String> = if (Build.VERSION.SDK_INT >= 29) {
            SystemFonts.getAvailableFonts().mapNotNull { it.file?.name }.distinct().sorted()
        } else {
            File("/system/fonts").list()?.sorted().orEmpty()
        }
        add("count", str(R.string.sw_fonts_count_name), str(R.string.sw_fonts_count_why)) { files.size }
        tags("families", str(R.string.sw_fonts_families_name), str(R.string.sw_fonts_families_why)) {
            files.map { it.substringBefore('.').substringBefore('-') }.distinct()
        }
        tags("files", str(R.string.sw_fonts_files_name), str(R.string.sw_fonts_files_why, noun)) { files }
    }
}

object VoicesProvider : SignalProvider {
    override val category = SignalCategory.VOICES

    // Only the constructor runs on the main thread: TextToSpeech binds its engine there, and
    // building it on another thread can race its own connection callback. The binder calls that
    // read the voice list (often hundreds of entries) run on IO, off the main thread, so they
    // can't stall the home list while it scrolls.
    override suspend fun collect(ctx: Context): List<Signal> = withContext(Dispatchers.IO) {
        val noun = Device.noun
        val status = CompletableDeferred<Int>()
        var engine: TextToSpeech? = null
        try {
            // `also` stores the instance before withContext returns, so a cancellation right after
            // construction still reaches the shutdown in finally.
            val tts = withContext(Dispatchers.Main) {
                TextToSpeech(ctx.applicationContext) { status.complete(it) }.also { engine = it }
            }
            val ready = withTimeoutOrNull(6_000) { status.await() } == TextToSpeech.SUCCESS
            buildSignals(category) {
                tags("engines", str(R.string.sw_voices_engines_name), str(R.string.sw_voices_engines_why, noun)) {
                    tts.engines.map { it.label }
                }
                add("defaultEngine", str(R.string.sw_voices_default_engine_name), str(R.string.sw_voices_default_engine_why)) { tts.defaultEngine }
                if (ready) {
                    val voices = runCatching { tts.voices?.toList() }.getOrNull().orEmpty()
                    add("voiceCount", str(R.string.sw_voices_voice_count_name), str(R.string.sw_voices_voice_count_why)) { voices.size }
                    tags("downloaded", str(R.string.sw_voices_downloaded_name), str(R.string.sw_voices_downloaded_why, noun)) {
                        voices.filter {
                            !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
                        }.map { it.locale.toLanguageTag() }.distinct().sorted()
                    }
                    add("defaultVoice", str(R.string.sw_voices_default_voice_name), str(R.string.sw_voices_default_voice_why)) {
                        tts.defaultVoice?.let { "${it.name} (${it.locale.toLanguageTag()})" }
                    }
                }
                pairs("speech", str(R.string.sw_voices_speech_name), str(R.string.sw_voices_speech_why), DisplayHint.COMPOUND) {
                    val cr = ctx.contentResolver
                    val fallback = str(R.string.sw_voices_speech_default_value)
                    listOf(
                        str(R.string.sw_voices_speech_rate_label) to (Settings.Secure.getString(cr, Settings.Secure.TTS_DEFAULT_RATE) ?: fallback),
                        str(R.string.sw_voices_speech_pitch_label) to (Settings.Secure.getString(cr, Settings.Secure.TTS_DEFAULT_PITCH) ?: fallback),
                    )
                }
            }
        } finally {
            engine?.let { t -> withContext(NonCancellable + Dispatchers.Main) { t.shutdown() } }
        }
    }
}

object DefaultAppsProvider : SignalProvider {
    override val category = SignalCategory.DEFAULT_APPS

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val pm = ctx.packageManager

        fun label(pkg: String?): String? = pkg?.let {
            runCatching {
                @Suppress("DEPRECATION")
                "${pm.getApplicationLabel(pm.getApplicationInfo(it, 0))} ($it)"
            }.getOrDefault(it)
        }

        fun resolve(intent: Intent): String? {
            @Suppress("DEPRECATION")
            val ri = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) ?: return null
            val info = ri.activityInfo ?: return null
            if (info.packageName == "android" || info.name.contains("Resolver")) return str(R.string.sw_default_apps_not_chosen_value)
            return "${ri.loadLabel(pm)} (${info.packageName})"
        }

        fun version(pkg: String): String = runCatching {
            @Suppress("DEPRECATION")
            val pi = pm.getPackageInfo(pkg, 0)
            "${pi.versionName} (${PackageInfoCompat.getLongVersionCode(pi)})"
        }.getOrDefault(str(R.string.sw_default_apps_not_installed_value))

        add("browser", str(R.string.sw_default_apps_browser_name), str(R.string.sw_default_apps_browser_why)) {
            resolve(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE))
        }
        add("launcher", str(R.string.sw_default_apps_launcher_name), str(R.string.sw_default_apps_launcher_why)) {
            resolve(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        add("keyboard", str(R.string.sw_default_apps_keyboard_name), str(R.string.sw_default_apps_keyboard_why)) {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.let { ComponentName.unflattenFromString(it)?.packageName }
                ?.let(::label)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            add("autofill", str(R.string.sw_default_apps_autofill_name), str(R.string.sw_default_apps_autofill_why)) {
                ctx.getSystemService(AutofillManager::class.java)?.autofillServiceComponentName?.packageName?.let(::label) ?: str(R.string.sw_default_apps_autofill_none_value)
            }
        }
        add("dialer", str(R.string.sw_default_apps_dialer_name), str(R.string.sw_default_apps_dialer_why)) { ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let(::label) }
        add("sms", str(R.string.sw_default_apps_sms_name), str(R.string.sw_default_apps_sms_why)) { Telephony.Sms.getDefaultSmsPackage(ctx)?.let(::label) }
        add("assistant", str(R.string.sw_default_apps_assistant_name), str(R.string.sw_default_apps_assistant_why)) { resolve(Intent(Intent.ACTION_ASSIST)) }
        add("camera", str(R.string.sw_default_apps_camera_name), str(R.string.sw_default_apps_camera_why)) { resolve(Intent(MediaStore.ACTION_IMAGE_CAPTURE)) }
        add("email", str(R.string.sw_default_apps_email_name), str(R.string.sw_default_apps_email_why)) { resolve(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))) }
        add("maps", str(R.string.sw_default_apps_maps_name), str(R.string.sw_default_apps_maps_why)) { resolve(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))) }
        pairs("google", "Google Play", str(R.string.sw_default_apps_google_why)) {
            listOf(
                str(R.string.sw_default_apps_google_play_services_label) to version("com.google.android.gms"),
                "Play Store" to version("com.android.vending"),
            )
        }
        add("webview", str(R.string.sw_default_apps_webview_name), str(R.string.sw_default_apps_webview_why)) {
            WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" }
        }
    }
}

object AppInfoProvider : SignalProvider {
    override val category = SignalCategory.APP_INFO

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val pm = ctx.packageManager
        val pi: PackageInfo = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
        }
        add("package", str(R.string.sw_app_info_package_name), str(R.string.sw_app_info_package_why)) { pi.packageName }
        add("version", str(R.string.sw_app_info_version_name), str(R.string.sw_app_info_version_why)) { "${pi.versionName} (${PackageInfoCompat.getLongVersionCode(pi)})" }
        add("installed", str(R.string.sw_app_info_installed_name), str(R.string.sw_app_info_installed_why)) { Fmt.date(pi.firstInstallTime) }
        add("updated", str(R.string.sw_app_info_updated_name), str(R.string.sw_app_info_updated_why)) { Fmt.date(pi.lastUpdateTime) }
        add("installer", str(R.string.sw_app_info_installer_name), str(R.string.sw_app_info_installer_why)) {
            val installer = if (Build.VERSION.SDK_INT >= 30) {
                pm.getInstallSourceInfo(ctx.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(ctx.packageName)
            }
            installer ?: str(R.string.sw_app_info_installer_unknown_value)
        }
        add("uid", str(R.string.sw_app_info_uid_name), str(R.string.sw_app_info_uid_why, noun)) {
            ctx.applicationInfo.uid
        }
        add("profile", str(R.string.sw_app_info_profile_name), str(R.string.sw_app_info_profile_why)) { Process.myUid() / 100_000 }
        add("signing", str(R.string.sw_app_info_signing_name), str(R.string.sw_app_info_signing_why)) {
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                pi.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                pi.signatures
            }
            signatures?.firstOrNull()?.let { Fmt.sha256(it.toByteArray()) }
        }
        add("launches", str(R.string.sw_app_info_launches_name), str(R.string.sw_app_info_launches_why, noun)) {
            ctx.getSharedPreferences("stats", Context.MODE_PRIVATE).getInt("launch_count", 0)
        }
        add("target", str(R.string.sw_app_info_target_name), str(R.string.sw_app_info_target_why)) {
            pi.applicationInfo?.targetSdkVersion?.let { "API $it" }
        }
    }
}
