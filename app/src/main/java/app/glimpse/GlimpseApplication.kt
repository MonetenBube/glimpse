package app.glimpse

import android.app.Application
import android.content.ClipboardManager
import app.glimpse.model.Device
import app.glimpse.model.Strings
import app.glimpse.providers.ActivityMonitor

class GlimpseApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Strings.init(this)
        Device.init(this)
        // Android 8 can only create the clipboard service on a thread with a message loop, such as this
        // one. Once created, every thread gets the same service from the application context.
        getSystemService(ClipboardManager::class.java)
        ActivityMonitor.start(this)
    }
}
