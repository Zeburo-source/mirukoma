package eu.kanade.tachiyomi.ui.reader.viewer.panel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.tensorflow.lite.Interpreter
import timber.log.Timber
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * On-device YOLO26-nano TFLite/LiteRT detector for manga & comic panels (class 0)
 * and speech bubbles (class 1). Runs completely offline in ~100ms on mobile CPUs.
 */
class TflitePanelDetector(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val lock = Any()

    private var interpreter: Interpreter? = null
    private var loadAttempted = false

    private val letterboxBitmap: Bitmap by lazy {
        Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
    }
    private val letterboxCanvas: Canvas by lazy { Canvas(letterboxBitmap) }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixelBuffer = IntArray(INPUT_SIZE * INPUT_SIZE)
    private val inputByteBuffer: ByteBuffer by lazy {
        ByteBuffer
            .allocateDirect(4 * INPUT_SIZE * INPUT_SIZE * 3)
            .order(ByteOrder.nativeOrder())
    }
    private val outputBuffer = Array(1) { Array(MAX_DETECTIONS) { FloatArray(6) } }

    data class MlDetectionOutput(
        val panels: List<NormalizedRect>,
        val texts: List<NormalizedRect>,
        val available: Boolean,
    )

    fun detect(bitmap: Bitmap): MlDetectionOutput =
        synchronized(lock) {
            val tflite = getOrInitInterpreter() ?: return MlDetectionOutput(emptyList(), emptyList(), available = false)
            val srcW = bitmap.width
            val srcH = bitmap.height
            if (srcW <= 0 || srcH <= 0) {
                return MlDetectionOutput(emptyList(), emptyList(), available = true)
            }

            try {
                val scale = min(INPUT_SIZE.toFloat() / srcW.toFloat(), INPUT_SIZE.toFloat() / srcH.toFloat())
                val scaledW = (srcW * scale).roundToInt().coerceIn(1, INPUT_SIZE)
                val scaledH = (srcH * scale).roundToInt().coerceIn(1, INPUT_SIZE)
                val padX = (INPUT_SIZE - scaledW) * 0.5f
                val padY = (INPUT_SIZE - scaledH) * 0.5f

                letterboxCanvas.drawColor(LETTERBOX_COLOR)
                val dstRect = RectF(padX, padY, padX + scaledW, padY + scaledH)
                letterboxCanvas.drawBitmap(bitmap, null, dstRect, bitmapPaint)

                letterboxBitmap.getPixels(pixelBuffer, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
                inputByteBuffer.rewind()
                val floatBuf = inputByteBuffer.asFloatBuffer()
                for (px in pixelBuffer) {
                    floatBuf.put(((px shr 16) and 0xFF) * INV_255)
                    floatBuf.put(((px shr 8) and 0xFF) * INV_255)
                    floatBuf.put((px and 0xFF) * INV_255)
                }

                for (i in 0 until MAX_DETECTIONS) {
                    outputBuffer[0][i].fill(0f)
                }

                tflite.run(inputByteBuffer, outputBuffer)

                val detections = outputBuffer[0]
                var maxCoord = 0f
                for (row in detections) {
                    if (row[4] >= 0.20f) {
                        maxCoord = max(maxCoord, max(max(row[0], row[1]), max(row[2], row[3])))
                    }
                }
                val pixelFactor = if (maxCoord > 2.0f) 1f else INPUT_SIZE.toFloat()

                val panels = mutableListOf<NormalizedRect>()
                val texts = mutableListOf<NormalizedRect>()

                for (row in detections) {
                    val score = row[4]
                    if (score < PANEL_CONFIDENCE_THRESHOLD) continue

                    val cls = row[5].roundToInt()
                    val x1 = ((row[0] * pixelFactor - padX) / scaledW.toFloat()).coerceIn(0f, 1f)
                    val y1 = ((row[1] * pixelFactor - padY) / scaledH.toFloat()).coerceIn(0f, 1f)
                    val x2 = ((row[2] * pixelFactor - padX) / scaledW.toFloat()).coerceIn(0f, 1f)
                    val y2 = ((row[3] * pixelFactor - padY) / scaledH.toFloat()).coerceIn(0f, 1f)
                    if (x2 <= x1 || y2 <= y1) continue

                    val rect = NormalizedRect(x1, y1, x2, y2)
                    when (cls) {
                        CLASS_PANEL -> panels.add(rect)
                        CLASS_TEXT -> if (score >= TEXT_CONFIDENCE_THRESHOLD) texts.add(rect)
                    }
                }

                MlDetectionOutput(panels = panels, texts = texts, available = true)
            } catch (t: Throwable) {
                Timber.e(t, "TFLite panel inference failed, falling back to heuristic")
                MlDetectionOutput(emptyList(), emptyList(), available = false)
            }
        }

    private fun getOrInitInterpreter(): Interpreter? {
        if (loadAttempted) return interpreter
        loadAttempted = true
        return try {
            val modelBuffer = loadModelBuffer()
            val options =
                Interpreter.Options().apply {
                    setNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
                }
            Interpreter(modelBuffer, options).also { interpreter = it }
        } catch (t: Throwable) {
            Timber.e(t, "Unable to initialize LiteRT interpreter for $MODEL_ASSET_NAME")
            null
        }
    }

    private fun loadModelBuffer(): ByteBuffer =
        try {
            appContext.assets.openFd(MODEL_ASSET_NAME).use { afd ->
                FileInputStream(afd.fileDescriptor).channel.use { channel ->
                    channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                }
            }
        } catch (_: Exception) {
            val bytes = appContext.assets.open(MODEL_ASSET_NAME).use { it.readBytes() }
            ByteBuffer
                .allocateDirect(bytes.size)
                .order(ByteOrder.nativeOrder())
                .apply {
                    put(bytes)
                    rewind()
                }
        }

    companion object {
        private const val MODEL_ASSET_NAME = "manga_panel_detector_int8.tflite"
        private const val INPUT_SIZE = 640
        private const val MAX_DETECTIONS = 300
        private const val CLASS_PANEL = 0
        private const val CLASS_TEXT = 1
        private const val PANEL_CONFIDENCE_THRESHOLD = 0.25f
        private const val TEXT_CONFIDENCE_THRESHOLD = 0.30f
        private const val INV_255 = 1f / 255f
        private val LETTERBOX_COLOR = Color.rgb(114, 114, 114)
    }
}
