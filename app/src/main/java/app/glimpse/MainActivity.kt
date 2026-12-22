package app.glimpse

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.glimpse.providers.ActivityMonitor
import app.glimpse.ui.GlimpseRoot
import app.glimpse.ui.GlimpseTheme

/** Hears about screenshots while Glimpse is on screen. Android shows the user a notice that the app noticed. */
@RequiresApi(34)
private class ScreenshotObserver(private val activity: Activity) : DefaultLifecycleObserver {
    private val callback = Activity.ScreenCaptureCallback { ActivityMonitor.onScreenshot() }

    override fun onStart(owner: LifecycleOwner) = activity.registerScreenCaptureCallback(activity.mainExecutor, callback)
    override fun onStop(owner: LifecycleOwner) = activity.unregisterScreenCaptureCallback(callback)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            // Shown in App Info as the launch count. Any app can keep a counter like this.
            val stats = getSharedPreferences("stats", Context.MODE_PRIVATE)
            stats.edit().putInt("launch_count", stats.getInt("launch_count", 0) + 1).apply()
        }
        setContent {
            GlimpseTheme { GlimpseRoot(viewModel()) }
        }
        if (Build.VERSION.SDK_INT >= 34) lifecycle.addObserver(ScreenshotObserver(this))
    }
}
