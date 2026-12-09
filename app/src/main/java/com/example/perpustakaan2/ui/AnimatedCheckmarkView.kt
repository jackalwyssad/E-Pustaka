package com.example.perpustakaan2.ui

import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import com.example.perpustakaan2.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class AnimatedCheckmarkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val successColor = ContextCompat.getColor(context, R.color.success)
    private val successSoftColor = ContextCompat.getColor(context, R.color.success_container)
    private val goldColor = ContextCompat.getColor(context, R.color.gold_accent)

    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = successSoftColor
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = successColor
    }

    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = successColor
    }

    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val fullCheckPath = Path()
    private val partialCheckPath = Path()
    private val pathMeasure = PathMeasure()

    private var circleScale = 0f
    private var checkProgress = 0f
    private var rippleProgress = 0f
    private var sparkleProgress = 0f
    private var animatorSet: AnimatorSet? = null

    private val dotAngles = floatArrayOf(-75f, -25f, 20f, 70f, 125f, 165f, 215f, 255f)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = min(w, h).toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val r = size * 0.31f

        checkPaint.strokeWidth = size * 0.068f
        ringPaint.strokeWidth = size * 0.022f

        fullCheckPath.reset()
        fullCheckPath.moveTo(cx - r * 0.44f, cy + r * 0.02f)
        fullCheckPath.lineTo(cx - r * 0.12f, cy + r * 0.34f)
        fullCheckPath.lineTo(cx + r * 0.48f, cy - r * 0.30f)
        pathMeasure.setPath(fullCheckPath, false)
    }

    fun play() {
        animatorSet?.cancel()
        circleScale = 0f
        checkProgress = 0f
        rippleProgress = 0f
        sparkleProgress = 0f
        invalidate()

        val circleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380L
            interpolator = OvershootInterpolator(1.65f)
            addUpdateListener {
                circleScale = it.animatedValue as Float
                invalidate()
            }
        }

        val rippleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700L
            startDelay = 120L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                rippleProgress = it.animatedValue as Float
                invalidate()
            }
        }

        val checkAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380L
            startDelay = 240L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                checkProgress = it.animatedValue as Float
                invalidate()
            }
        }

        val sparkleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620L
            startDelay = 340L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                sparkleProgress = it.animatedValue as Float
                invalidate()
            }
        }

        animatorSet = AnimatorSet().apply {
            playTogether(circleAnim, rippleAnim, checkAnim, sparkleAnim)
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val baseRadius = size * 0.31f

        // Expanding soft pulse halo
        if (rippleProgress > 0f && rippleProgress < 1f) {
            val haloRadius = baseRadius * (1.0f + 0.52f * rippleProgress)
            ripplePaint.alpha = ((1f - rippleProgress) * 190).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, haloRadius, ripplePaint)

            val ringRadius = baseRadius * (1.02f + 0.42f * rippleProgress)
            ringPaint.alpha = ((1f - rippleProgress) * 130).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, ringRadius, ringPaint)
        }

        // Subtle celebratory gold & green accent dots bursting outward
        if (sparkleProgress > 0f && sparkleProgress < 1f) {
            val alpha = ((1f - sparkleProgress) * 235).toInt().coerceIn(0, 255)
            val dist = baseRadius * (1.12f + 0.48f * sparkleProgress)
            val dotRadius = size * 0.025f * (1f - 0.35f * sparkleProgress)
            dotAngles.forEachIndexed { idx, angleDeg ->
                val rad = Math.toRadians(angleDeg.toDouble())
                val dx = cx + (cos(rad) * dist).toFloat()
                val dy = cy + (sin(rad) * dist).toFloat()
                dotPaint.color = if (idx % 2 == 0) goldColor else successColor
                dotPaint.alpha = alpha
                canvas.drawCircle(dx, dy, dotRadius, dotPaint)
            }
        }

        // Solid green badge circle with overshoot pop
        if (circleScale > 0f) {
            val softBacking = baseRadius * 1.18f * circleScale.coerceAtMost(1.06f)
            ripplePaint.alpha = 210
            canvas.drawCircle(cx, cy, softBacking, ripplePaint)
            canvas.drawCircle(cx, cy, baseRadius * circleScale, circlePaint)
        }

        // Smoothly drawn crisp checkmark stroke
        if (checkProgress > 0f) {
            partialCheckPath.reset()
            val length = pathMeasure.length
            pathMeasure.getSegment(0f, length * checkProgress, partialCheckPath, true)
            canvas.drawPath(partialCheckPath, checkPaint)
        }
    }

    override fun onDetachedFromWindow() {
        animatorSet?.cancel()
        animatorSet = null
        super.onDetachedFromWindow()
    }
}
