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
    private var fixedSize = 0f
    private var livePanels = false
    private var viewportView: View? = null
    private val tint = FabricTint()
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var fingerX = 0f
    private var fingerY = 0f
    private var wake: FabricWake? = null
    private var elapsed = 0f
    private var previousFrame = 0L
    private var geometryDirty = true
    private val geometryChanged = ViewTreeObserver.OnScrollChangedListener { refreshGeometry() }
    private val layoutChanged = ViewTreeObserver.OnGlobalLayoutListener { refreshGeometry() }
    private val frameDriver = ValueAnimator.ofFloat(0f, 1f).apply {
        repeatCount = ValueAnimator.INFINITE
        duration = 1000L
        addUpdateListener { invalidate() }
    }

    fun followPanels(
        viewport: View?,
        source: () -> List<View>,
        live: Boolean = false,
        fixed: (() -> List<View>)? = null,
        fixedSize: Float = 0f
    ) {
        viewportView = viewport
        panelSource = source
        livePanels = live
        fixedSource = fixed
        this.fixedSize = fixedSize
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
            MotionEvent.ACTION_MOVE -> followPointer(event)
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == pointerId) {
                    followPointer(event)
                    startPointer(event, if (event.actionIndex == 0) 1 else 0)
                }
            }
            MotionEvent.ACTION_UP -> {
                followPointer(event)
                pointerId = MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_CANCEL -> pointerId = MotionEvent.INVALID_POINTER_ID
        }
    }

    private fun followPointer(event: MotionEvent) {
        val index = event.findPointerIndex(pointerId)
        if (index < 0) return
        getLocationOnScreen(position)
        val offsetX = event.getRawX(index) - event.getX(index) - position[0]
        val offsetY = event.getRawY(index) - event.getY(index) - position[1]
        for (sample in 0 until event.historySize) {
            moveTo(event.getHistoricalX(index, sample) + offsetX, event.getHistoricalY(index, sample) + offsetY)
        }
        moveTo(event.getX(index) + offsetX, event.getY(index) + offsetY)
        postInvalidateOnAnimation()
    }

    private fun moveTo(x: Float, y: Float) {
        wake?.drag(fingerX, fingerY, x, y)
        fingerX = x
        fingerY = y
    }

    private fun startPointer(event: MotionEvent, index: Int) {
        getLocationOnScreen(position)
        pointerId = event.getPointerId(index)
        fingerX = event.getRawX(index) - position[0]
        fingerY = event.getRawY(index) - position[1]
    }

    private fun clearGesture() {
        pointerId = MotionEvent.INVALID_POINTER_ID
        wake?.clear()
    }

    internal fun refreshGeometry() {
        geometryDirty = true
        invalidate()
    }

    private fun updateTicker() {
        val shouldRun = isAttachedToWindow &&
            isShown &&
            windowVisibility == VISIBLE &&
            ValueAnimator.areAnimatorsEnabled()
        if (shouldRun) {
            if (!frameDriver.isStarted) frameDriver.start()
        } else {
            if (frameDriver.isStarted) frameDriver.cancel()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(geometryChanged)
        viewTreeObserver.addOnGlobalLayoutListener(layoutChanged)
        updateTicker()
    }

    override fun onDetachedFromWindow() {
        frameDriver.cancel()
        viewTreeObserver.removeOnScrollChangedListener(geometryChanged)
        viewTreeObserver.removeOnGlobalLayoutListener(layoutChanged)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        previousFrame = 0L
        if (isVisible) refreshGeometry() else clearGesture()
        updateTicker()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateTicker()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) refreshGeometry() else clearGesture()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        pointerId = MotionEvent.INVALID_POINTER_ID
        wake = if (w > 0 && h > 0 && air != null) FabricWake(w, h, resources.displayMetrics.density) else null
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
        val animate = motionEnabled && isShown && windowVisibility == VISIBLE
        val now = SystemClock.uptimeMillis()
        val dt = if (animate && previousFrame != 0L) (now - previousFrame).coerceAtMost(100L) / 1000f else 0f
        previousFrame = if (animate) now else 0L
        elapsed = (elapsed + dt * 0.82f) % 6.2831855f
        air?.setFloatUniform("phase", elapsed)
        tint.update(air, dt)

        if (!motionEnabled) clearGesture()
        wake?.update(air, dt)
        if (geometryDirty || livePanels) updatePanelUniforms()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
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

        fun add(panel: View?, isFixed: Boolean): Int {
            if (panel == null || count >= panelSlots) return count
            if (panel.width <= 0 || panel.height <= 0) return count
            if (panel.visibility != View.VISIBLE || !panel.isShown) return count
            panel.getLocationInWindow(position)
            val x = (position[0] - origin[0]).toFloat()
            val y = (position[1] - origin[1]).toFloat()
            val w = panel.width.toFloat()
            val h = panel.height.toFloat()
            val left: Float
            val top: Float
            val right: Float
            val bottom: Float
            if (isFixed && fixedSize > 0f) {
                val padStart = panel.paddingStart.toFloat()
                val padTop = panel.paddingTop.toFloat()
                val contentW = (w - padStart - panel.paddingEnd.toFloat()).coerceAtLeast(0f)
                val contentH = (h - padTop - panel.paddingBottom.toFloat()).coerceAtLeast(0f)
                val side = minOf(fixedSize, contentW, contentH)
                left = x + padStart + (contentW - side) * 0.5f
                top = y + padTop + (contentH - side) * 0.5f
                right = left + side
                bottom = top + side
            } else {
                left = x
                top = y
                right = x + w
                bottom = y + h
            }
            if (right <= left || bottom <= top) return count
            val index = count * 4
            panelValues[index] = left
            panelValues[index + 1] = top
            panelValues[index + 2] = right
            panelValues[index + 3] = bottom
            count++
            return count
        }

        fixedSource?.invoke()?.forEach { add(it, true) }
        val fixedCount = count
        panelSource?.invoke()?.forEach { add(it, false) }

        air?.setFloatUniform("glassRects", panelValues)
        air?.setIntUniform("glassCount", count)
        air?.setIntUniform("fixedCount", fixedCount)
    }
}

private class FabricTint {
    private var start = Random.nextFloat() * 360f
    private var span = nextSpan()
    private var duration = nextDuration()
    private var age = 0f
    private val hsv = floatArrayOf(start, 0.75f, 1f)

    fun update(shader: RuntimeShader, dt: Float) {
        age += dt
        if (age >= duration) {
            age -= duration
            start = (start + span + 360f) % 360f
            span = nextSpan()
            duration = nextDuration()
        }
        val fraction = age / duration
        val t = fraction * fraction * (3f - 2f * fraction)
        hsv[0] = (start + span * t + 360f) % 360f
        val rgb = Color.HSVToColor(hsv)
        shader.setFloatUniform("fabricTint", Color.red(rgb) / 255f, Color.green(rgb) / 255f, Color.blue(rgb) / 255f)
    }

    private fun nextSpan(): Float {
        val degrees = 65f + Random.nextFloat() * 85f
        return if (Random.nextBoolean()) degrees else -degrees
    }

    private fun nextDuration() = 12f + Random.nextFloat() * 8f
}
