package com.souleven.nothingos.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import com.souleven.nothingos.R
import kotlin.math.exp
import kotlin.random.Random

// draws the fabric and its refraction
class MenuAirView(context: Context, attrs: AttributeSet) : View(context, attrs) {
    // if shader breaks, fall back to a plain gradient
    private val air: RuntimeShader? = try {
        RuntimeShader(resources.openRawResource(R.raw.menu_air).bufferedReader().use { it.readText() })
    } catch (t: Throwable) {
        null
    }
    private val paint = Paint().apply { shader = air }
    private val fallbackPaint = Paint().apply {
        shader = LinearGradient(
            0f, 0f, 0f, 1080f,
            Color.rgb(26, 28, 26), Color.rgb(7, 8, 7), Shader.TileMode.CLAMP
        )
    }
    private val origin = IntArray(2)
    private val position = IntArray(2)
    private val visibleViewport = Rect()
    private val panelSlots = 16
    private val panelValues = FloatArray(panelSlots * 4)
    private var panelSource: (() -> List<View>)? = null
    private var fixedSource: (() -> List<View>)? = null
    private var livePanels = false
    private var viewportView: View? = null
    private val tint = FabricTint()
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var fingerX = 0f
    private var fingerY = 0f
    private var dragX = 0f
    private var dragY = 0f
    private var elapsed = 0f
    private var previousFrame = 0L
    private var headerTravel = 0
    private var geometryDirty = true
    private val geometryChanged = ViewTreeObserver.OnScrollChangedListener { refreshGeometry() }
    private val layoutChanged = ViewTreeObserver.OnGlobalLayoutListener { refreshGeometry() }

    fun followPanels(
        viewport: View?,
        source: () -> List<View>,
        live: Boolean = false,
        fixed: (() -> List<View>)? = null
    ) {
        viewportView = viewport
        panelSource = source
        livePanels = live
        fixedSource = fixed
        refreshGeometry()
    }

    fun clearPanels() {
        panelSource = null
        fixedSource = null
        refreshGeometry()
    }

    // react to fingers
    fun observeTouch(event: MotionEvent) {
        if (!isShown || !ValueAnimator.areAnimatorsEnabled()) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> startPointer(event, 0)
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index < 0) return
                getLocationOnScreen(position)
                val x = event.getRawX(index) - position[0]
                val y = event.getRawY(index) - position[1]
                val limit = minOf(width, height) * 0.24f
                dragX = (dragX + (x - fingerX) * 1.35f).coerceIn(-limit, limit)
                dragY = (dragY + (y - fingerY) * 1.35f).coerceIn(-limit, limit)
                fingerX = x
                fingerY = y
                postInvalidateOnAnimation()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == pointerId) {
                    startPointer(event, if (event.actionIndex == 0) 1 else 0)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pointerId = MotionEvent.INVALID_POINTER_ID
        }
    }

    private fun startPointer(event: MotionEvent, index: Int) {
        getLocationOnScreen(position)
        pointerId = event.getPointerId(index)
        fingerX = event.getRawX(index) - position[0]
        fingerY = event.getRawY(index) - position[1]
        dragX = 0f
        dragY = 0f
    }

    private fun clearGesture() {
        pointerId = MotionEvent.INVALID_POINTER_ID
        dragX = 0f
        dragY = 0f
    }

    fun onHeaderOffsetChanged(offset: Int) {
        headerTravel = -offset
        refreshGeometry()
    }

    private fun refreshGeometry() {
        geometryDirty = true
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(geometryChanged)
        viewTreeObserver.addOnGlobalLayoutListener(layoutChanged)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(geometryChanged)
        viewTreeObserver.removeOnGlobalLayoutListener(layoutChanged)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        previousFrame = 0L
        if (isVisible) refreshGeometry() else clearGesture()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        previousFrame = 0L
        if (hasWindowFocus) refreshGeometry() else clearGesture()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        air?.setFloatUniform("viewport", w.toFloat(), h.toFloat())
        air?.setFloatUniform("density", resources.displayMetrics.density)
    }

    override fun onDraw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated || width == 0 || height == 0) return
        if (air == null) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackPaint)
            return
        }
        val motionEnabled = ValueAnimator.areAnimatorsEnabled()
        val animate = motionEnabled && hasWindowFocus() && isShown && windowVisibility == VISIBLE
        val now = SystemClock.uptimeMillis()
        val dt = if (animate && previousFrame != 0L) (now - previousFrame).coerceAtMost(100L) / 1000f else 0f
        previousFrame = if (animate) now else 0L
        elapsed = (elapsed + dt * 0.82f) % 6.2831855f
        air?.setFloatUniform("phase", elapsed)
        tint.update(air, dt)

        if (!motionEnabled) clearGesture()
        val decay = exp(-dt * 3.8f)
        dragX *= decay
        dragY *= decay
        air?.setFloatUniform("touchFlow", fingerX, fingerY, dragX, dragY)
        val scale = minOf(width, height).toFloat()
        val travel = if (motionEnabled) ((viewportView?.scrollY ?: 0) + headerTravel) / scale * 0.24f else 0f
        air?.setFloatUniform("scrollTravel", travel)
        if (geometryDirty || livePanels) updatePanelUniforms()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        if (animate) {
            if (pointerId != MotionEvent.INVALID_POINTER_ID || livePanels) postInvalidateOnAnimation()
            else postInvalidateDelayed(24L)
        }
    }

    private fun updatePanelUniforms() {
        geometryDirty = false
        getLocationInWindow(origin)
        val viewport = viewportView
        if (viewport != null) {
            viewport.getLocationInWindow(position)
            val top = (position[1] - origin[1] - viewport.scrollY).toFloat()
            if (!viewport.getLocalVisibleRect(visibleViewport)) visibleViewport.setEmpty()
            air?.setFloatUniform("scrollClip", top + visibleViewport.top, top + visibleViewport.bottom)
        } else {
            air?.setFloatUniform("scrollClip", 0f, height.toFloat())
        }

        var count = 0

        fun add(panel: View?): Int {
            if (panel == null || count >= panelSlots) return count
            if (panel.width <= 0 || panel.height <= 0) return count
            if (panel.visibility != View.VISIBLE || !panel.isShown) return count
            panel.getLocationInWindow(position)
            val left = (position[0] - origin[0]).toFloat()
            val top = (position[1] - origin[1]).toFloat()
            val index = count * 4
            panelValues[index] = left
            panelValues[index + 1] = top
            panelValues[index + 2] = left + panel.width
            panelValues[index + 3] = top + panel.height
            count++
            return count
        }

        fixedSource?.invoke()?.forEach { add(it) }
        val fixedCount = count
        panelSource?.invoke()?.forEach { add(it) }

        air?.setFloatUniform("glassRects", panelValues)
        air?.setIntUniform("glassCount", count)
        air?.setIntUniform("fixedCount", fixedCount)
    }
}

// colour hue changes
private class FabricTint {
    private var start = Random.nextFloat() * 360f
    private var span = nextSpan()
    private var duration = nextDuration()
    private var age = 0f
    private val hsv = floatArrayOf(start, 0.75f, 1f)

    fun update(shader: RuntimeShader?, dt: Float) {
        age += dt
        if (age >= duration) {
            age -= duration
            start = (start + span + 360f) % 360f
            span = nextSpan()
            duration = nextDuration()
        }
        val t = age / duration
        val eased = t * t * (3f - 2f * t)
        hsv[0] = (start + span * eased + 360f) % 360f
        val rgb = Color.HSVToColor(hsv)
        shader?.setFloatUniform("fabricTint", Color.red(rgb) / 255f, Color.green(rgb) / 255f, Color.blue(rgb) / 255f)
    }

    private fun nextSpan(): Float {
        val degrees = 65f + Random.nextFloat() * 85f
        return if (Random.nextBoolean()) degrees else -degrees
    }

    private fun nextDuration() = 12f + Random.nextFloat() * 8f
}
