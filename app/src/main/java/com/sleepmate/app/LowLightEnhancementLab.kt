package com.sleepmate.app

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class EnhancementDiagnostics(
    val outputMean: Float,
    val methodsApplied: List<String>
)

/**
 * The one production low-light fallback: adaptive Gamma followed by CLAHE.
 * Offline enhancement experiments live in the test source set.
 */
internal object LowLightEnhancementLab {
    fun enhanceOwnedLumaInPlace(
        width: Int,
        height: Int,
        packedPixels: ByteArray
    ): EnhancementDiagnostics {
        require(width > 0 && height > 0)
        val lumaSize = width.toLong() * height.toLong()
        require(lumaSize <= packedPixels.size.toLong())

        val length = lumaSize.toInt()
        val inputMean = mean(packedPixels, 0, length)
        adaptiveGammaInPlace(packedPixels, 0, length, inputMean)
        clahe(
            packedPixels,
            width,
            height,
            tileSize = 32,
            clipLimit = 2.0f,
            offset = 0
        )
        return EnhancementDiagnostics(
            outputMean = mean(packedPixels, 0, length),
            methodsApplied = listOf("adaptive_gamma", "clahe")
        )
    }

    internal fun adaptiveGammaInPlace(
        input: ByteArray,
        offset: Int,
        length: Int,
        inputMean: Float
    ) {
        val mean = inputMean.coerceIn(1.0f, 254.0f)
        val gamma = (ln(0.46) / ln((mean / 255.0).coerceIn(0.02, 0.98)))
            .coerceIn(0.55, 1.65)
        val lut = IntArray(256) { value ->
            (255.0 * Math.pow(value / 255.0, gamma)).roundToInt().coerceIn(0, 255)
        }
        for (index in offset until offset + length) {
            input[index] = lut[input[index].toInt() and 0xff].toByte()
        }
    }

    /** CLAHE with per-tile clipping and bilinear interpolation between tile maps. */
    internal fun clahe(
        input: ByteArray,
        width: Int,
        height: Int,
        tileSize: Int,
        clipLimit: Float,
        offset: Int = 0
    ): ByteArray {
        val tilesX = (width - 1) / tileSize + 1
        val tilesY = (height - 1) / tileSize + 1
        val maps = Array(tilesY) { Array(tilesX) { IntArray(256) } }
        val histogram = IntArray(256)

        for (ty in 0 until tilesY) {
            for (tx in 0 until tilesX) {
                val x0 = tx * tileSize
                val y0 = ty * tileSize
                val x1 = min(width, x0 + tileSize)
                val y1 = min(height, y0 + tileSize)
                histogram.fill(0)
                var count = 0
                for (y in y0 until y1) for (x in x0 until x1) {
                    histogram[input[offset + y * width + x].toInt() and 0xff]++
                    count++
                }
                val limit = max(1, (clipLimit * count / 256.0f).roundToInt())
                var excess = 0
                for (i in histogram.indices) {
                    if (histogram[i] > limit) {
                        excess += histogram[i] - limit
                        histogram[i] = limit
                    }
                }
                val each = excess / 256
                val remainder = excess % 256
                for (i in histogram.indices) histogram[i] += each + if (i < remainder) 1 else 0
                var cumulative = 0
                val map = maps[ty][tx]
                for (i in histogram.indices) {
                    cumulative += histogram[i]
                    map[i] = ((cumulative * 255L) / max(1, count)).toInt().coerceIn(0, 255)
                }
            }
        }

        for (y in 0 until height) {
            val gy = (y + 0.5f) / tileSize - 0.5f
            val ty0 = gy.toInt().coerceIn(0, tilesY - 1)
            val ty1 = min(tilesY - 1, ty0 + 1)
            val fy = (gy - ty0).coerceIn(0f, 1f)
            for (x in 0 until width) {
                val gx = (x + 0.5f) / tileSize - 0.5f
                val tx0 = gx.toInt().coerceIn(0, tilesX - 1)
                val tx1 = min(tilesX - 1, tx0 + 1)
                val fx = (gx - tx0).coerceIn(0f, 1f)
                val value = input[offset + y * width + x].toInt() and 0xff
                val top = maps[ty0][tx0][value] * (1f - fx) + maps[ty0][tx1][value] * fx
                val bottom = maps[ty1][tx0][value] * (1f - fx) + maps[ty1][tx1][value] * fx
                input[offset + y * width + x] = (top * (1f - fy) + bottom * fy)
                    .roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return input
    }

    private fun mean(pixels: ByteArray, offset: Int, length: Int): Float {
        var sum = 0.0
        for (index in offset until offset + length) sum += pixels[index].toInt() and 0xff
        return (sum / length).toFloat()
    }
}
