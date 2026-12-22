package app.glimpse.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity

private data class Nav(val depth: Int, val screen: Screen)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlimpseRoot(vm: AppViewModel) {
    val context = LocalContext.current
    var onboarding by rememberSaveable { mutableStateOf(Prefs.showOnboarding(context)) }

    // Hoisted so the home list keeps its scroll position while a detail screen is open.
    val homeList = rememberLazyListState()
    // The bar saves its scroll offset in pixels. After a change of display size the offset can be larger
    // than the bar, which crashes the layout. A new density therefore starts with a new state.
    val homeBar = key(LocalDensity.current.density) { rememberTopAppBarState() }

    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    LaunchedEffect(language) { vm.syncLanguage(language) }

    if (onboarding) {
        OnboardingScreen(onDone = {
            Prefs.setShowOnboarding(context, false)
            onboarding = false
        })
        return
    }

    BackHandler(enabled = vm.backStack.size > 1) { vm.pop() }

    AnimatedContent(
        targetState = Nav(vm.backStack.size, vm.backStack.last()),
        contentKey = { it.screen },
        transitionSpec = {
            val forward = targetState.depth >= initialState.depth
            val sign = if (forward) 1 else -1
            (slideInHorizontally { w -> sign * w / 4 } + fadeIn()) togetherWith
                (slideOutHorizontally { w -> -sign * w / 4 } + fadeOut())
        },
        label = "nav",
    ) { nav ->
        when (val screen = nav.screen) {
            Screen.Home -> HomeScreen(vm, homeList, homeBar)
            is Screen.Detail -> DetailScreen(vm, screen.category)
            Screen.Highlights -> HighlightsScreen(vm)
            Screen.About -> AboutScreen(vm, onShowIntro = {
                vm.pop()
                onboarding = true
            })
        }
    }
}
