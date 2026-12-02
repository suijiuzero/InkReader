package com.inkreader.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.inkreader.R
import com.inkreader.ui.theme.LocalInkPalette
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val CapsuleWidth = 16.dp
private val CapsuleHeight = 54.dp
private val CapsuleHitWidth = 32.dp
private val TriangleSize = 7.dp
private val CapsuleShape = RoundedCornerShape(percent = 50)

/** 滚动停止 / 拖动结束 / 挂载闪现后，胶囊继续停留可见的时长。 */
private const val HoldMillis = 1000L

/**
 * 长列表右缘的快速滚动钮（竖长胶囊把手），阅读器目录抽屉与书籍详情（章节管理）共用。
 *
 * 行为：
 * - 位置跟随列表滚动（按首个可见行在总行数中的比例定位），隐藏期间照常同步，
 *   显形时直接出现在正确的进度位置；
 * - 按住胶囊上下拖动按比例 scrollToItem 跳行；
 * - 列表不可滚动时不渲染（调用方一般再按条目数门槛决定是否挂载）。
 *
 * 显隐：平时淡出隐藏，任一条件成立才显形——正在拖动胶囊、列表正在滚动
 * （含惯性滚动）、滚动停止/拖动结束后的约 1 秒停留期、挂载初期约 1 秒的
 * 提示闪现（仅列表可滚动时才渲染得出来）。淡入淡出约 250ms；隐藏时命中区
 * 不挂手势，绝不拦截右缘触摸。
 *
 * 视觉胶囊 16×54dp 居中（细长条观感），命中区外扩为 32×54dp 的透明区
 * （好按但不显大），轨道容器本身不拦截触摸，列表行其余区域的点击/手势不受影响。
 * 配色全部取 LocalInkPalette 的 accent：无描边无阴影，胶囊底是 accent 的
 * 淡染（alpha 0.14），双三角用 accent 75%；拖动时底色升到 0.22、三角升到
 * accent 本色，反馈同色系不跳脱（五套主题各自随 accent 染色）。
 *
 * @param itemCount 列表总行数，必须与 LazyColumn 的实际行序一致（含标题/卷头等非条目行）。
 * @param onlyWhileScrolling 首页使用：不闪现、不停留，仅滚动或操作把手时显示。
 */
@Composable
fun InkFastScroller(
    listState: LazyListState,
    itemCount: Int,
    modifier: Modifier = Modifier,
    onlyWhileScrolling: Boolean = false
) {
    // 列表自然滚动时的位置分数：首个可见行下标 + 行内滚动进度，归一化到 [0, 1]
    val scrollFraction by remember(listState, itemCount) {
        derivedStateOf {
            if (itemCount <= 1) {
                0f
            } else if (!listState.canScrollBackward) {
                0f
            } else if (!listState.canScrollForward) {
                1f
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
                    val last = listState.layoutInfo.visibleItemsInfo.last()
                    val visibleLast = if (last.size > 0) {
                        ((listState.layoutInfo.viewportEndOffset - last.offset).toFloat() / last.size)
                            .coerceIn(0f, 1f)
                    } else 0f
                    val before = first.index + within.coerceIn(0f, 1f)
                    val after = (itemCount - last.index - visibleLast).coerceAtLeast(0f)
                    (before / (before + after).coerceAtLeast(1f)).coerceIn(0f, 1f)
                }
            }
        }
    }
    FastScroller(itemCount, scrollFraction, listState.isScrollInProgress,
        listState.canScrollForward || listState.canScrollBackward, modifier, onlyWhileScrolling) {
        listState.scrollToItem(it)
    }
}

/** Adaptive shelf grids count every visible column when estimating the viewport's position. */
@Composable
fun InkFastScroller(
    gridState: LazyGridState,
    itemCount: Int,
    modifier: Modifier = Modifier,
    onlyWhileScrolling: Boolean = false
) {
    val scrollFraction by remember(gridState, itemCount) {
        derivedStateOf {
            when {
                itemCount <= 1 || !gridState.canScrollBackward -> 0f
                !gridState.canScrollForward -> 1f
                else -> {
                    val info = gridState.layoutInfo
                    val first = info.visibleItemsInfo.firstOrNull()
                    val last = info.visibleItemsInfo.lastOrNull()
                    if (first == null || last == null) 0f else {
                        val columns = (info.visibleItemsInfo.maxOfOrNull { it.column } ?: 0).plus(1).coerceAtLeast(1)
                        val firstRow = (first.index - first.column.coerceAtLeast(0)).coerceAtLeast(0)
                        val lastRow = (last.index - last.column.coerceAtLeast(0)).coerceAtLeast(firstRow)
                        val within = if (first.size.height > 0)
                            (-first.offset.y.toFloat() / first.size.height).coerceIn(0f, 1f) else 0f
                        val visibleLast = if (last.size.height > 0)
                            ((info.viewportEndOffset - last.offset.y).toFloat() / last.size.height).coerceIn(0f, 1f) else 0f
                        val before = firstRow + within * columns
                        val lastRowSize = minOf(columns, itemCount - lastRow)
                        val after = (itemCount - lastRow - lastRowSize + (1 - visibleLast) * lastRowSize).coerceAtLeast(0f)
                        (before / (before + after).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    }
                }
            }
        }
    }
    FastScroller(itemCount, scrollFraction, gridState.isScrollInProgress,
        gridState.canScrollForward || gridState.canScrollBackward, modifier, onlyWhileScrolling) {
        gridState.scrollToItem(it)
    }
}

@Composable
private fun FastScroller(
    itemCount: Int,
    scrollFraction: Float,
    scrolling: Boolean,
    scrollable: Boolean,
    modifier: Modifier,
    onlyWhileScrolling: Boolean,
    onScrollTo: suspend (Int) -> Unit
) {
    val p = LocalInkPalette.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val scrollLabel = stringResource(R.string.action_fast_scroll)
    var trackHeightPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var holding by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var dragTarget by remember { mutableIntStateOf(0) }
    val capsuleHeightPx = with(density) { CapsuleHeight.toPx() }
    val travelPx = (trackHeightPx - capsuleHeightPx).coerceAtLeast(0f)
    val travelState = rememberUpdatedState(travelPx)
    val scrollFractionState = rememberUpdatedState(scrollFraction)
    val scrollToState = rememberUpdatedState(onScrollTo)

    // 拖动态的视觉进度：0 = 静止（accent 淡染底 0.14、三角 75%），
    // 1 = 拖动（底色升到 0.22、三角升到 accent 本色）
    val activeAnim by animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        label = "inkFastScrollerActive"
    )

    // ---- 显隐状态机：平时隐藏，拖动 / 列表滚动 / 停留期内才显形 ----
    // 停留期计时：每次 poke 自增代数并重启 LaunchedEffect，HoldMillis 后自动收起，
    // 效果随组合取消，不留常驻定时器
    var holdVisible by remember { mutableStateOf(false) }
    var holdGeneration by remember { mutableIntStateOf(0) }
    val pokeHold = { holdGeneration++ }
    LaunchedEffect(holdGeneration, onlyWhileScrolling) {
        if (!onlyWhileScrolling && holdGeneration > 0) {
            holdVisible = true
            delay(HoldMillis)
            holdVisible = false
        }
    }
    // 挂载初期闪现一下提示钮的位置（列表不可滚动时下方直接 return，看不到）
    LaunchedEffect(onlyWhileScrolling) { if (!onlyWhileScrolling) pokeHold() }
    // 列表滚动 true→false（手指停手 / 惯性结束）时进入停留期
    var wasScrolling by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling) {
        if (!onlyWhileScrolling && wasScrolling && !scrolling) pokeHold()
        wasScrolling = scrolling
    }
    val chromeVisible = holding || dragging || scrolling || (!onlyWhileScrolling && holdVisible)
    val visibilityAnim by animateFloatAsState(
        targetValue = if (chromeVisible) 1f else 0f,
        animationSpec = tween(durationMillis = if (onlyWhileScrolling) 100 else 250),
        label = "inkFastScrollerVisibility"
    )

    if (itemCount <= 1 || !scrollable) return

    val fraction = if (dragging) dragFraction else scrollFraction
    val capsuleTopPx = fraction * travelPx

    val capsuleBg = p.accent.copy(alpha = 0.14f + 0.08f * activeAnim)
    val triangleColor = p.accent.copy(alpha = 0.75f + 0.25f * activeAnim)

    // 拖动手势只在显形时才组装进命中区：隐藏状态下链上根本没有 pointerInput，
    // 右缘触摸全部透传给列表，不存在隐形按钮吃触摸的问题
    val dragModifier = if (chromeVisible) {
        Modifier.pointerInput(itemCount) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                holding = true
                try { waitForUpOrCancellation() } finally { holding = false }
            }
        }.pointerInput(itemCount) {
            detectDragGestures(
                onDragStart = {
                    dragging = true
                    dragFraction = scrollFractionState.value
                    dragTarget = (dragFraction * (itemCount - 1))
                        .roundToInt()
                        .coerceIn(0, itemCount - 1)
                },
                onDragEnd = {
                    dragging = false
                    pokeHold()
                },
                onDragCancel = {
                    dragging = false
                    pokeHold()
                },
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
                            scope.launch { scrollToState.value(target) }
                        }
                    }
                }
            )
        }
    } else {
        Modifier
    }

    Box(modifier.onSizeChanged { trackHeightPx = it.height }) {
        // 命中区（32×54dp 透明）承接拖动，视觉胶囊（16×54dp）居中显示；
        // 整体 alpha 由显隐状态机驱动（隐藏 = 0 且不挂手势，见 dragModifier）
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, capsuleTopPx.roundToInt()) }
                .size(CapsuleHitWidth, CapsuleHeight)
                .graphicsLayer { alpha = visibilityAnim }
                .then(if (chromeVisible) Modifier.semantics {
                    contentDescription = scrollLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    setProgress { value ->
                        scope.launch { scrollToState.value((value.coerceIn(0f, 1f) * (itemCount - 1)).roundToInt()) }
                        true
                    }
                } else Modifier)
                .then(dragModifier),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .size(CapsuleWidth, CapsuleHeight)
                    .clip(CapsuleShape)
                    .background(capsuleBg)
            ) {
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    ScrollTriangle(up = true, color = triangleColor)
                    Spacer(Modifier.height(4.dp))
                    ScrollTriangle(up = false, color = triangleColor)
                }
            }
        }
    }
}

/** 胶囊内的小三角（按主题色实心绘制，观感对齐参考图的上下双三角）。 */
@Composable
private fun ScrollTriangle(up: Boolean, color: Color) {
    Canvas(Modifier.size(TriangleSize)) {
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
