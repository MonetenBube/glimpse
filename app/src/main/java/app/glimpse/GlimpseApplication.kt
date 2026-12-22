package app.glimpse

import android.app.Application
import app.glimpse.model.Device
import app.glimpse.model.Strings
import app.glimpse.providers.ActivityMonitor

class GlimpseApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Strings.init(this)
        Device.init(this)
        ActivityMonitor.start(this)
    }
}
