package com.souleven.nothingos.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class FabricWake(width: Int, height: Int, density: Float) {
    private val shortSide = minOf(width, height).toFloat()
    private val radius = minOf(112f * density, shortSide * 0.32f)
    private val cellSize = radius / 10f
    private val columns = (ceil(width / cellSize).toInt() + 1).coerceIn(2, 160)
    private val rows = (ceil(height / cellSize).toInt() + 1).coerceIn(2, 160)
    private val stepX = width.toFloat() / (columns - 1)
    private val stepY = height.toFloat() / (rows - 1)
    private val localLimit = minOf(22.4f * density, shortSide * 0.07f)
    private val vx = FloatArray(columns * rows)
    private val vy = FloatArray(vx.size)
    private val pixels = IntArray(vx.size)
    private val bitmap = Bitmap.createBitmap(columns, rows, Bitmap.Config.ARGB_8888)
    private var moving = false
    private var dirty = true

    fun drag(x0: Float, y0: Float, x1: Float, y1: Float) {
        val dx = x1 - x0
        val dy = y1 - y0
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared == 0f) return
        val count = ceil(sqrt(lengthSquared) / (radius * 0.24f)).toInt().coerceAtLeast(1)
        for (sample in 0 until count) {
            val t = (sample + 0.5f) / count
            deposit(x0 + t * dx, y0 + t * dy, dx / count, dy / count)
        }
        moving = true
        dirty = true
    }

    private fun deposit(x: Float, y: Float, dx: Float, dy: Float) {
        val left = ceil((x - radius) / stepX).toInt().coerceAtLeast(0)
        val right = floor((x + radius) / stepX).toInt().coerceAtMost(columns - 1)
        val top = ceil((y - radius) / stepY).toInt().coerceAtLeast(0)
        val bottom = floor((y + radius) / stepY).toInt().coerceAtMost(rows - 1)
        for (row in top..bottom) {
            for (column in left..right) {
                val rx = column * stepX - x
                val ry = row * stepY - y
                val t = (rx * rx + ry * ry) / (radius * radius)
                if (t >= 1f) continue
                val w = 1f - t
                val gain = 0.62f * w * w * w * (1f + 2f * t)
                val i = row * columns + column
                vx[i] += dx * gain
                vy[i] += dy * gain
            }
        }
    }

    fun clear() {
        if (!moving) return
        vx.fill(0f)
        vy.fill(0f)
        moving = false
        dirty = true
    }

    fun update(shader: RuntimeShader, dt: Float) {
        if (!moving && !dirty) return
        val decay = exp(-3.6f * dt)
        var peak = 0f
        for (i in vx.indices) {
            vx[i] *= decay
            vy[i] *= decay
            peak = maxOf(peak, kotlin.math.abs(vx[i]), kotlin.math.abs(vy[i]))
        }
        if (peak < 0.12f) clear()
        for (i in pixels.indices) {
            val scale = 127f / sqrt(localLimit * localLimit + vx[i] * vx[i] + vy[i] * vy[i])
            val red = 128 + (vx[i] * scale).roundToInt()
            val green = 128 + (vy[i] * scale).roundToInt()
            pixels[i] = (0xFF shl 24) or (red shl 16) or (green shl 8)
        }
        bitmap.setPixels(pixels, 0, columns, 0, 0, columns, rows)
        val map = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        map.setFilterMode(BitmapShader.FILTER_MODE_NEAREST)
        shader.setInputBuffer("wakeMap", map)
        shader.setFloatUniform("wakeGrid", (columns - 1).toFloat(), (rows - 1).toFloat())
        shader.setFloatUniform("wakeLimit", if (moving) localLimit else 0f)
        dirty = false
    }

}
