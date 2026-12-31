package com.inkreader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import com.inkreader.R
import com.inkreader.ui.component.InkIcon
import com.inkreader.tts.ComputerVoice
import com.inkreader.tts.ThreeEngine
import com.inkreader.tts.ThreeVoiceChoice
import com.inkreader.ui.theme.InkType
import com.inkreader.ui.theme.LocalInkPalette

/** Offline choices are intentionally visible and editable. Capability is a runtime status, not a lock on preferences. */
@Composable
internal fun ThreeVoiceModelOptions(
    selected: ThreeVoiceChoice,
    capability: ComputerVoice?,
    enabled: Boolean,
    onChange: (ThreeVoiceChoice) -> Unit,
    onOpenTimbres: (ThreeEngine, Boolean) -> Unit
) {
    val p = LocalInkPalette.current
    val minPairWidth = measuredPairWidth()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < minPairWidth || LocalDensity.current.fontScale >= 1.3f) {
            val cosySize = fittedCosyFont(maxWidth - 91.dp)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ThreeEngine.entries.forEach { engine ->
                    ModelOption(engine, selected, capability, enabled, Modifier.fillMaxWidth(), cosySize, onChange) { onOpenTimbres(engine, false) }
                }
            }
        } else {
            val cosySize = fittedCosyFont((maxWidth - 8.dp) / 2 - 91.dp)
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThreeEngine.entries.forEach { engine ->
                    ModelOption(engine, selected, capability, enabled, Modifier.weight(1f).fillMaxHeight(), cosySize, onChange) { onOpenTimbres(engine, false) }
                }
            }
        }
    }

    if (selected.needsPreparation) {
        Text("旁白音色", style = InkType.Caption, color = p.textSecondary)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val engines = ThreeEngine.entries.filter { it in selected.engines }
            if (engines.size > 1 && (maxWidth < minPairWidth || LocalDensity.current.fontScale >= 1.3f)) {
                val cosySize = fittedCosyFont(maxWidth - 91.dp)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    engines.forEach { engine ->
                        NarratorOption(engine, selected, enabled, Modifier.fillMaxWidth(), cosySize, onChange) { onOpenTimbres(engine, true) }
                    }
                }
            } else {
                val cosySize = fittedCosyFont((if (engines.size == 1) maxWidth else (maxWidth - 8.dp) / 2) - 91.dp)
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    engines.forEach { engine ->
                        NarratorOption(engine, selected, enabled, Modifier.weight(1f).fillMaxHeight(), cosySize, onChange) { onOpenTimbres(engine, true) }
                    }
                }
            }
        }
        Text("人物 · ${selected.cast?.title} 自动分配男女声", style = InkType.Caption, color = p.textSecondary)
    } else {
        Text("勾选任一模型启用多人声；双选可切换旁白。", style = InkType.Caption, color = p.textSecondary)
    }
}

@Composable
private fun ModelOption(engine: ThreeEngine, selected: ThreeVoiceChoice, capability: ComputerVoice?,
                        enabled: Boolean, modifier: Modifier, cosySize: TextUnit, onChange: (ThreeVoiceChoice) -> Unit, onDetails: () -> Unit) {
    val p = LocalInkPalette.current
    val checked = engine in selected.engines
    val supported = capability?.let { ThreeVoiceChoice(setOf(engine)).supportedBy(it) }
    val shape = RoundedCornerShape(12.dp)
    Row(modifier.clip(shape).background(if (checked) p.accentSoft else p.background)
        .border(1.dp, if (checked) p.accent else p.divider, shape),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).fillMaxHeight().heightIn(min = 56.dp)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox,
                onValueChange = { onChange(selected.toggle(engine, it)) })
            .semantics { contentDescription = "${engine.title} 模型" }.padding(start = 8.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.size(24.dp),
                colors = CheckboxDefaults.colors(checkedColor = p.accent, uncheckedColor = p.textSecondary,
                    checkmarkColor = p.surface, disabledCheckedColor = p.textFaint, disabledUncheckedColor = p.divider))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                EngineTitle(engine, cosySize, if (enabled) p.textPrimary else p.textFaint)
                Text(when (supported) {
                    true -> "电脑支持"
                    false -> "当前不可用"
                    null -> "待连接"
                }, style = InkType.Caption, color = p.textSecondary)
            }
        }
        DetailArrow("${engine.title} 人物音色", enabled, onDetails)
    }
}

@Composable
private fun NarratorOption(engine: ThreeEngine, selected: ThreeVoiceChoice, enabled: Boolean,
                           modifier: Modifier, cosySize: TextUnit, onChange: (ThreeVoiceChoice) -> Unit, onDetails: () -> Unit) {
    val p = LocalInkPalette.current
    val chosen = selected.narrator == engine
    val shape = RoundedCornerShape(10.dp)
    Row(modifier.clip(shape).background(if (chosen) p.accentSoft else p.background)
        .border(1.dp, if (chosen) p.accent else p.divider, shape),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
            .selectable(chosen, enabled = enabled, role = Role.RadioButton,
                onClick = { onChange(selected.chooseNarrator(engine)) })
            .semantics { contentDescription = "${engine.title} 旁白" }
            .padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            RadioButton(chosen, onClick = null, enabled = enabled, modifier = Modifier.size(24.dp),
                colors = RadioButtonDefaults.colors(selectedColor = p.accent, unselectedColor = p.textSecondary))
            Box(Modifier.weight(1f)) { EngineTitle(engine, cosySize, if (enabled) p.textPrimary else p.textFaint) }
        }
        DetailArrow("${engine.title} 旁白音色", enabled, onDetails)
    }
}

/**
 * Width excludes the indicator, independent 48dp arrow, and existing card padding.
 * Measure in the actual theme/font scale, so narrow or magnified screens choose one card per row.
 */
@Composable
private fun measuredPairWidth(): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val body = InkType.Body
    val cosyMin = body.copy(fontSize = 11.sp)
    val labelWidth = maxOf(
        measurer.measure(AnnotatedString(ThreeEngine.COSY.title), cosyMin, maxLines = 1, softWrap = false).size.width,
        measurer.measure(AnnotatedString(ThreeEngine.QWEN.title), body, maxLines = 1, softWrap = false).size.width
    )
    return (with(density) { labelWidth.toDp() } + 91.dp) * 2 + 8.dp
}

@Composable
private fun fittedCosyFont(available: Dp): TextUnit {
    val body = InkType.Body
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val width = with(density) { available.coerceAtLeast(0.dp).roundToPx() }
    return fitCosyTitleSp(body.fontSize.value, width) { size ->
        measurer.measure(AnnotatedString(ThreeEngine.COSY.title), body.copy(fontSize = size.sp),
            maxLines = 1, softWrap = false).size.width
    }.sp
}

internal fun fitCosyTitleSp(baseSp: Float, availablePx: Int, measurePx: (Float) -> Int): Float {
    var result = (baseSp - 1f).coerceAtLeast(11f)
    while (result > 7f && measurePx(result) > availablePx) result = (result - .5f).coerceAtLeast(7f)
    return result
}

@Composable
private fun EngineTitle(engine: ThreeEngine, cosySize: TextUnit, color: Color) {
    val body = InkType.Body
    if (engine == ThreeEngine.COSY) {
        Text(engine.title, style = body.copy(fontSize = cosySize), color = color, maxLines = 1, softWrap = false)
    } else Text(engine.title, style = body, color = color)
}

@Composable
private fun DetailArrow(label: String, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalInkPalette.current
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(9.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        InkIcon(R.drawable.ic_right, null, tint = if (enabled) p.textSecondary else p.textFaint, size = 16)
    }
}
