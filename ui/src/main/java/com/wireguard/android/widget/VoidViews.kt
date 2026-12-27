/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.wireguard.android.widget

import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.net.toUri
import com.wireguard.android.R
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

private const val RED = 0xFFFF1414.toInt()
private const val EMBER = 0xFFFF5A3C.toInt()

private fun loop(millis: Long, frame: (Float) -> Unit) = ValueAnimator.ofFloat(0f, 1f).apply {
    duration = millis
    repeatCount = ValueAnimator.INFINITE
    interpolator = LinearInterpolator()
    addUpdateListener { frame(it.animatedValue as Float) }
}

/** Card with a cut corner and a red light running along its top edge. */
class CutCardLayout(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val density = resources.displayMetrics.density
    private val shape = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = 0x66FF1919
    }
    private val seam = Paint()
    private val matrix = Matrix()
    private var phase = 0f
    private val animator = loop(3500) { phase = it; invalidate() }

    init {
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val cut = 16 * density
        shape.reset()
        shape.moveTo(0f, 0f)
        shape.lineTo(w - cut, 0f)
        shape.lineTo(w.toFloat(), cut)
        shape.lineTo(w.toFloat(), h.toFloat())
        shape.lineTo(0f, h.toFloat())
        shape.close()
        fill.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF1F0707.toInt(), 0xFF080101.toInt(), Shader.TileMode.CLAMP)
        seam.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(Color.TRANSPARENT, RED, EMBER, RED, Color.TRANSPARENT), null, Shader.TileMode.REPEAT)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(shape, fill)
        canvas.drawPath(shape, border)
        matrix.setTranslate(phase * width, 0f)
        seam.shader?.setLocalMatrix(matrix)
        canvas.drawRect(0f, 0f, width - 16 * density, 2 * density, seam)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}

/** Remaining traffic as a glowing arc inside a spinning halo. */
class UsageRingView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val oval = RectF()
    private val matrix = Matrix()
    private val track = stroke(9f, 0xFF2A0A0A.toInt())
    private val glow = stroke(17f, 0x33FF1414).apply { strokeCap = Paint.Cap.BUTT }
    private val arc = stroke(9f, RED).apply { strokeCap = Paint.Cap.BUTT }
    private val halo = stroke(2.5f, RED)
    private var angle = 0f
    private var shown = 0f
    private val spin = loop(5000) { angle = it * 360f; invalidate() }
    private var grow: ValueAnimator? = null

    private fun stroke(width: Float, tint: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width * density
        strokeCap = Paint.Cap.ROUND
        color = tint
    }

    private var target = 0f

    fun setFraction(fraction: Float) {
        if (fraction == target && shown == target) return
        target = fraction.coerceIn(0f, 1f)
        grow?.cancel()
        grow = ValueAnimator.ofFloat(shown, target).apply {
            duration = 900
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        halo.shader = SweepGradient(w / 2f, h / 2f, intArrayOf(Color.TRANSPARENT, EMBER, RED, Color.TRANSPARENT), null)
        arc.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), EMBER, 0xFFC40F0F.toInt(), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy)
        matrix.setRotate(angle, cx, cy)
        halo.shader?.setLocalMatrix(matrix)
        canvas.drawCircle(cx, cy, radius - 3 * density, halo)
        val inner = radius - 14 * density
        oval.set(cx - inner, cy - inner, cx + inner, cy + inner)
        canvas.drawCircle(cx, cy, inner, track)
        // Round ends would close a small gap and make a partly used plan look full, so the
        // ends are flat and any use at all leaves a gap that can be seen.
        val sweep = if (shown >= 1f) 360f else min(360f * shown, 352f)
        canvas.drawArc(oval, -90f, sweep, false, glow)
        canvas.drawArc(oval, -90f, sweep, false, arc)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        spin.start()
    }

    override fun onDetachedFromWindow() {
        spin.cancel()
        grow?.cancel()
        super.onDetachedFromWindow()
    }
}

/** Breathing red glow and twinkling sparks behind the tunnel list. */
class VoidBackgroundView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val glow = Paint()
    private val spark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val points = floatArrayOf(0.08f, 0.62f, 0.2f, 0.74f, 0.35f, 0.9f, 0.55f, 0.68f, 0.68f, 0.83f, 0.9f, 0.6f, 0.8f, 0.95f, 0.14f, 0.86f, 0.95f, 0.08f, 0.04f, 0.2f)
    private var phase = 0f
    private val animator = loop(5000) { phase = it; invalidate() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w > 0)
            glow.shader = RadialGradient(w / 2f, 0f, w * 0.95f, 0x66FF1414, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        glow.alpha = (190 + 65 * sin(phase * 2 * PI)).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), glow)
        for (i in 0 until points.size / 2) {
            spark.color = if (i % 3 == 0) Color.WHITE else RED
            spark.alpha = (90 + 80 * sin(phase * 2 * PI + i * 1.7)).toInt()
            canvas.drawCircle(points[i * 2] * width, points[i * 2 + 1] * height, 1.6f * density, spark)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}

/** Team credit that opens the Telegram channel. */
class TeamFooter(context: Context, attrs: AttributeSet?) : AppCompatTextView(context, attrs) {
    init {
        setOnClickListener {
            val channel = context.getString(R.string.telegram_url)
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, channel.toUri()))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(context, channel, Toast.LENGTH_LONG).show()
            }
        }
    }
}
