package app.glimpse.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.foundation.background
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.LoadState
import app.glimpse.model.Sensitivity
import app.glimpse.model.SignalCategory
import app.glimpse.providers.UsageAccess
import app.glimpse.narrative.AppInference
import app.glimpse.narrative.Narrative
import app.glimpse.narrative.NarrativeItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// MARK: - Home

private val HomeTiers = listOf(Sensitivity.PASSIVE, Sensitivity.PERMISSIONED, Sensitivity.ADVANCED)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel, listState: LazyListState, barState: TopAppBarState) {
    val context = LocalContext.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(barState)
    LaunchedEffect(Unit) {
        if (!vm.hasSignals) vm.refreshPassive()
    }
    val bg = MaterialTheme.colorScheme.background
    Scaffold(
        containerColor = bg,
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { vm.push(Screen.About) }) { Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.ui_about_title)) }
                },
                actions = {
                    IconButton(onClick = { vm.export(context) }, enabled = vm.hasSignals) {
                        Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.ui_action_export_report))
                    }
                },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.largeTopAppBarColors(containerColor = bg, scrolledContainerColor = bg),
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = vm.refreshingPassive,
            onRefresh = { vm.refreshPassive() },
            modifier = Modifier.padding(padding),
        ) {
            // One lazy item per category row, so only the rows on screen are composed. The
            // card look comes from each row drawing its own slice of the rounded background.
            // The app bar's nested scroll sits on the list itself, inside pull-to-refresh, so
            // scrolling back up expands the large title before the refresh indicator takes over.
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scroll.nestedScrollConnection),
            ) {
                item(key = "intro", contentType = "intro") { IntroCard(onShowHighlights = { vm.push(Screen.Highlights) }) }
                for (tier in HomeTiers) {
                    // Outer padding plus TierHeader's own keeps the old 8dp list spacing around each header.
                    item(key = "header-$tier", contentType = "header") {
                        TierHeader(tier, Modifier.padding(top = 8.dp, bottom = 8.dp))
                    }
                    val categories = SignalCategory.forTier(tier)
                    itemsIndexed(categories, key = { _, c -> c.name }, contentType = { _, _ -> "category" }) { i, c ->
                        CategoryCardRow(
                            category = c,
                            state = vm.state(c),
                            count = vm.signals(c).size,
                            first = i == 0,
                            last = i == categories.lastIndex,
                            onClick = { vm.push(Screen.Detail(c)) },
                        )
                    }
                    item(key = "footer-$tier", contentType = "footer") {
                        Text(
                            tier.blurb,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IntroCard(onShowHighlights: () -> Unit) {
    SectionCard {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.ui_home_intro_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.ui_home_intro_body, Device.noun),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onShowHighlights, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.ui_home_intro_button), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

// MARK: - Category detail

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(vm: AppViewModel, category: SignalCategory) {
    val state = vm.state(category)
    val signals = vm.signals(category)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.onPermissionResult(category)
    }
    val context = LocalContext.current
    val enable: () -> Unit = {
        when {
            vm.hasPermission(category) -> {
                val extras = vm.missingExtras(category)
                if (extras.isEmpty()) vm.refresh(category) else launcher.launch(extras.toTypedArray())
            }
            // Usage access has no prompt; the user turns it on in Settings and comes back.
            category.usesUsageAccess -> UsageAccess.openSettings(context)
            else -> launcher.launch((category.permissions + category.extraPermissions).toTypedArray())
        }
    }
    val gated = category.sensitivity == Sensitivity.PERMISSIONED && state !is LoadState.Loaded
    val loaded = state is LoadState.Loaded

    LaunchedEffect(category) {
        val current = vm.state(category)
        when {
            category.sensitivity == Sensitivity.PERMISSIONED ->
                if ((current !is LoadState.Loaded || category.refreshOnOpen) && vm.hasPermission(category)) {
                    vm.refresh(category, quiet = current is LoadState.Loaded)
                }
            current is LoadState.Idle || category.refreshOnOpen -> vm.refresh(category)
        }
    }
    LifecycleStartEffect(category) {
        // Coming back from the settings page a tip opened: show what changed.
        if (category.refreshOnOpen && vm.state(category) is LoadState.Loaded && vm.hasPermission(category)) vm.refresh(category, quiet = true)
        onStopOrDispose {}
    }
    LifecycleResumeEffect(category, loaded) {
        // Coming back from Settings, where special access such as Usage access is switched on.
        if (!loaded && category.sensitivity == Sensitivity.PERMISSIONED && vm.hasPermission(category)) vm.refresh(category)
        if (loaded && category.liveIntervalMs != null) vm.startLive(category)
        onPauseOrDispose { vm.stopLive(category) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(category.title, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = { vm.pop() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.ui_action_back)) }
                },
                actions = {
                    if (vm.live[category] == true) LiveIndicator()
                    IconButton(
                        onClick = { if (category.sensitivity == Sensitivity.PERMISSIONED) enable() else vm.refresh(category) },
                        enabled = state !is LoadState.Loading,
                    ) { Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.ui_action_refresh)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                gated -> PermissionGate(category, state, enable)
                signals.isEmpty() && !loaded -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(category.sensitivity.icon, contentDescription = null, tint = category.sensitivity.tint, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    category.sensitivity.title,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = category.sensitivity.tint,
                                )
                            }
                            Text(category.subtitle, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (signals.isEmpty()) {
                        item { Text(stringResource(R.string.ui_detail_empty, Device.noun), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    items(signals) { SignalCard(it) }
                    if (signals.isNotEmpty()) item { TipCard(category) }
                    item {
                        Text(
                            stringResource(R.string.ui_detail_footer, category.sensitivity.blurb),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionGate(category: SignalCategory, state: LoadState, onEnable: () -> Unit) {
    val context = LocalContext.current
    val tint = category.sensitivity.tint
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Box(
            Modifier
                .size(132.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(category.icon, contentDescription = null, tint = tint, modifier = Modifier.size(64.dp))
        }
        Text(category.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(
            category.permissionRationale,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        when (state) {
            LoadState.Loading -> CircularProgressIndicator()
            is LoadState.Denied -> {
                OutlinedButton(onClick = onEnable) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ui_gate_try_again))
                }
                TextButton(onClick = { openAppInfo(context) }) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ui_gate_open_settings))
                }
                Text(state.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            else -> Button(onClick = onEnable, colors = ButtonDefaults.buttonColors(containerColor = tint, contentColor = androidx.compose.ui.graphics.Color.White)) {
                Icon(Icons.Outlined.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ui_gate_enable_button, category.permissionTitle), fontWeight = FontWeight.SemiBold)
            }
        }
        Text(
            if (state is LoadState.Denied) {
                stringResource(R.string.ui_gate_denied_note)
            } else {
                if (category.usesUsageAccess) {
                    stringResource(R.string.ui_gate_settings_note, category.permissionTitle, stringResource(R.string.app_name))
                } else {
                    stringResource(R.string.ui_gate_prompt_note)
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (category.usesUsageAccess && remember { UsageAccess.mayBeRestricted(context) }) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.ui_gate_restricted_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                TextButton(onClick = { openAppInfo(context) }) { Text(stringResource(R.string.ui_gate_app_info)) }
            }
        }
    }
}

private fun openAppInfo(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    } catch (_: ActivityNotFoundException) {
        // Some managed phones have no Settings app.
    }
}

// MARK: - Highlights

private data class Highlights(val items: List<NarrativeItem>, val apps: List<NarrativeItem>, val chip: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HighlightsScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val noun = Device.noun
    val data by produceState<Highlights?>(null) {
        value = withContext(Dispatchers.IO) {
            Highlights(Narrative.items(context), AppInference.items(context), Narrative.fingerprintChip(context))
        }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.ui_highlights_title)) },
                navigationIcon = {
                    IconButton(onClick = { vm.pop() }) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.ui_action_done)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp))
                    Text(stringResource(R.string.ui_highlights_heading, Device.marketingName), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(R.string.ui_highlights_intro, noun),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SectionCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.ui_highlights_what_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            stringResource(R.string.ui_highlights_what_body, noun),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val d = data
            if (d == null) {
                item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
            } else {
                items(d.items) { NarrativeCard(it) }
                item { NarrativeCard(Narrative.uptimeItem(now)) }
                if (d.apps.isNotEmpty()) {
                    item {
                        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.ui_highlights_apps_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                stringResource(R.string.ui_highlights_apps_body, noun),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(d.apps) { NarrativeCard(it) }
                }
                item { ClosingCard(d.chip) }
            }
        }
    }
}

@Composable
private fun ClosingCard(chip: String) {
    val noun = Device.noun
    val primary = MaterialTheme.colorScheme.primary
    SectionCard(Modifier.padding(top = 12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Link, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ui_closing_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Text(
                stringResource(R.string.ui_closing_body, noun),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = primary.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(chip, style = mono(MaterialTheme.typography.bodySmall), modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
            }
            Text(
                stringResource(R.string.ui_closing_privacy, noun),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

// MARK: - About

private const val LOUPE_URL = "https://github.com/mysk-research/loupe"

/** Opens [url] in the browser, or shows the address on phones that have none. */
private fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, url, Toast.LENGTH_LONG).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(vm: AppViewModel, onShowIntro: () -> Unit) {
    val context = LocalContext.current
    val noun = Device.noun
    var showLicense by remember { mutableStateOf(false) }
    val license = remember {
        runCatching { context.resources.openRawResource(R.raw.loupe_license).bufferedReader().use { it.readText().trim() } }
            .getOrDefault("")
    }
    val version = remember {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.ui_about_title)) },
                navigationIcon = {
                    IconButton(onClick = { vm.pop() }) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.ui_action_done)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppIcon(96.dp)
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.ui_about_version, version), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                val body = stringResource(R.string.ui_about_what_body, noun)
                AboutCard(null, stringResource(R.string.ui_about_what_title)) { body }
            }
            item { Text(stringResource(R.string.ui_about_tiers_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp)) }
            items(Sensitivity.entries) { TierCard(it) }
            item {
                val body = stringResource(R.string.ui_about_privacy_body, noun)
                AboutCard(Icons.Outlined.Lock, stringResource(R.string.ui_about_privacy_title)) { body }
            }
            item {
                SectionCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Code, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.ui_about_loupe_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            stringResource(R.string.ui_about_loupe_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row {
                            TextButton(onClick = { openLink(context, LOUPE_URL) }) {
                                Text(stringResource(R.string.ui_about_loupe_link))
                            }
                            TextButton(onClick = { showLicense = !showLicense }) {
                                Text(stringResource(if (showLicense) R.string.ui_about_hide_license else R.string.ui_about_show_license))
                            }
                        }
                        if (showLicense) {
                            Text(license, style = mono(MaterialTheme.typography.bodySmall), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                OutlinedButton(onClick = onShowIntro, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_about_show_intro)) }
            }
        }
    }
}

@Composable
private fun AboutCard(icon: androidx.compose.ui.graphics.vector.ImageVector?, title: String, body: () -> String) {
    SectionCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Icon(icon, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                }
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Text(body(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
