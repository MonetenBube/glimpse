package app.glimpse.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.Sensitivity
import app.glimpse.narrative.AppInference
import app.glimpse.narrative.Narrative
import app.glimpse.narrative.NarrativeItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Stores the one setting Glimpse has: whether to show the introduction on launch. */
object Prefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun showOnboarding(ctx: Context): Boolean = prefs(ctx).getBoolean("show_onboarding", true)
    fun setShowOnboarding(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean("show_onboarding", value).apply()
    }
}

private enum class Page { WELCOME, FINGERPRINTING, HIGHLIGHTS, APPS, TIERS, LOCAL }

private data class OnboardingContent(val highlights: List<NarrativeItem>, val apps: List<NarrativeItem>) {
    val pages: List<Page> = Page.entries.filter { it != Page.APPS || apps.isNotEmpty() }
}

/**
 * Cards that can reveal a name (your headphones, your device name) come first, so they make
 * the cut whenever they exist. The rest keep their usual order.
 */
private fun introHighlights(all: List<NarrativeItem>): List<NarrativeItem> {
    val personal = all.filter { it.id == "owner" || it.id == "deviceName" }
    return (personal + (all - personal.toSet())).take(4)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private val GradientA = listOf(Color(0xFF14213D), Color(0xFF0F766E), Color(0xFF3B2A6B))
private val GradientB = listOf(Color(0xFF1E1B4B), Color(0xFF115E59), Color(0xFF14213D))

@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val dark = isSystemInDarkTheme()

    // White status bar icons over the gradient, restored when the introduction closes.
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            controller?.isAppearanceLightStatusBars = !dark
            controller?.isAppearanceLightNavigationBars = !dark
        }
    }

    val transition = rememberInfiniteTransition(label = "gradient")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(9_000, easing = LinearEasing), RepeatMode.Reverse),
        label = "t",
    )
    val colors = GradientA.indices.map { lerp(GradientA[it], GradientB[it], t) }
    val brush = Brush.linearGradient(
        colors,
        start = Offset(0f, 1200f * t),
        end = Offset(1400f, 2400f - 800f * t),
    )

    val content by produceState<OnboardingContent?>(null) {
        value = withContext(Dispatchers.IO) {
            OnboardingContent(introHighlights(Narrative.items(context)), AppInference.items(context).take(3))
        }
    }

    // Nothing here sits on a Surface, so text without its own color would fall back to black.
    // White is the default for everything drawn over the gradient.
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(
            Modifier
                .fillMaxSize()
                .background(brush),
        ) {
            val c = content
            if (c == null) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
            } else {
                OnboardingPager(c, onDone)
            }
        }
    }
}

@Composable
private fun OnboardingPager(content: OnboardingContent, onDone: () -> Unit) {
    val pages = content.pages
    val pager = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val noun = Device.noun
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { index ->
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 28.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (pages[index]) {
                    Page.WELCOME -> {
                        Spacer(Modifier.height(40.dp))
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AppIcon(112.dp) }
                        PageTitle(stringResource(R.string.ui_onboarding_welcome_title), center = true)
                        PageBody(
                            stringResource(R.string.ui_onboarding_welcome_body, noun),
                            center = true,
                        )
                    }
                    Page.FINGERPRINTING -> {
                        PageIcon(Icons.Outlined.Fingerprint)
                        PageTitle(stringResource(R.string.ui_onboarding_fingerprinting_title))
                        PageBody(
                            stringResource(R.string.ui_onboarding_fingerprinting_body1, noun),
                        )
                        PageBody(
                            stringResource(R.string.ui_onboarding_fingerprinting_body2),
                        )
                    }
                    Page.HIGHLIGHTS -> {
                        PageIcon(Icons.Outlined.AutoAwesome)
                        PageTitle(stringResource(R.string.ui_onboarding_highlights_title, noun))
                        PageBody(stringResource(R.string.ui_onboarding_highlights_body, noun))
                        content.highlights.forEach { NarrativeCard(it, onGradient = true) }
                    }
                    Page.APPS -> {
                        PageIcon(Icons.Outlined.Apps)
                        PageTitle(stringResource(R.string.ui_onboarding_apps_title))
                        PageBody(stringResource(R.string.ui_onboarding_apps_body))
                        content.apps.forEach { NarrativeCard(it, onGradient = true) }
                    }
                    Page.TIERS -> {
                        PageIcon(Icons.Outlined.Layers)
                        PageTitle(stringResource(R.string.ui_onboarding_tiers_title))
                        PageBody(stringResource(R.string.ui_onboarding_tiers_body))
                        Sensitivity.entries.forEach { TierCard(it, onGradient = true) }
                    }
                    Page.LOCAL -> {
                        PageIcon(Icons.Outlined.Lock)
                        PageTitle(stringResource(R.string.ui_onboarding_local_title))
                        PageBody(
                            stringResource(R.string.ui_onboarding_local_body1, noun),
                        )
                        PageBody(stringResource(R.string.ui_onboarding_local_body2))
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(96.dp)) {
                if (pager.currentPage > 0) {
                    TextButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }) {
                        Text(stringResource(R.string.ui_action_back), color = Color.White)
                    }
                }
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center) {
                pages.indices.forEach { i ->
                    Box(
                        Modifier
                            .padding(horizontal = 4.dp)
                            .size(if (i == pager.currentPage) 9.dp else 7.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (i == pager.currentPage) 1f else 0.4f)),
                    )
                }
            }
            val last = pager.currentPage == pages.lastIndex
            Button(
                onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF14213D)),
                modifier = Modifier.width(112.dp),
            ) {
                Text(stringResource(if (last) R.string.ui_onboarding_done else R.string.ui_onboarding_next), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PageIcon(icon: ImageVector) {
    Spacer(Modifier.height(12.dp))
    Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
}

@Composable
private fun PageTitle(text: String, center: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold,
        color = Color.White,
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PageBody(text: String, center: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = Color.White.copy(alpha = 0.88f),
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
        modifier = Modifier.fillMaxWidth(),
    )
}
