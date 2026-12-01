// OmniUI Compose components. Copy next to OmniTheme.kt. The machined chamfer buttons (plus the orb, split and
// progress effects), the two switches, and small wrappers over Material 3 that fix the bits M3 doesn't take from
// the theme (tinted cards, text fields) and add the Omni-specific pieces (SectionLabel, StatusDot, StatusBadge).
// Everything else: plain Material 3.
package omni.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class OmniButtonVariant { Primary, Secondary, Ghost, Danger }

/** Darker accent used for primary button edges and the split-button seam. */
val OmniAccentDeep: Color = lerp(OmniColors.Accent, Color.Black, 0.30f)

/** The OmniUI button shape: top-left and bottom-right corners cut. Pass false to keep a corner square (split buttons). */
fun omniChamfer(cut: Dp = 7.dp, topStart: Boolean = true, bottomEnd: Boolean = true): Shape =
    CutCornerShape(topStart = if (topStart) cut else 0.dp, topEnd = 0.dp, bottomEnd = if (bottomEnd) cut else 0.dp, bottomStart = 0.dp)

// Colors for one variant: edge = 1dp border, top/bottom = the top-lit fill, glow = pressed corner glow, ripple = ripple tint.
private class BtnStyle(
    val edge: Color, val pressedEdge: Color, val top: Color, val bottom: Color,
    val shine: Color, val glow: Color, val content: Color, val ripple: Color,
)

private fun btnStyle(v: OmniButtonVariant): BtnStyle = when (v) {
    OmniButtonVariant.Primary -> BtnStyle(
        OmniAccentDeep, OmniAccentDeep, OmniColors.AccentHover, OmniColors.Accent,
        Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.30f), OmniColors.OnAccent, Color.White,
    )
    OmniButtonVariant.Secondary -> BtnStyle(
        OmniColors.BorderStrong, lerp(OmniColors.BorderStrong, OmniColors.Accent, 0.45f), OmniColors.Surface3, OmniColors.Surface2,
        Color.White.copy(alpha = 0.07f), OmniColors.Accent.copy(alpha = 0.32f), OmniColors.Text, OmniColors.Accent,
    )
    OmniButtonVariant.Ghost -> BtnStyle(
        Color.Transparent, Color.Transparent, Color.Transparent, Color.Transparent,
        Color.Transparent, OmniColors.Accent.copy(alpha = 0.20f), OmniColors.Muted, OmniColors.Accent,
    )
    OmniButtonVariant.Danger -> BtnStyle(
        lerp(OmniColors.BorderStrong, OmniColors.Bad, 0.4f), OmniColors.Bad, OmniColors.Surface3, OmniColors.Surface2,
        Color.White.copy(alpha = 0.07f), OmniColors.Bad.copy(alpha = 0.26f), OmniColors.Bad, OmniColors.Bad,
    )
}

/**
 * Shared machined-button body: chamfered top-lit fill, 1dp edge, a corner glow that warms while pressed, a ripple in
 * the variant's tint and a 1dp press-down. All Omni buttons are built on this. [fill] overrides the fill (progress done state).
 */
@Composable
private fun MachinedButton(
    onClick: () -> Unit,
    modifier: Modifier,
    variant: OmniButtonVariant,
    enabled: Boolean,
    shape: Shape,
    contentPadding: PaddingValues,
    fill: Pair<Color, Color>? = null,
    edgeOverride: Color? = null,
    contentOverride: Color? = null,
    overlay: (androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val s = btnStyle(variant)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val glow by animateFloatAsState(if (pressed) 1f else 0f, tween(200), label = "glow")
    val edge by animateColorAsState(edgeOverride ?: if (pressed) s.pressedEdge else s.edge, tween(120), label = "edge")
    val top by animateColorAsState(fill?.first ?: s.top, tween(300), label = "top")
    val bottom by animateColorAsState(fill?.second ?: s.bottom, tween(300), label = "bottom")
    val contentColor by animateColorAsState(contentOverride ?: s.content, tween(300), label = "content")
    // The theme ripple (LocalIndication) takes its color from LocalContentColor where the clickable is resolved, so provide the tint here.
    CompositionLocalProvider(LocalContentColor provides s.ripple) {
        Row(
            modifier
                .defaultMinSize(minWidth = OmniControlHeight, minHeight = OmniControlHeight)
                .graphicsLayer {
                    alpha = if (enabled) 1f else 0.45f
                    translationY = if (pressed) 1.dp.toPx() else 0f
                }
                .clip(shape)
                .background(Brush.verticalGradient(listOf(top, bottom)))
                .drawBehind {
                    if (glow > 0f) {
                        drawRect(
                            Brush.radialGradient(
                                listOf(s.glow.copy(alpha = s.glow.alpha * glow), Color.Transparent),
                                center = Offset.Zero, radius = maxOf(size.width * 0.75f, size.height * 1.6f),
                            ),
                        )
                    }
                    drawLine(s.shine, Offset(0f, 1.5.dp.toPx()), Offset(size.width, 1.5.dp.toPx()), 1.dp.toPx())
                    overlay?.invoke(this)
                }
                .border(1.dp, edge, shape)
                .clickable(interaction, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(contentPadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(
                LocalContentColor provides contentColor,
                LocalTextStyle provides MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (variant == OmniButtonVariant.Primary) FontWeight.SemiBold else FontWeight.Medium,
                ),
            ) { content() }
        }
    }
}

/** The standard button. One Primary per screen; Secondary for everything else; Ghost in toolbars/rows; Danger for destructive actions. */
@Composable
fun OmniButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: OmniButtonVariant = OmniButtonVariant.Secondary,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp), // shrink for dense rows of weighted buttons
    content: @Composable RowScope.() -> Unit,
) = MachinedButton(onClick, modifier, variant, enabled, omniChamfer(), contentPadding, content = content)

/** Square icon-only button (same chamfer). Always pass a contentDescription on the Icon inside. */
@Composable
fun OmniIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: OmniButtonVariant = OmniButtonVariant.Ghost,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) = MachinedButton(onClick, modifier.size(OmniControlHeight), variant, enabled, omniChamfer(6.dp), PaddingValues(0.dp), content = content)

/**
 * Orb button: hero/onboarding call to action ("Get started"). An accent orb with an arrow sits on the left and
 * sweeps across the whole button while pressed. Pill-shaped; at most one per screen, never on working screens.
 */
@Composable
fun OmniOrbButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val sweep by animateFloatAsState(if (pressed) 1f else 0f, tween(220, easing = FastOutSlowInEasing), label = "orb")
    var widthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val pill = RoundedCornerShape(50)
    val orbMin = OmniControlHeight - 6.dp
    val orbMax = with(density) { (widthPx.toDp() - 6.dp).coerceAtLeast(orbMin) }
    Box(
        modifier
            .height(OmniControlHeight)
            .alpha(if (enabled) 1f else 0.45f)
            .onSizeChanged { widthPx = it.width }
            .clip(pill)
            .background(Brush.verticalGradient(listOf(OmniColors.Surface3, OmniColors.Surface2)))
            .border(1.dp, OmniColors.BorderStrong, pill)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.padding(3.dp).fillMaxHeight().width(orbMin + (orbMax - orbMin) * sweep).clip(pill).background(OmniColors.Accent),
            contentAlignment = Alignment.CenterStart,
        ) {
            Canvas(Modifier.padding(start = (orbMin - 16.dp) / 2).size(16.dp)) {
                val w = size.width
                val stroke = 2.dp.toPx()
                drawLine(Color.White, Offset(w * 0.2f, w / 2), Offset(w * 0.8f, w / 2), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(w * 0.52f, w * 0.22f), Offset(w * 0.8f, w / 2), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(w * 0.52f, w * 0.78f), Offset(w * 0.8f, w / 2), stroke, StrokeCap.Round)
            }
        }
        Text(
            text,
            Modifier.padding(start = OmniControlHeight + 6.dp, end = 20.dp),
            color = lerp(OmniColors.Text, OmniColors.OnAccent, sweep),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

/**
 * Split button: one main action plus a menu of variants ("Export" + PDF/CSV). The arrow flips while the menu is open.
 * Put DropdownMenuItems in [menu].
 */
@Composable
fun OmniSplitButton(
    text: String,
    onClick: () -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    variant: OmniButtonVariant = OmniButtonVariant.Primary,
    enabled: Boolean = true,
    menu: @Composable ColumnScope.() -> Unit,
) {
    val turn by animateFloatAsState(if (expanded) 180f else 0f, tween(200), label = "chevron")
    Row(modifier) {
        MachinedButton(onClick, Modifier, variant, enabled, omniChamfer(bottomEnd = false), PaddingValues(horizontal = 16.dp)) { Text(text) }
        Box {
            MachinedButton(
                { onExpandedChange(!expanded) }, Modifier.offset(x = (-1).dp), variant, enabled,
                omniChamfer(topStart = false), PaddingValues(horizontal = 12.dp),
            ) {
                val tint = LocalContentColor.current
                Canvas(Modifier.size(16.dp).rotate(turn)) {
                    val w = size.width
                    drawLine(tint, Offset(w * 0.25f, w * 0.38f), Offset(w * 0.5f, w * 0.63f), 2.dp.toPx(), StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.75f, w * 0.38f), Offset(w * 0.5f, w * 0.63f), 2.dp.toPx(), StrokeCap.Round)
                }
            }
            DropdownMenu(expanded, { onExpandedChange(false) }, Modifier.background(OmniColors.Surface3), content = menu)
        }
    }
}

// Toggle behavior shared by both switches; no-op when display-only.
@Composable
private fun Modifier.switchToggle(checked: Boolean, enabled: Boolean, onCheckedChange: ((Boolean) -> Unit)?): Modifier =
    if (onCheckedChange == null) this
    else toggleable(checked, remember { MutableInteractionSource() }, null, enabled, Role.Switch, onCheckedChange)

enum class OmniProgressState { Idle, Busy, Done }

/**
 * Progress-to-done button for saves and long actions that should end in a visible confirmation. Drive [state]:
 * Busy fills a bar along the bottom ([progress] 0..1 for real progress, null = time-based fill), Done shows a check
 * and [doneText] in the ok color. The caller returns it to Idle after ~2s.
 */
@Composable
fun OmniProgressButton(
    text: String,
    state: OmniProgressState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    busyText: String = text,
    doneText: String = "Done",
    progress: Float? = null,
    variant: OmniButtonVariant = OmniButtonVariant.Primary,
) {
    val timed = remember { Animatable(0f) }
    LaunchedEffect(state) {
        if (state == OmniProgressState.Busy) { timed.snapTo(0f); timed.animateTo(1f, tween(1400, easing = FastOutSlowInEasing)) } else timed.snapTo(0f)
    }
    val fraction = progress ?: timed.value
    val barColor = if (variant == OmniButtonVariant.Primary) Color.White.copy(alpha = 0.85f) else OmniColors.Accent
    val done = state == OmniProgressState.Done
    MachinedButton(
        onClick = { if (state == OmniProgressState.Idle) onClick() },
        modifier = modifier.defaultMinSize(minWidth = 140.dp),
        variant = variant,
        enabled = true,
        shape = omniChamfer(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        fill = if (done) OmniColors.Surface3 to OmniColors.Surface3 else null,
        edgeOverride = if (done) lerp(OmniColors.BorderStrong, OmniColors.Ok, 0.4f) else null,
        contentOverride = if (done) OmniColors.Ok else null,
        overlay = {
            if (state == OmniProgressState.Busy) {
                val h = 3.dp.toPx()
                drawRect(barColor, Offset(0f, size.height - h), androidx.compose.ui.geometry.Size(size.width * fraction, h))
            }
        },
    ) {
        if (done) {
            val tint = LocalContentColor.current
            Canvas(Modifier.size(16.dp)) {
                val w = size.width
                drawLine(tint, Offset(w * 0.2f, w * 0.52f), Offset(w * 0.42f, w * 0.72f), 2.dp.toPx(), StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, w * 0.72f), Offset(w * 0.82f, w * 0.3f), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        Text(when (state) { OmniProgressState.Idle -> text; OmniProgressState.Busy -> busyText; OmniProgressState.Done -> doneText })
    }
}

/**
 * The default switch: capsule track, round thumb, ember glow when on. Use instead of M3 Switch; always next to a text label.
 * onCheckedChange = null makes it display-only (like M3 Switch), e.g. when the whole row is clickable.
 */
@Composable
fun OmniSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val f by animateFloatAsState(if (checked) 1f else 0f, tween(200, easing = FastOutSlowInEasing), label = "switch")
    val pill = RoundedCornerShape(50)
    Box(
        modifier
            .size(52.dp, 30.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .drawBehind {
                // Soft ember halo behind the track when on (drawn outside the bounds on purpose).
                if (f > 0f) drawCircle(
                    Brush.radialGradient(listOf(OmniColors.Accent.copy(alpha = 0.35f * f), Color.Transparent), center, size.width * 0.75f),
                    radius = size.width * 0.75f,
                )
            }
            .clip(pill)
            .background(lerp(OmniColors.Surface3, OmniColors.Accent, f))
            .border(1.dp, lerp(OmniColors.BorderStrong, OmniColors.AccentHover, f), pill)
            .switchToggle(checked, enabled, onCheckedChange),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.offset(x = 3.dp + 22.dp * f).size(22.dp).background(lerp(OmniColors.Muted, Color.White, f), CircleShape))
    }
}

/**
 * Icon-knob switch: the knob shows what is switched (bell, wifi, moon). A slash over the icon draws away when it turns on.
 * Use for the 1-3 headline toggles of a screen; OmniSwitch for the rest.
 */
@Composable
fun OmniIconSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    slash: Boolean = true,
) {
    val f by animateFloatAsState(if (checked) 1f else 0f, tween(200, easing = FastOutSlowInEasing), label = "iconSwitch")
    val pill = RoundedCornerShape(50)
    val stroke = lerp(OmniColors.Muted, Color.White, f)
    Box(
        modifier
            .size(60.dp, 34.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(pill)
            .background(lerp(OmniColors.Surface2, OmniColors.Accent.copy(alpha = 0.14f), f))
            .border(1.dp, lerp(OmniColors.BorderStrong, OmniColors.Accent.copy(alpha = 0.6f), f), pill)
            .switchToggle(checked, enabled, onCheckedChange),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.offset(x = 3.dp + 26.dp * f).size(26.dp).background(lerp(OmniColors.Surface3, OmniColors.Accent, f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription, Modifier.size(15.dp), tint = stroke)
            if (slash && f < 1f) Canvas(Modifier.size(15.dp)) {
                val end = Offset(size.width, size.height) * (1f - f)
                drawLine(stroke, Offset.Zero, end, 2.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

/** Signature ember glow from the top-right corner. Apply inside a clipped shape (OmniCard(glow = true) does this). */
fun Modifier.omniGlow(strength: Float = OmniGlow.Strength): Modifier = drawBehind {
    drawRect(
        Brush.radialGradient(
            listOf(OmniColors.Accent.copy(alpha = strength), Color.Transparent),
            center = Offset(size.width, 0f),
            radius = maxOf(size.width, size.height) * 1.1f,
        ),
    )
}

/** Flat panel: surface color, 1dp border, no elevation. Use instead of M3 Card. glow = true for the 1-3 key cards per screen. */
@Composable
fun OmniCard(
    modifier: Modifier = Modifier,
    glow: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    val border = BorderStroke(1.dp, OmniColors.Border)
    val inner: @Composable () -> Unit = {
        Column((if (glow) Modifier.omniGlow() else Modifier).padding(OmniSpace.S4), content = content)
    }
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier, shape = shape, color = OmniColors.Surface, border = border, content = inner)
    } else {
        Surface(modifier = modifier, shape = shape, color = OmniColors.Surface, border = border, content = inner)
    }
}

/** Section label above a group, sentence case ("Recent tasks"). Use only when the group needs a name. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = OmniColors.Muted)
}

/** Uppercase mono label. Rare: system/telemetry context only (e.g. "LIVE"), at most one per screen. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier, color: Color = OmniColors.Faint) {
    Text(text.uppercase(), modifier, style = OmniEyebrowStyle.copy(color = color))
}

/** Text input with label, hint and error. error != null shows it in red instead of the hint. */
@Composable
fun OmniTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    error: String? = null,
    singleLine: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        label = { Text(label) },
        supportingText = (error ?: hint)?.let { { Text(it) } },
        isError = error != null,
        singleLine = singleLine,
        shape = MaterialTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = OmniColors.Surface,
            unfocusedContainerColor = OmniColors.Surface,
            unfocusedBorderColor = OmniColors.BorderStrong,
            focusedBorderColor = OmniColors.Accent,
            focusedLabelColor = OmniColors.AccentText,
            cursorColor = OmniColors.Accent,
        ),
    )
}

enum class Tone { Ok, Warn, Bad, Info, Accent, Neutral }

val Tone.color: Color
    get() = when (this) {
        Tone.Ok -> OmniColors.Ok
        Tone.Warn -> OmniColors.Warn
        Tone.Bad -> OmniColors.Bad
        Tone.Info -> OmniColors.Info
        Tone.Accent -> OmniColors.AccentText
        Tone.Neutral -> OmniColors.Faint
    }

@Composable
fun StatusDot(tone: Tone, modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).background(tone.color, CircleShape))
}

/** Tinted status chip, e.g. StatusBadge("Running", Tone.Ok). Status colors are only for status. */
@Composable
fun StatusBadge(text: String, tone: Tone, modifier: Modifier = Modifier) {
    val c = tone.color
    Row(
        modifier
            .background(c.copy(alpha = 0.10f), MaterialTheme.shapes.extraSmall)
            .border(1.dp, c.copy(alpha = 0.35f), MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = c, style = MaterialTheme.typography.labelMedium)
    }
}
