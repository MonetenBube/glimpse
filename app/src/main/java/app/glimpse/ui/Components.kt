package app.glimpse.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.GppBad
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.glimpse.R
import app.glimpse.model.DisplayHint
import app.glimpse.model.LoadState
import app.glimpse.model.Sensitivity
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str
import app.glimpse.narrative.NarrativeItem

// MARK: - Theme

private val LightColors: ColorScheme = lightColorScheme(
    primary = Color(0xFF0F766E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCCFBF1),
    onPrimaryContainer = Color(0xFF042F2E),
    background = Color(0xFFF4F5F9),
    surface = Color(0xFFF4F5F9),
    surfaceContainerLow = Color.White,
    surfaceVariant = Color(0xFFE6E8EE),
    onSurfaceVariant = Color(0xFF5B6170),
    outline = Color(0xFF9AA0AE),
)

private val DarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFF5EEAD4),
    onPrimary = Color(0xFF042F2E),
    primaryContainer = Color(0xFF134E4A),
    onPrimaryContainer = Color(0xFFCCFBF1),
    background = Color(0xFF101217),
    surface = Color(0xFF101217),
    surfaceContainerLow = Color(0xFF1B1E25),
    surfaceVariant = Color(0xFF2A2E37),
    onSurfaceVariant = Color(0xFFA6ADBB),
    outline = Color(0xFF6B7280),
)

@Composable
fun GlimpseTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
}

val Mono = FontFamily.Monospace

@Composable
fun mono(style: TextStyle): TextStyle = style.copy(fontFamily = Mono)

private val HexColor = Regex("^#[0-9A-F]{6}$")

/** Values such as "#3A5F8C" get a small swatch of that color next to them. */
private fun swatchColor(value: String): Color? =
    if (HexColor.matches(value)) Color(0xFF000000 or value.substring(1).toLong(16)) else null

// MARK: - Containers

@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(content = content)
    }
}

@Composable
fun AppIcon(size: Dp) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.24f)),
        contentAlignment = Alignment.Center,
    ) {
        // Same layers as the launcher icon. Launchers show the middle two thirds of each layer.
        Image(painterResource(R.drawable.ic_launcher_background), contentDescription = null, modifier = Modifier.requiredSize(size * 1.5f))
        Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.requiredSize(size * 1.5f))
    }
}

// MARK: - Category row

@Composable
fun CategoryIcon(category: SignalCategory, size: Dp = 42.dp) {
    val tint = category.sensitivity.tint
    Box(
        // A shaped background instead of a clip: same look, no extra layer per row.
        Modifier
            .size(size)
            .background(tint.copy(alpha = 0.15f), IconShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(category.icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.5f))
    }
}

private val IconShape = RoundedCornerShape(12.dp)
private val CardCorner = 20.dp
private val CardTop = RoundedCornerShape(topStart = CardCorner, topEnd = CardCorner)
private val CardBottom = RoundedCornerShape(bottomStart = CardCorner, bottomEnd = CardCorner)
private val CardSingle = RoundedCornerShape(CardCorner)

/**
 * One category row drawn as a slice of a rounded card. The home list places these
 * back to back as separate lazy items, so only the rows on screen are composed,
 * instead of a whole tier at once.
 */
@Composable
fun CategoryCardRow(
    category: SignalCategory,
    state: LoadState,
    count: Int,
    first: Boolean,
    last: Boolean,
    onClick: () -> Unit,
) {
    val shape = when {
        first && last -> CardSingle
        first -> CardTop
        last -> CardBottom
        else -> RectangleShape
    }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            // Background first, as Surface does, so its rounded corners stay smooth on every
            // Android version. Rounded rows then clip so the press ripple follows the corners.
            .background(colors.surfaceContainerLow, shape)
            .then(if (shape === RectangleShape) Modifier else Modifier.clip(shape)),
    ) {
        if (!first) HorizontalDivider(Modifier.padding(start = 72.dp), color = colors.surfaceVariant)
        // SectionCard's Surface used to supply this content color.
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            CategoryRow(category, state, count, onClick)
        }
    }
}

@Composable
fun CategoryRow(category: SignalCategory, state: LoadState, count: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            // Passing the indication directly avoids the composed clickable overload.
            .clickable(interactionSource = null, indication = LocalIndication.current, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryIcon(category)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(category.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                category.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        Spacer(Modifier.width(8.dp))
        val muted = MaterialTheme.colorScheme.outline
        when (state) {
            LoadState.Idle -> Icon(
                if (category.sensitivity == Sensitivity.PASSIVE) Icons.Outlined.HourglassEmpty else Icons.Outlined.Lock,
                contentDescription = stringResource(
                    if (category.sensitivity == Sensitivity.PERMISSIONED) R.string.ui_row_needs_permission else R.string.ui_row_not_collected,
                ),
                tint = muted,
                modifier = Modifier.size(18.dp),
            )
            // Own layer, so the spinning animation redraws 18dp instead of the whole row.
            LoadState.Loading -> CircularProgressIndicator(Modifier.size(18.dp).graphicsLayer(), strokeWidth = 2.dp)
            LoadState.Loaded -> Text("$count", style = MaterialTheme.typography.labelLarge, color = muted)
            is LoadState.Denied -> Icon(Icons.Outlined.GppBad, contentDescription = stringResource(R.string.ui_row_denied), tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = muted)
    }
}

@Composable
fun TierHeader(tier: Sensitivity, modifier: Modifier = Modifier) {
    Row(modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(tier.icon, contentDescription = null, tint = tier.tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(tier.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = tier.tint)
    }
}

// MARK: - Signal card

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SignalCard(signal: Signal) {
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    fun copy(text: String) {
        clipboard.setText(AnnotatedString(text))
        // Android 13+ shows its own clipboard confirmation.
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.ui_toast_copied, Toast.LENGTH_SHORT).show()
        menu = false
    }
    val copyValueLabel = stringResource(R.string.ui_copy_value)
    SectionCard {
        Box {
            Column(
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(onClick = {}, onLongClick = { menu = true }, onLongClickLabel = copyValueLabel)
                    .padding(16.dp),
            ) {
                Text(signal.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                SignalValue(signal)
                if (signal.rationale.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(signal.rationale, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(copyValueLabel) },
                    leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                    onClick = { copy(signal.value) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ui_copy_name_value)) },
                    leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                    onClick = { copy(str(R.string.ui_copy_name_value_format, signal.name, signal.value)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SignalValue(signal: Signal) {
    val entries = signal.entries
    val valueStyle = mono(MaterialTheme.typography.bodyMedium)
    val small = mono(MaterialTheme.typography.bodySmall)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    if (entries.isNullOrEmpty() || signal.hint == DisplayHint.PLAIN) {
        Text(signal.value, style = valueStyle)
        return
    }
    when (signal.hint) {
        DisplayHint.KEY_VALUE -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            entries.forEach { e ->
                Row {
                    Text(e.label, style = MaterialTheme.typography.bodySmall, color = labelColor, modifier = Modifier.weight(0.4f))
                    Spacer(Modifier.width(8.dp))
                    Row(Modifier.weight(0.6f), verticalAlignment = Alignment.CenterVertically) {
                        swatchColor(e.value)?.let { color ->
                            Box(
                                Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(e.value, style = small)
                    }
                }
            }
        }
        DisplayHint.AXIS -> Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            entries.forEach { e ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(e.label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = labelColor)
                    Text(e.value, style = small)
                }
            }
        }
        DisplayHint.TAGS -> FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            entries.forEach { e ->
                Text(
                    e.label,
                    style = mono(MaterialTheme.typography.labelMedium),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        DisplayHint.COMPOUND -> FlowRow(
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            entries.forEach { e ->
                Column {
                    Text(e.label, style = MaterialTheme.typography.bodySmall, color = labelColor)
                    Text(e.value, style = valueStyle)
                }
            }
        }
        DisplayHint.PLAIN -> Text(signal.value, style = valueStyle)
    }
}

// MARK: - Narrative and tier cards

@Composable
fun NarrativeCard(item: NarrativeItem, onGradient: Boolean = false) {
    InfoCard(
        icon = { Icon(item.icon, contentDescription = null, tint = if (onGradient) Color(0xFF99F6E4) else MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp)) },
        title = item.headline,
        body = item.basis,
        onGradient = onGradient,
    )
}

@Composable
fun TierCard(tier: Sensitivity, onGradient: Boolean = false) {
    InfoCard(
        icon = { Icon(tier.icon, contentDescription = null, tint = if (onGradient) lerp(tier.tint, Color.White, 0.45f) else tier.tint, modifier = Modifier.size(24.dp)) },
        title = tier.title,
        body = tier.blurb,
        onGradient = onGradient,
    )
}

@Composable
private fun InfoCard(icon: @Composable () -> Unit, title: String, body: String, onGradient: Boolean) {
    val shape = RoundedCornerShape(16.dp)
    // On the intro gradient the card darkens what is behind it a little rather than lightening it,
    // so white text keeps strong contrast even over the brightest teal part of the gradient.
    val container = if (onGradient) Color.Black.copy(alpha = 0.24f) else MaterialTheme.colorScheme.surfaceContainerLow
    val secondary = if (onGradient) Color.White.copy(alpha = 0.86f) else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(container)
            .then(if (onGradient) Modifier.border(1.dp, Color.White.copy(alpha = 0.16f), shape) else Modifier)
            .padding(16.dp),
    ) {
        icon()
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (onGradient) Color.White else MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = secondary)
        }
    }
}

// MARK: - Live indicator

@Composable
fun LiveIndicator() {
    val transition = rememberInfiniteTransition(label = "live")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(tween(800, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val red = Color(0xFFE53935)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 4.dp)) {
        Box(
            Modifier
                .size(7.dp)
                .scale(pulse)
                .clip(CircleShape)
                .background(red),
        )
        Spacer(Modifier.width(5.dp))
        Text(stringResource(R.string.ui_live_badge), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = red)
    }
}
