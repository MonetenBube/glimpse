package app.glimpse.model

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * String resources for code that runs outside Compose: providers, narrative cards, and models.
 * Composables use stringResource() instead. Strings are looked up on each call, so a language
 * change in system settings shows up the next time a value is read.
 */
object Strings {
    // Only the application context is kept, which lives as long as the process, so nothing leaks.
    @SuppressLint("StaticFieldLeak")
    private lateinit var app: Context

    fun init(context: Context) {
        app = context.applicationContext
    }

    val context: Context get() = app
}

/** A string resource. Without arguments a literal % stays as written, as in the resource. */
fun str(@StringRes id: Int, vararg args: Any?): String =
    if (args.isEmpty()) Strings.context.getString(id) else Strings.context.getString(id, *args)

/** A plural resource picked by [count]. Pass the count again in [args] when the text shows it. */
fun plural(@PluralsRes id: Int, count: Int, vararg args: Any?): String =
    if (args.isEmpty()) {
        Strings.context.resources.getQuantityString(id, count)
    } else {
        Strings.context.resources.getQuantityString(id, count, *args)
    }
