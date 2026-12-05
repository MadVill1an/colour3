package com.colouring.pagemaker.processing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.colouring.pagemaker.model.AppSettings
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic, offline computer-vision line-art generator tailored for children's A4 colouring pages.
 * - Preserves exact real-world photographic proportions (no cartoon/comic distortion).
 * - Never hallucinates or adds text that wasn't in the original photo.
 * - Outputs pure black (#000000) outlines on pure white (#FFFFFF) at 300 DPI A4 resolution:
 *     - Portrait A4:  2480 x 3508 px
 *     - Landscape A4: 3508 x 2480 px
 */
object LineArtConverter {

    const val A4_SHORT_PX = 2480
    const val A4_LONG_PX = 3508

    fun detectIsLandscape(context: Context, uri: Uri): Boolean {
        val orientation = readExifOrientation(context, uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return false
        val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        val finalW = if (swapped) rawH else rawW
        val finalH = if (swapped) rawW else rawH
        return finalW > finalH
    }

    fun decodeOrientedBitmap(context: Context, uri: Uri, targetMaxSide: Int = 2000): Bitmap? {
        val orientation = readExifOrientation(context, uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        val maxDim = max(bounds.outWidth, bounds.outHeight)
        while (maxDim / (sampleSize * 2) >= targetMaxSide) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }

        return if (!matrix.isIdentity) {
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (rotated != decoded) decoded.recycle()
            rotated
        } else {
            decoded
        }
    }

    fun convertToA4ColouringPage(
        context: Context,
        uri: Uri,
        settings: AppSettings
    ): Bitmap? {
        val source = decodeOrientedBitmap(context, uri, targetMaxSide = 2000) ?: return null
        val isLandscape = source.width > source.height

        // Work at half of 300 DPI A4 (1240 x 1754 or 1754 x 1240) for fast, crisp contour extraction
        val workW = if (isLandscape) A4_LONG_PX / 2 else A4_SHORT_PX / 2
        val workH = if (isLandscape) A4_SHORT_PX / 2 else A4_LONG_PX / 2

        val workBitmap = Bitmap.createBitmap(workW, workH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(workBitmap)
        canvas.drawColor(Color.WHITE)

        val margin = if (settings.includePrintMargin) 44f else 0f
        val availW = workW - margin * 2f
        val availH = workH - margin * 2f

        val srcW = source.width.toFloat()
        val srcH = source.height.toFloat()
        val scale = if (settings.includePrintMargin) {
            min(availW / srcW, availH / srcH)
        } else {
            max(availW / srcW, availH / srcH)
        }

        val drawW = srcW * scale
        val drawH = srcH * scale
        val left = (workW - drawW) / 2f
        val top = (workH - drawH) / 2f
        val destRect = RectF(left, top, left + drawW, top + drawH)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, null, destRect, paint)
        source.recycle()

        val pixels = IntArray(workW * workH)
        workBitmap.getPixels(pixels, 0, workW, 0, 0, workW, workH)

        // 1. Convert to perceptual luminance
        val lum = FloatArray(workW * workH)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            lum[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        // 2. Two-pass edge-preserving bilateral filter to simplify background textures (grass, fur, skin pores)
        //    while keeping real photographic object edges sharp and undistorted.
        val smooth1 = separableBilateral(lum, workW, workH, radius = 4, rangeSigma = 26f)
        val smooth2 = separableBilateral(smooth1, workW, workH, radius = 4, rangeSigma = 22f)

        // 3. Multi-scale Difference-of-Gaussians (DoG) + Sobel gradient fusion
        val blurSmall = separableGaussian(smooth2, workW, workH, radius = 1)
        val blurLarge = separableGaussian(smooth2, workW, workH, radius = 5)

        val binary = ByteArray(workW * workH)
        val padLeft = max(1, left.toInt() + 2)
        val padTop = max(1, top.toInt() + 2)
        val padRight = min(workW - 2, (left + drawW).toInt() - 2)
        val padBottom = min(workH - 2, (top + drawH).toInt() - 2)

        for (y in padTop..padBottom) {
            val rowOffset = y * workW
            val prevRow = (y - 1) * workW
            val nextRow = (y + 1) * workW
            for (x in padLeft..padRight) {
                val idx = rowOffset + x
                val dog = (blurLarge[idx] - blurSmall[idx]) * 2.4f

                val gx = -smooth2[prevRow + x - 1] + smooth2[prevRow + x + 1] -
                    2f * smooth2[rowOffset + x - 1] + 2f * smooth2[rowOffset + x + 1] -
                    smooth2[nextRow + x - 1] + smooth2[nextRow + x + 1]
                val gy = -smooth2[prevRow + x - 1] - 2f * smooth2[prevRow + x] - smooth2[prevRow + x + 1] +
                    smooth2[nextRow + x - 1] + 2f * smooth2[nextRow + x] + smooth2[nextRow + x + 1]
                val grad = hypot(gx, gy) * 0.18f

                val strength = max(dog, grad)
                if (strength > 15.5f) {
                    binary[idx] = 1
                }
            }
        }

        // 4. Despeckle tiny isolated noise dots (< 20 connected pixels) for a clean colouring page
        despeckle(binary, workW, workH, minSize = 20)

        // 5. Morphological disc dilation for bold, child-friendly outlines
        val dilated = dilateDisc(binary, workW, workH, radius = settings.boldness.radiusPx)

        // Write pure black & white back to workBitmap
        for (i in pixels.indices) {
            pixels[i] = if (dilated[i].toInt() == 1) Color.BLACK else Color.WHITE
        }
        workBitmap.setPixels(pixels, 0, workW, 0, 0, workW, workH)

        // 6. Upscale to full 300 DPI A4 (2480 x 3508 or 3508 x 2480) + smooth sub-pixel threshold
        val a4W = if (isLandscape) A4_LONG_PX else A4_SHORT_PX
        val a4H = if (isLandscape) A4_SHORT_PX else A4_LONG_PX
        val a4Bitmap = Bitmap.createScaledBitmap(workBitmap, a4W, a4H, true)
        workBitmap.recycle()

        val a4Pixels = IntArray(a4W * a4H)
        a4Bitmap.getPixels(a4Pixels, 0, a4W, 0, 0, a4W, a4H)
        for (i in a4Pixels.indices) {
            val luma = a4Pixels[i] and 0xFF
            a4Pixels[i] = if (luma < 165) Color.BLACK else Color.WHITE
        }
        a4Bitmap.setPixels(a4Pixels, 0, a4W, 0, 0, a4W, a4H)

        return a4Bitmap
    }

    private fun readExifOrientation(context: Context, uri: Uri): Int {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun separableBilateral(
        src: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        rangeSigma: Float
    ): FloatArray {
        val temp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        val invTwoSigmaSq = -0.5f / (rangeSigma * rangeSigma)

        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val centerVal = src[row + x]
                var sum = 0f
                var weightSum = 0f
                val xMin = max(0, x - radius)
                val xMax = min(w - 1, x + radius)
                for (nx in xMin..xMax) {
                    val v = src[row + nx]
                    val diff = v - centerVal
                    val wRange = kotlin.math.exp(diff * diff * invTwoSigmaSq)
                    sum += v * wRange
                    weightSum += wRange
                }
                temp[row + x] = sum / weightSum
            }
        }

        // Vertical pass
        for (y in 0 until h) {
            val row = y * w
            val yMin = max(0, y - radius)
            val yMax = min(h - 1, y + radius)
            for (x in 0 until w) {
                val centerVal = temp[row + x]
                var sum = 0f
                var weightSum = 0f
                for (ny in yMin..yMax) {
                    val v = temp[ny * w + x]
                    val diff = v - centerVal
                    val wRange = kotlin.math.exp(diff * diff * invTwoSigmaSq)
                    sum += v * wRange
                    weightSum += wRange
                }
                dst[row + x] = sum / weightSum
            }
        }
        return dst
    }

    private fun separableGaussian(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val temp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        val kernelSize = radius * 2 + 1
        val kernel = FloatArray(kernelSize)
        val sigma = max(0.8f, radius / 2.0f)
        var kSum = 0f
        for (i in -radius..radius) {
            val v = kotlin.math.exp(-(i * i) / (2f * sigma * sigma))
            kernel[i + radius] = v
            kSum += v
        }
        for (i in kernel.indices) kernel[i] /= kSum

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var acc = 0f
                for (k in -radius..radius) {
                    val nx = (x + k).coerceIn(0, w - 1)
                    acc += src[row + nx] * kernel[k + radius]
                }
                temp[row + x] = acc
            }
        }

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var acc = 0f
                for (k in -radius..radius) {
                    val ny = (y + k).coerceIn(0, h - 1)
                    acc += temp[ny * w + x] * kernel[k + radius]
                }
                dst[row + x] = acc
            }
        }
        return dst
    }

    private fun despeckle(binary: ByteArray, w: Int, h: Int, minSize: Int) {
        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val component = IntArray(minSize + 4)

        for (i in binary.indices) {
            if (binary[i].toInt() == 1 && !visited[i]) {
                var head = 0
                var tail = 0
                queue[tail++] = i
                visited[i] = true
                var compCount = 0

                while (head < tail) {
                    val curr = queue[head++]
                    if (compCount < component.size) {
                        component[compCount] = curr
                    }
                    compCount++

                    val cx = curr % w
                    val cy = curr / w
                    for (dy in -1..1) {
                        val ny = cy + dy
                        if (ny < 0 || ny >= h) continue
                        for (dx in -1..1) {
                            val nx = cx + dx
                            if (nx < 0 || nx >= w) continue
                            val nIdx = ny * w + nx
                            if (binary[nIdx].toInt() == 1 && !visited[nIdx]) {
                                visited[nIdx] = true
                                queue[tail++] = nIdx
                            }
                        }
                    }
                }

                if (compCount < minSize) {
                    for (k in 0 until compCount) {
                        binary[component[k]] = 0
                    }
                }
            }
        }
    }

    private fun dilateDisc(binary: ByteArray, w: Int, h: Int, radius: Int): ByteArray {
        if (radius <= 0) return binary
        val out = ByteArray(w * h)
        val rSq = radius * radius
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (binary[row + x].toInt() == 1) {
                    val yMin = max(0, y - radius)
                    val yMax = min(h - 1, y + radius)
                    val xMin = max(0, x - radius)
                    val xMax = min(w - 1, x + radius)
                    for (ny in yMin..yMax) {
                        val dy = ny - y
                        val nRow = ny * w
                        for (nx in xMin..xMax) {
                            val dx = nx - x
                            if (dx * dx + dy * dy <= rSq) {
                                out[nRow + nx] = 1
                            }
                        }
                    }
                }
            }
        }
        return out
    }
}
