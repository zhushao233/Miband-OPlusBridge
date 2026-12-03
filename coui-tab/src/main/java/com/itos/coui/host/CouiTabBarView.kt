package com.itos.coui.host

import android.content.Context
import android.graphics.Rect
import android.graphics.RecordingCanvas
import android.graphics.RenderNode
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets as ComposeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.couiBackdropSource
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.effect.LocalCouiContourGlowEnabled
import com.itos.coui.navigation.CouiNavigationItem
import com.itos.coui.navigation.NavigationBar
import com.itos.coui.theme.CouiTheme
import org.xmlpull.v1.XmlPullParser
import kotlin.math.abs

/**
 * Android View host for the unmodified COUI [NavigationBar].
 *
 * The original component samples a Compose backdrop node. This host records
 * the existing page content into a RenderNode and exposes it as that node so
 * the COUI material, refraction and contour shaders keep working above the
 * regular View tree.
 */
class CouiTabBarView @JvmOverloads constructor(
    context: Context,
    private val backdropSource: View,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    fun interface OnTabSelectedListener {
        fun onTabSelected(itemId: Int)
    }

    private data class Tab(val itemId: Int, val title: String, val iconRes: Int)

    private val composeView = ComposeView(context)
    private val backdropNode = RenderNode("coui-tab-backdrop")
    private val tabs = mutableListOf<Tab>()
    private var tabsVersion by mutableIntStateOf(0)
    private var selectedIndex by mutableIntStateOf(0)
    private var listener: OnTabSelectedListener? = null
    private var rightActionIconRes by mutableIntStateOf(0)
    private var rightActionShown by mutableStateOf(true)
    private var rightActionLabel by mutableStateOf("")
    private var rightActionColor by mutableIntStateOf(android.graphics.Color.WHITE)
    private var rightContainerColor by mutableIntStateOf(android.graphics.Color.TRANSPARENT)
    private var rightSpinning by mutableStateOf(false)
    private var contourEnabled by mutableStateOf(true)
    private var tooltipVisible by mutableStateOf(false)
    private var onRightActionClick: Runnable? = null
    private var capturePosted = false
    private var capturing = false
    private var backdrop: CouiBackdrop? = null
    private val hideTooltip = Runnable { tooltipVisible = false }
    private val captureRunnable = Runnable {
        capturePosted = false
        captureBackdrop()
        invalidateComposeDraw()
    }

    init {
        clipChildren = false
        composeView.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnDetachedFromWindow,
        )
        addView(composeView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        composeView.setContent {
            val version = tabsVersion
            val currentTabs = remember(version) { tabs.toList() }
            val backdrop = rememberCouiBackdrop(drawSource = {
                drawIntoCanvas { canvas -> canvas.nativeCanvas.drawRenderNode(backdropNode) }
            })
            this@CouiTabBarView.backdrop = backdrop
            val rightRotation = remember { Animatable(0f) }
            LaunchedEffect(rightSpinning) {
                if (rightSpinning) {
                    var firstTurn = true
                    while (true) {
                        rightRotation.animateTo(
                            targetValue = rightRotation.value + 360f,
                            animationSpec = tween(
                                durationMillis = if (firstTurn) 680 else 900,
                                easing = if (firstTurn) {
                                    CubicBezierEasing(0.2f, 0f, 0.2f, 1f)
                                } else {
                                    LinearEasing
                                },
                            ),
                        )
                        firstTurn = false
                    }
                } else {
                    val current = rightRotation.value
                    val intoTurn = current % 360f
                    val target = if (abs(intoTurn) < 0.01f) current else current + (360f - intoTurn)
                    rightRotation.animateTo(
                        targetValue = target,
                        animationSpec = tween(
                            durationMillis = 520,
                            easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f),
                        ),
                    )
                }
            }
            CompositionLocalProvider(LocalCouiContourGlowEnabled provides contourEnabled) {
                CouiTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.fillMaxSize().couiBackdropSource(backdrop))
                        if (currentTabs.isNotEmpty()) {
                            val index = selectedIndex.coerceIn(0, currentTabs.lastIndex)
                            val rightIcon = if (rightActionIconRes != 0) {
                                ImageVector.vectorResource(rightActionIconRes)
                            } else null
                            NavigationBar(
                                modifier = Modifier.fillMaxWidth(),
                                backdrop = backdrop,
                                items = currentTabs.map { tab ->
                                    CouiNavigationItem(
                                        title = tab.title,
                                        icon = ImageVector.vectorResource(tab.iconRes),
                                    )
                                },
                                selectedIndex = index,
                                rightIcon = rightIcon,
                                rightDescription = rightActionLabel.ifBlank { null },
                                rightVisible = rightActionShown && rightIcon != null,
                                onRightClick = { onRightActionClick?.run() },
                                rightContainerColor = Color(rightContainerColor),
                                rightIconColor = Color(rightActionColor),
                                rightIconRotationZ = rightRotation.value,
                                onSelection = { next ->
                                    val tab = currentTabs.getOrNull(next) ?: return@NavigationBar
                                    selectedIndex = next
                                    listener?.onTabSelected(tab.itemId)
                                },
                            )
                        }
                        if (tooltipVisible && rightActionShown && rightActionLabel.isNotBlank()) {
                            val insetBottom = with(LocalDensity.current) {
                                ComposeWindowInsets.tappableElement.getBottom(this).toDp()
                            }
                            Box(
                                Modifier.align(Alignment.BottomEnd)
                                    .padding(end = 24.dp, bottom = 104.dp + insetBottom)
                                    .background(
                                        Color(0xE61C1C1E),
                                        RoundedCornerShape(9.dp),
                                    )
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                BasicText(
                                    text = rightActionLabel,
                                    style = TextStyle(
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun setOnTabSelectedListener(listener: OnTabSelectedListener?) {
        this.listener = listener
    }

    fun setRightAction(iconRes: Int, label: String, iconColor: Int, containerColor: Int) {
        rightActionIconRes = iconRes
        rightActionLabel = label
        rightActionColor = iconColor
        rightContainerColor = containerColor
    }

    fun setRightActionVisible(visible: Boolean) {
        rightActionShown = visible
        if (!visible) tooltipVisible = false
    }

    fun setRightActionSpinning(spinning: Boolean) {
        rightSpinning = spinning
    }

    fun setOnRightActionClickListener(listener: Runnable?) {
        onRightActionClick = listener
    }

    fun setContourGlowEnabled(enabled: Boolean) {
        contourEnabled = enabled
    }

    fun setMenu(menuRes: Int, checkedItemId: Int) {
        tabs.clear()
        val parser = context.resources.getXml(menuRes)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "item") {
                val itemId = parser.getAttributeResourceValue(ANDROID_NS, "id", View.NO_ID)
                val iconRes = parser.getAttributeResourceValue(ANDROID_NS, "icon", 0)
                if (itemId != View.NO_ID && iconRes != 0) {
                    val titleRes = parser.getAttributeResourceValue(ANDROID_NS, "title", 0)
                    val title = if (titleRes != 0) {
                        context.getString(titleRes)
                    } else {
                        parser.getAttributeValue(ANDROID_NS, "title").orEmpty()
                    }
                    tabs.add(Tab(itemId, title, iconRes))
                }
            }
            event = parser.next()
        }
        selectedIndex = tabs.indexOfFirst { it.itemId == checkedItemId }.coerceAtLeast(0)
        tabsVersion++
    }

    fun check(itemId: Int) {
        val index = tabs.indexOfFirst { it.itemId == itemId }
        if (index >= 0) selectedIndex = index
    }

    fun getSelectedId(): Int = tabs.getOrNull(selectedIndex)?.itemId ?: View.NO_ID

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val insideNavigationBar = isInsideNavigationBar(event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!insideNavigationBar) return false
                removeCallbacks(hideTooltip)
                tooltipVisible = isInsideRightAction(event.x, event.y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (tooltipVisible) {
                    removeCallbacks(hideTooltip)
                    postDelayed(hideTooltip, 550L)
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestCapture()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        requestCapture()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(captureRunnable)
        capturePosted = false
        removeCallbacks(hideTooltip)
        backdropNode.discardDisplayList()
        super.onDetachedFromWindow()
    }

    /** 在正文完成本帧绘制后重新采样，避免把本帧绘制前的旧内容喂给模糊材质。 */
    fun requestCapture() {
        if (capturePosted) return
        capturePosted = true
        postOnAnimation(captureRunnable)
    }

    /**
     * Samples the page immediately after it has been drawn, so the material
     * reads the same frame the user sees instead of a deferred snapshot.
     */
    fun captureBackdropNow() {
        if (visibility != View.VISIBLE) return
        if (capturing) return
        capturing = true
        try {
            captureBackdrop()
        } finally {
            capturing = false
        }
        invalidateComposeDraw()
    }

    /** Compose keeps its display list on the child view, so it must be invalidated too. */
    private fun invalidateComposeDraw() {
        composeView.invalidate()
        for (index in 0 until composeView.childCount) {
            composeView.getChildAt(index).invalidate()
        }
    }

    private fun isInsideNavigationBar(y: Float): Boolean {
        val inset = rootWindowInsets
            ?.getInsets(WindowInsets.Type.tappableElement())?.bottom ?: 0
        return y >= height - dp(104) - inset
    }

    private fun isInsideRightAction(x: Float, y: Float): Boolean {
        if (!rightActionShown || rightActionLabel.isBlank()) return false
        val inset = rootWindowInsets
            ?.getInsets(WindowInsets.Type.tappableElement())?.bottom ?: 0
        val top = height - inset - dp(72)
        val bottom = height - inset - dp(12)
        return x >= width - dp(80) && y in top.toFloat()..bottom.toFloat()
    }

    private fun captureBackdrop() {
        if (visibility != View.VISIBLE) return
        if (!isAttachedToWindow || !backdropSource.isAttachedToWindow) return
        val width = width
        val height = height
        if (width <= 0 || height <= 0) return
        try {
            val recording = backdropNode.beginRecording(width, height)
            try {
                val hostLocation = IntArray(2)
                val sourceLocation = IntArray(2)
                getLocationInWindow(hostLocation)
                backdropSource.getLocationInWindow(sourceLocation)
                val left = (sourceLocation[0] - hostLocation[0]).toFloat()
                val top = (sourceLocation[1] - hostLocation[1]).toFloat()
                drawSourceBackground(recording, left, top)
                recording.save()
                // View.draw() does not apply the view's own scroll; the parent
                // normally does it while building the display list.
                recording.translate(
                    left - backdropSource.scrollX,
                    top - backdropSource.scrollY,
                )
                backdropSource.draw(recording)
                recording.restore()
            } finally {
                backdropNode.endRecording()
            }
            backdropNode.setPosition(0, 0, width, height)
            backdrop?.requestSourceRecord()
        } catch (unsupported: RuntimeException) {
            backdropNode.discardDisplayList()
        }
    }

    /** Fills the area the scrolled content leaves behind before it is re-drawn. */
    private fun drawSourceBackground(recording: RecordingCanvas, left: Float, top: Float) {
        val background = backdropSource.background ?: return
        val bounds = Rect(background.bounds)
        recording.save()
        try {
            recording.translate(left, top)
            background.setBounds(0, 0, backdropSource.width, backdropSource.height)
            background.draw(recording)
        } finally {
            background.bounds = bounds
            recording.restore()
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
