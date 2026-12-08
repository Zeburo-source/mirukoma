package eu.kanade.tachiyomi.ui.reader.viewer.panel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tachiyomi.decoder.ImageDecoder
import timber.log.Timber
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Coordinates hybrid panel detection (YOLO26n TFLite + adaptive gutter XY-cut heuristic)
 * with an in-memory LRU cache and concurrent request deduplication so preloaded ViewPager pages
 * have their panels ready before the user even flips to them.
 */
object PanelDetectionManager {
    private const val MAX_CACHE_ENTRIES = 80
    private const val DECODE_TARGET_MAX_SIDE = 768
    private const val HEURISTIC_MAX_SIDE = 360

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cache = LruCache<String, PagePanelResult>(MAX_CACHE_ENTRIES)
    private val inFlightMutex = Mutex()
    private val inFlight = HashMap<String, Deferred<PagePanelResult>>()

    @Volatile
    private var tfliteDetector: TflitePanelDetector? = null

    private fun getDetector(context: Context): TflitePanelDetector =
        tfliteDetector ?: synchronized(this) {
            tfliteDetector ?: TflitePanelDetector(context.applicationContext).also { tfliteDetector = it }
        }

    fun getCached(
        pageKey: String,
        direction: PanelReadingDirection,
    ): PagePanelResult? = cache.get("$pageKey|${direction.name}")

    suspend fun detectPanels(
        context: Context,
        pageKey: String,
        imageBytes: ByteArray,
        direction: PanelReadingDirection,
    ): PagePanelResult {
        val fullKey = "$pageKey|${direction.name}"
        cache.get(fullKey)?.let { return it }

        val deferred =
            inFlightMutex.withLock {
                cache.get(fullKey)?.let { return@withLock kotlinx.coroutines.CompletableDeferred(it) }
                inFlight[fullKey] ?: scope
                    .async {
                        runHybridDetection(context, imageBytes, direction).also { result ->
                            cache.put(fullKey, result)
                        }
                    }.also { job ->
                        inFlight[fullKey] = job
                    }
            }

        return try {
            deferred.await()
        } finally {
            inFlightMutex.withLock {
                if (inFlight[fullKey] === deferred) {
                    inFlight.remove(fullKey)
                }
            }
        }
    }

    private fun runHybridDetection(
        context: Context,
        imageBytes: ByteArray,
        direction: PanelReadingDirection,
    ): PagePanelResult {
        val bitmap = decodeDownsampledBitmap(imageBytes) ?: return PagePanelResult(emptyList(), usedMl = false)
        try {
            val mlOut = getDetector(context).detect(bitmap)
            val heuristicRaw = runBorderHeuristic(bitmap)

            val fusedRawPanels = fuseDetections(mlOut.panels, heuristicRaw, mlOut.available)
            val ordered =
                PanelOrderer.processAndOrder(
                    rawPanels = fusedRawPanels,
                    textBubbles = mlOut.texts,
                    direction = direction,
                )

            return PagePanelResult(
                panels = ordered,
                usedMl = mlOut.available && mlOut.panels.isNotEmpty(),
            )
        } catch (t: Throwable) {
            Timber.e(t, "Hybrid panel detection failed")
            return PagePanelResult(emptyList(), usedMl = false)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Combines YOLO26n ML panels with algorithmic gutter-cut panels:
     * - When ML finds multiple panels, use ML as primary and supplement any distinct uncovered panel found by heuristic.
     * - When ML is unavailable, empty, or only returned 1 giant whole-page box while heuristic found >= 2 clear panels
     *   separated by gutters (common on western color comics with dark/colored gutters), prefer the heuristic split.
     */
    internal fun fuseDetections(
        mlPanels: List<NormalizedRect>,
        heuristicPanels: List<NormalizedRect>,
        mlAvailable: Boolean,
    ): List<NormalizedRect> {
        if (!mlAvailable || mlPanels.isEmpty()) {
            return heuristicPanels
        }
        val mlSingleGiantBox = mlPanels.size == 1 && mlPanels[0].area >= 0.80f
        if (mlSingleGiantBox && heuristicPanels.size >= 2) {
            return heuristicPanels
        }

        if (heuristicPanels.isEmpty()) {
            return mlPanels
        }

        // Supplement ML with any clear heuristic panel (>5% page area) in an uncovered region of the page
        val combined = mlPanels.toMutableList()
        for (hPanel in heuristicPanels) {
            if (hPanel.area < 0.05f || hPanel.area >= 0.82f) continue
            val maxOverlapRatio =
                mlPanels.maxOfOrNull { ml ->
                    ml.intersectionArea(hPanel) / hPanel.area.coerceAtLeast(0.0001f)
                } ?: 0f
            if (maxOverlapRatio < 0.12f) {
                combined.add(hPanel)
            }
        }
        return combined
    }

    private fun runBorderHeuristic(source: Bitmap): List<NormalizedRect> {
        val maxDim = max(source.width, source.height)
        val working =
            if (maxDim > HEURISTIC_MAX_SIDE) {
                val scale = HEURISTIC_MAX_SIDE.toFloat() / maxDim.toFloat()
                val w = (source.width * scale).roundToInt().coerceAtLeast(32)
                val h = (source.height * scale).roundToInt().coerceAtLeast(32)
                Bitmap.createScaledBitmap(source, w, h, true)
            } else {
                source
            }

        return try {
            val w = working.width
            val h = working.height
            val pixels = IntArray(w * h)
            working.getPixels(pixels, 0, w, 0, 0, w, h)
            BorderHeuristicDetector.detect(pixels, w, h)
        } finally {
            if (working !== source) {
                working.recycle()
            }
        }
    }

    private fun decodeDownsampledBitmap(imageBytes: ByteArray): Bitmap? {
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, boundsOpts)
            if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
                var sampleSize = 1
                val maxSide = max(boundsOpts.outWidth, boundsOpts.outHeight)
                while (maxSide / (sampleSize * 2) >= DECODE_TARGET_MAX_SIDE) {
                    sampleSize *= 2
                }
                val decodeOpts =
                    BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts)?.let { return it }
            }
        } catch (_: Exception) {
        }

        // Fallback to Tachiyomi's native ImageDecoder (for JXL / AVIF / HEIF edge formats)
        return try {
            val decoder = ImageDecoder.newInstance(imageBytes.inputStream()) ?: return null
            try {
                var sampleSize = 1
                val maxSide = max(decoder.width, decoder.height)
                while (maxSide / (sampleSize * 2) >= DECODE_TARGET_MAX_SIDE) {
                    sampleSize *= 2
                }
                decoder.decode(sampleSize = sampleSize)
            } finally {
                decoder.recycle()
            }
        } catch (_: Exception) {
            null
        }
    }
}
