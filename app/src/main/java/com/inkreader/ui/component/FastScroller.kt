package com.inkreader.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.ui.theme.LocalInkPalette
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val CapsuleWidth = 24.dp
private val CapsuleHeight = 64.dp
private val CapsuleHitWidth = 32.dp
private val CapsuleShape = RoundedCornerShape(percent = 50)
private val BubbleShape = RoundedCornerShape(10.dp)

/**
 * 长列表右缘的快速滚动钮（竖长胶囊把手），阅读器目录抽屉与书籍详情（章节管理）共用。
 *
 * 行为：
 * - 位置跟随列表滚动（按首个可见行在总行数中的比例定位）；
 * - 按住胶囊上下拖动按比例 scrollToItem 跳行，拖动时左侧浮气泡显示目标行标签
 *   （主标签如「第 512 章」，可选副标签如章节名），松手气泡消失；
 * - 列表不可滚动时不渲染（调用方一般再按条目数门槛决定是否挂载）。
 *
 * 视觉胶囊 24×64dp 居中，命中区外扩为 32×64dp 的透明区（好按但不显大），
 * 轨道容器本身不拦截触摸，列表行其余区域的点击/手势不受影响。
 * 配色全部取 LocalInkPalette：胶囊用 surfaceHigh 浮层 +
 * divider 描边，静止半透明不抢眼；拖动时描边与三角渐变到 accent，气泡用
 * textPrimary 反色底 + surface 文字（五套主题、深浅色下都成立）。
 *
 * @param itemCount 列表总行数，必须与 LazyColumn 的实际行序一致（含标题/卷头等非条目行），
 * [labelForIndex] / [subLabelForIndex] 都按这个行下标取标签。
 */
@Composable
fun InkFastScroller(
    listState: LazyListState,
    itemCount: Int,
    labelForIndex: (Int) -> String,
    modifier: Modifier = Modifier,
    subLabelForIndex: ((Int) -> String?)? = null
) {
    val p = LocalInkPalette.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var trackHeightPx by remember { mutableIntStateOf(0) }
    var bubbleWidthPx by remember { mutableIntStateOf(0) }
    var bubbleHeightPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var dragTarget by remember { mutableIntStateOf(0) }

    val capsuleHeightPx = with(density) { CapsuleHeight.toPx() }
    val travelPx = (trackHeightPx - capsuleHeightPx).coerceAtLeast(0f)
    val travelState = rememberUpdatedState(travelPx)

    // 列表自然滚动时的位置分数：首个可见行下标 + 行内滚动进度，归一化到 [0, 1]
    val scrollFraction by remember(listState, itemCount) {
        derivedStateOf {
            if (itemCount <= 1) {
                0f
            } else {
                val first = listState.layoutInfo.visibleItemsInfo.firstOrNull()
                if (first == null) {
                    0f
                } else {
                    val within = if (first.size > 0) {
                        (-first.offset).toFloat() / first.size
                    } else {
                        0f
                    }
                    ((first.index + within.coerceIn(0f, 1f)) / (itemCount - 1)).coerceIn(0f, 1f)
                }
            }
        }
    }
    val scrollFractionState = rememberUpdatedState(scrollFraction)

    // 拖动态的视觉进度：0 = 静止（半透明、faint 三角），1 = 拖动（不透明、accent 反馈）
    val activeAnim by animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        label = "inkFastScrollerActive"
    )

    val scrollable = listState.canScrollForward || listState.canScrollBackward
    if (itemCount <= 1 || !scrollable) return

    val fraction = if (dragging) dragFraction else scrollFraction
    val capsuleTopPx = fraction * travelPx

    val capsuleBg = p.surfaceHigh.copy(alpha = 0.80f + 0.20f * activeAnim)
    val capsuleBorder = lerp(p.divider, p.accent.copy(alpha = 0.55f), activeAnim)
    val triangleColor = lerp(p.textFaint, p.accent, activeAnim)
    val capsuleElevation = (2f + 3f * activeAnim).dp

    Box(modifier.onSizeChanged { trackHeightPx = it.height }) {
        if (dragging) {
            val primary = labelForIndex(dragTarget)
            val secondary = subLabelForIndex?.invoke(dragTarget)
                ?.takeIf { it.isNotBlank() && it != primary }
            val gapPx = with(density) { 10.dp.toPx() }.roundToInt()
            val bubbleTopPx = (capsuleTopPx + capsuleHeightPx / 2f - bubbleHeightPx / 2f)
                .coerceIn(0f, (trackHeightPx - bubbleHeightPx).coerceAtLeast(0).toFloat())
                .roundToInt()
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(-(bubbleWidthPx + gapPx), bubbleTopPx) }
                    .onSizeChanged {
                        bubbleWidthPx = it.width
                        bubbleHeightPx = it.height
                    }
                    .widthIn(max = 190.dp)
                    .shadow(4.dp, BubbleShape)
                    .clip(BubbleShape)
                    .background(p.textPrimary)
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Column {
                    Text(
                        text = primary,
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.5.sp,
                        color = p.surface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (secondary != null) {
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = secondary,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 11.sp,
                            color = p.surface.copy(alpha = 0.62f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 命中区（32×64dp 透明）承接拖动，视觉胶囊（24×64dp）居中显示
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, capsuleTopPx.roundToInt()) }
                .size(CapsuleHitWidth, CapsuleHeight)
                .pointerInput(itemCount) {
                    detectDragGestures(
                        onDragStart = {
                            dragging = true
                            dragFraction = scrollFractionState.value
                            dragTarget = (dragFraction * (itemCount - 1))
                                .roundToInt()
                                .coerceIn(0, itemCount - 1)
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val travel = travelState.value
                            if (travel > 0f && itemCount > 1) {
                                dragFraction = (dragFraction + dragAmount.y / travel)
                                    .coerceIn(0f, 1f)
                                val target = (dragFraction * (itemCount - 1))
                                    .roundToInt()
                                    .coerceIn(0, itemCount - 1)
                                if (target != dragTarget) {
                                    dragTarget = target
                                    scope.launch { listState.scrollToItem(target) }
                                }
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .size(CapsuleWidth, CapsuleHeight)
                    .shadow(capsuleElevation, CapsuleShape)
                    .clip(CapsuleShape)
                    .background(capsuleBg)
                    .border(1.dp, capsuleBorder, CapsuleShape)
            ) {
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    ScrollTriangle(up = true, color = triangleColor)
                    Spacer(Modifier.height(5.dp))
                    ScrollTriangle(up = false, color = triangleColor)
                }
            }
        }
    }
}

/** 胶囊内的小三角（按主题色实心绘制，观感对齐参考图的上下双三角）。 */
@Composable
private fun ScrollTriangle(up: Boolean, color: Color) {
    Canvas(Modifier.size(9.dp)) {
        val path = Path().apply {
            if (up) {
                moveTo(size.width / 2f, 0f)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
            } else {
                moveTo(0f, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width / 2f, size.height)
            }
            close()
        }
        drawPath(path, color)
    }
}
