package eu.kanade.tachiyomi.ui.reader.viewer.panel

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.tachiyomi.util.system.dpToPx
import kotlin.math.roundToInt

/**
 * Hardware-accelerated spotlight overlay that dims neighboring comic/manga panels around
 * the currently focused panel in Guided View, tracking [SubsamplingScaleImageView] zoom/pan
 * in real time and smoothly morphing between panels on volume-key transitions.
 */
class PanelSpotlightOverlayView(
    context: Context,
    private val imageViewProvider: () -> SubsamplingScaleImageView?,
) : View(context) {
    private var isSpotlightActive = false
    var dimEnabled: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var currentNormRect: NormalizedRect? = null
    private var expectedTargetScale: Float = 0f
    private var rectAnimator: ValueAnimator? = null

    private val clipPath = Path()
    private val topLeftView = PointF()
    private val bottomRightView = PointF()
    private val spotlightScreenRect = RectF()
    private val cornerRadiusPx = 6.dpToPx.toFloat()

    private val dimPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(BASE_DIM_ALPHA, 0, 0, 0)
        }

    private val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.dpToPx.toFloat().coerceAtLeast(1.5f)
            color = Color.argb(46, 255, 255, 255)
        }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setSpotlight(
        panelRect: NormalizedRect,
        targetScale: Float,
        animated: Boolean,
        durationMs: Long = DEFAULT_ANIM_DURATION_MS,
    ) {
        rectAnimator?.cancel()
        isSpotlightActive = true
        expectedTargetScale = targetScale

        val startRect = currentNormRect
        if (!animated || startRect == null || durationMs <= 16L) {
            currentNormRect = panelRect
            invalidate()
            return
        }

        rectAnimator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    currentNormRect =
                        NormalizedRect(
                            left = lerp(startRect.left, panelRect.left, t),
                            top = lerp(startRect.top, panelRect.top, t),
                            right = lerp(startRect.right, panelRect.right, t),
                            bottom = lerp(startRect.bottom, panelRect.bottom, t),
                        )
                    invalidate()
                }
                start()
            }
    }

    fun clearSpotlight() {
        rectAnimator?.cancel()
        rectAnimator = null
        isSpotlightActive = false
        currentNormRect = null
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        rectAnimator?.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isSpotlightActive || !dimEnabled) return

        val rect = currentNormRect ?: return
        // Full-page splash illustrations / covers don't need surrounding dim bars.
        if (rect.area >= FULL_PAGE_AREA_THRESHOLD) return

        val ssiv = imageViewProvider() ?: return
        if (!ssiv.isReady || ssiv.sWidth <= 0 || ssiv.sHeight <= 0) return

        // Smoothly fade out the dim mask if the user manually pinches/double-taps out to inspect the full page.
        val zoomFade =
            if (expectedTargetScale > ssiv.minScale * 1.04f) {
                val floorScale = ssiv.minScale * 1.01f
                val fadeTop = (expectedTargetScale * 0.88f).coerceAtLeast(floorScale + 0.01f)
                ((ssiv.scale - floorScale) / (fadeTop - floorScale)).coerceIn(0f, 1f)
            } else {
                1f
            }
        val effectiveAlpha = (BASE_DIM_ALPHA * zoomFade).roundToInt()
        if (effectiveAlpha <= 3) return

        // Expand cutout by 1% so the panel's own ink frame stays crisp and un-dimmed.
        val padded = rect.expand(dx = 0.010f, dy = 0.008f)
        val sx0 = padded.left * ssiv.sWidth
        val sy0 = padded.top * ssiv.sHeight
        val sx1 = padded.right * ssiv.sWidth
        val sy1 = padded.bottom * ssiv.sHeight

        val tl = ssiv.sourceToViewCoord(sx0, sy0, topLeftView) ?: return
        val br = ssiv.sourceToViewCoord(sx1, sy1, bottomRightView) ?: return

        spotlightScreenRect.set(
            tl.x.coerceIn(-cornerRadiusPx, width + cornerRadiusPx),
            tl.y.coerceIn(-cornerRadiusPx, height + cornerRadiusPx),
            br.x.coerceIn(-cornerRadiusPx, width + cornerRadiusPx),
            br.y.coerceIn(-cornerRadiusPx, height + cornerRadiusPx),
        )
        if (spotlightScreenRect.width() <= 2f || spotlightScreenRect.height() <= 2f) return

        clipPath.rewind()
        clipPath.fillType = Path.FillType.EVEN_ODD
        clipPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        clipPath.addRoundRect(spotlightScreenRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)

        dimPaint.alpha = effectiveAlpha
        canvas.drawPath(clipPath, dimPaint)

        borderPaint.alpha = (46 * zoomFade).roundToInt()
        canvas.drawRoundRect(spotlightScreenRect, cornerRadiusPx, cornerRadiusPx, borderPaint)
    }

    private fun lerp(
        a: Float,
        b: Float,
        t: Float,
    ): Float = a + (b - a) * t

    companion object {
        private const val BASE_DIM_ALPHA = 150
        private const val FULL_PAGE_AREA_THRESHOLD = 0.88f
        const val DEFAULT_ANIM_DURATION_MS = 260L
    }
}
