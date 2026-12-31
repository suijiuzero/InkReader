package com.inkreader.ui.component

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.inkreader.R
import com.inkreader.tts.SleepMode
import com.inkreader.ui.theme.LocalInkPalette

internal enum class Paper(val title: String, val top: Long, val bottom: Long, val ink: Long = 0xFFFAFAFA, val mark: Long = 0xFF9DE8FF) {
    AUTO("跟随主题", 0, 0),
    SEA("暮海", 0xFF456978, 0xFF182E39),
    PINE("松烟", 0xFF405D52, 0xFF122C2A, mark = 0xFFB7F5D2),
    SUNSET("晚霞", 0xFF824D42, 0xFF34232C, mark = 0xFFFFD299),
    STARS("星夜", 0xFF383963, 0xFF141529, mark = 0xFFD2BDFF),
    MOON("月白", 0xFFE0EDF6, 0xFFF9F8F4, 0xFF25394A, 0xFF00669A),
    INK("玄墨", 0xFF222327, 0xFF08090B, mark = 0xFFEEC891)
}

@Composable
internal fun Paper.topColor() = if (this == Paper.AUTO) LocalInkPalette.current.background else Color(top)
@Composable
internal fun Paper.bottomColor() = if (this == Paper.AUTO) LocalInkPalette.current.surfaceHigh else Color(bottom)
@Composable
internal fun Paper.inkColor() = if (this == Paper.AUTO) LocalInkPalette.current.textPrimary else Color(ink)
@Composable
internal fun Paper.markColor() = if (this == Paper.AUTO) LocalInkPalette.current.accent else Color(mark)

// A small letterpress mark: the same seven strokes on labels and paper samples.
@Composable
internal fun VoiceMark(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val levels = floatArrayOf(.24f, .52f, .78f, .42f, .96f, .6f, .32f)
        val step = size.width / levels.size
        levels.forEachIndexed { index, h ->
            val x = (index + .5f) * step
            drawLine(color, Offset(x, size.height * (1 - h) / 2), Offset(x, size.height * (1 + h) / 2),
                strokeWidth = step * .46f, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun PaperSwatch(paper: Paper, modifier: Modifier) {
    val fg = paper.inkColor()
    Box(modifier.clip(RoundedCornerShape(11.dp)).background(Brush.linearGradient(listOf(paper.topColor(), paper.bottomColor())))
        .border(1.dp, fg.copy(alpha = .13f), RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
        VoiceMark(paper.markColor(), Modifier.size(24.dp, 15.dp))
    }
}

@Composable
internal fun ListeningSection(label: String) {
    Text(label, color = LocalInkPalette.current.textSecondary, fontSize = 12.sp, lineHeight = 17.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = .8.sp,
        modifier = Modifier.padding(start = 3.dp, bottom = 7.dp))
}

@Composable
internal fun PrefGroup(content: @Composable ColumnScope.() -> Unit) {
    val p = LocalInkPalette.current
    val shape = RoundedCornerShape(17.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(p.background).border(1.dp, p.divider, shape), content = content)
}

@Composable
internal fun ListeningRule() {
    Spacer(Modifier.fillMaxWidth().padding(start = 56.dp, end = 14.dp).height(1.dp).background(LocalInkPalette.current.divider))
}

@Composable
internal fun PreferenceRow(title: String, subtitle: String?, icon: Int, action: () -> Unit,
                           trailing: Boolean = true) {
    val p = LocalInkPalette.current
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = action)
        .heightIn(min = 54.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(31.dp).clip(RoundedCornerShape(9.dp)).background(p.surfaceHigh), contentAlignment = Alignment.Center) {
            InkIcon(icon, null, tint = p.textSecondary, size = 18)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = p.textPrimary, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) Text(subtitle, color = p.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
        }
        if (trailing) InkIcon(R.drawable.ic_right, null, tint = p.textSecondary, size = 15)
    }
}

@Composable
internal fun ListeningPreferences(paper: Paper, speed: String, voice: String, timer: String,
                                  open: (String) -> Unit, stop: () -> Unit) {
    val fg = paper.inkColor()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
        val shape = RoundedCornerShape(18.dp)
        Row(Modifier.fillMaxWidth().clip(shape)
            .background(Brush.linearGradient(listOf(paper.topColor(), paper.bottomColor())))
            .border(1.dp, fg.copy(alpha = .16f), shape).clickable(role = Role.Button) { open("听书背景") }
            .padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            VoiceMark(paper.markColor(), Modifier.size(32.dp, 28.dp))
            Column(Modifier.weight(1f)) {
                Text("听书背景", color = fg, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
                Text("当前 · " + paper.title, color = fg.copy(alpha = .75f), fontSize = 12.sp, lineHeight = 18.sp)
            }
            InkIcon(R.drawable.ic_right, null, tint = fg, size = 17)
        }
        Spacer(Modifier.height(17.dp))
        ListeningSection("播放偏好")
        PrefGroup {
            PreferenceRow("语速与音调", speed, R.drawable.ic_listen_tune, { open("语速与音调") })
            ListeningRule()
            PreferenceRow("音色设置", voice, R.drawable.ic_headphones, { open("音色设置") })
            ListeningRule()
            PreferenceRow("定时关闭", timer, R.drawable.ic_timer, { open("定时关闭") })
        }
        Spacer(Modifier.height(12.dp))
        PrefGroup { PreferenceRow("结束听书", null, R.drawable.ic_stop, stop, trailing = false) }
    }
}

@Composable
internal fun PaperPicker(current: Paper, select: (Paper) -> Unit) {
    val p = LocalInkPalette.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 400.dp && LocalDensity.current.fontScale < 1.3f) 2 else 1
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).selectableGroup()
            .padding(start = 18.dp, end = 18.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Paper.entries.chunked(columns).forEach { entries ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    entries.forEach { item ->
                        val on = item == current
                        val shape = RoundedCornerShape(14.dp)
                        Row(Modifier.weight(1f).clip(shape).background(if (on) p.accentSoft else p.background)
                            .border(1.dp, if (on) p.accent else p.divider, shape)
                            .selectable(on, role = Role.RadioButton) { select(item) }.heightIn(min = 52.dp)
                            .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            PaperSwatch(item, Modifier.size(35.dp, 31.dp))
                            Text(item.title, Modifier.weight(1f).padding(horizontal = 8.dp), color = if (on) p.accent else p.textPrimary,
                                fontSize = 14.sp, lineHeight = 21.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                            if (on) InkIcon(R.drawable.ic_check, null, tint = p.accent, size = 15)
                        }
                    }
                    if (entries.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

internal fun SleepMode.label() = when (this) {
    SleepMode.OFF -> "不开启"
    SleepMode.CHAPTER_END -> "本章结束"
    else -> "${minutes} 分钟"
}

@Composable
internal fun ChoiceRow(label: String, selected: Boolean, onSelect: () -> Unit, index: String? = null) {
    val p = LocalInkPalette.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(if (selected) p.accentSoft else Color.Transparent)
        .selectable(selected, role = Role.RadioButton, onClick = onSelect).heightIn(min = 48.dp)
        .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (index != null) Text(index, fontSize = 12.sp, color = if (selected) p.accent else p.textSecondary)
        Text(label, Modifier.weight(1f), fontSize = 15.sp, lineHeight = 21.sp, color = if (selected) p.accent else p.textPrimary,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        if (selected) InkIcon(R.drawable.ic_check, null, tint = p.accent, size = 17)
    }
}

/** Compact, themed reset affordance shared by the reading and listening sheets.
 * The glyph is intentionally text-sized; the surrounding independent button is larger.
 */
@Composable
internal fun VoiceParameterReset(description: String, onReset: () -> Unit, iconSize: Int = 15) {
    val p = LocalInkPalette.current
    Box(Modifier.size(32.dp).clip(CircleShape)
        .clickable(role = Role.Button, onClickLabel = description, onClick = onReset),
        contentAlignment = Alignment.Center) {
        InkIcon(R.drawable.ic_voice_reset, description, tint = p.accent, size = iconSize)
    }
}

@Composable
internal fun VoiceSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, unit: String,
                         resetDescription: String, onValue: (Float) -> Unit, commit: () -> Unit) {
    val p = LocalInkPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, Modifier.weight(1f), color = p.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("%.1f".format(value) + unit, color = p.accent, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                VoiceParameterReset(resetDescription, {
                    if (value != 1f) {
                        onValue(1f)
                        commit()
                    }
                })
            }
        }
        Slider(value, onValue, Modifier.fillMaxWidth().semantics { contentDescription = label }, valueRange = range,
            steps = steps, onValueChangeFinished = commit, colors = SliderDefaults.colors(thumbColor = p.accent,
                activeTrackColor = p.accent, inactiveTrackColor = p.divider, activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent))
    }
}

@Composable
internal fun ListeningButton(icon: Int, label: String, ink: Color, onClick: () -> Unit, main: Boolean = false,
                             enabled: Boolean = true, buttonInk: Color = ink, iconSize: Int = 22, mainSize: Dp = 56.dp) {
    val tint = if (!enabled) ink.copy(alpha = .29f) else if (main) buttonInk else ink
    Box(Modifier.size(if (main) mainSize else 48.dp).clip(CircleShape)
        .then(if (main) Modifier.background(ink) else Modifier)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        InkIcon(icon, label, tint = tint, size = if (main) 26 else iconSize)
    }
}

/**
 * Flat, equal-width shortcuts: five icons and five independent hit targets.
 * A small dot communicates nondefault state without changing layout or showing
 * permanently visible labels. The tooltip and semantics retain the full names.
 */
internal data class ListeningToolSpec(
    val icon: Int,
    val label: String,
    val status: String? = null,
    val action: () -> Unit
)

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal fun ListeningToolRow(
    actions: List<ListeningToolSpec>, ink: Color, mark: Color, buttonInk: Color
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minimum = (48 * actions.size).dp
        val needsScroll = maxWidth < minimum
        val rowWidth = maxWidth.coerceAtLeast(minimum)
        Box(Modifier.fillMaxWidth().then(if (needsScroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier)) {
            Row(Modifier.width(rowWidth), verticalAlignment = Alignment.CenterVertically) {
                actions.forEach { tool ->
                    val hint = if (tool.status != null) "${tool.label} · ${tool.status}" else tool.label
                    // Keep the distribution on a direct Row child; TooltipBox
                    // has its own anchor layout and must not own Row parent data.
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        TooltipBox(
                        modifier = Modifier.fillMaxWidth(),
                        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                        tooltip = {
                            PlainTooltip(containerColor = ink, contentColor = buttonInk) {
                                Text(hint, fontSize = 12.sp)
                            }
                        },
                        state = rememberTooltipState()
                    ) {
                        Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp))
                            .semantics {
                                contentDescription = tool.label
                                tool.status?.let { stateDescription = it }
                            }
                            .clickable(role = Role.Button, onClickLabel = tool.label, onClick = tool.action),
                            contentAlignment = Alignment.Center) {
                            InkIcon(tool.icon, null, tint = ink, size = 23)
                            if (tool.status != null) {
                                Spacer(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                                    .size(4.dp).background(mark, CircleShape))
                            }
                        }
                        }
                    }
                }
            }
        }
    }
}

/** Change foreground contrast only: the actual player/sheet continues drawing behind the bars. */
@Composable
internal fun ListeningSystemBars(top: Color, bottom: Color) {
    val view = androidx.compose.ui.platform.LocalView.current
    val window = androidx.compose.runtime.remember(view) {
        generateSequence(view.context as android.content.Context?) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()?.window
    }
    androidx.compose.runtime.DisposableEffect(view, window, top, bottom) {
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        val originalStatus = controller?.isAppearanceLightStatusBars ?: false
        val originalNav = controller?.isAppearanceLightNavigationBars ?: false
        controller?.isAppearanceLightStatusBars = top.luminance() > .179f
        controller?.isAppearanceLightNavigationBars = bottom.luminance() > .179f
        onDispose {
            controller?.isAppearanceLightStatusBars = originalStatus
            controller?.isAppearanceLightNavigationBars = originalNav
        }
    }
}
