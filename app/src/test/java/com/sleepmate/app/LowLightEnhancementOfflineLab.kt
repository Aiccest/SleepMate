package com.sleepmate.app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class GrayFrame(
    val frameId: Long,
    val width: Int,
    val height: Int,
    val pixels: ByteArray
) {
    init {
        require(width > 0 && height > 0)
        require(width.toLong() * height.toLong() == pixels.size.toLong())
    }

    fun deepCopy(): GrayFrame = copy(pixels = pixels.copyOf())
}

internal enum class IlluminationCorrection {
    ADAPTIVE_GAMMA
}

internal data class LowLightEnhancementConfig(
    val illuminationCorrection: IlluminationCorrection = IlluminationCorrection.ADAPTIVE_GAMMA,
    val enableClahe: Boolean = true,
    val enableBilateral: Boolean = false,
    val enableTemporalDenoise: Boolean = false,
    val claheTileSize: Int = 32,
    val claheClipLimit: Float = 2.0f,
    val bilateralRadius: Int = 2,
    val bilateralSpatialSigma: Float = 2.0f,
    val bilateralRangeSigma: Float = 18.0f,
    val temporalMaxMeanDifference: Float = 14.0f,
    val temporalBlend: Float = 0.20f
)

internal data class LowLightOfflineDiagnostics(
    val inputMean: Float,
    val outputMean: Float,
    val inputStdDev: Float,
    val outputStdDev: Float,
    val methodsApplied: List<String>,
    val temporalUsed: Boolean,
    val temporalMeanDifference: Float?,
    val processingNanos: Long
)

internal data class LowLightEnhancementResult(
    val frame: GrayFrame,
    val diagnostics: LowLightOfflineDiagnostics
)

internal object LowLightEnhancementOfflineLab {
    fun enhance(
        input: GrayFrame,
        config: LowLightEnhancementConfig = LowLightEnhancementConfig(),
        previousEnhancedFrame: GrayFrame? = null
    ): LowLightEnhancementResult {
        val started = System.nanoTime()
        val inputStats = statistics(input.pixels)
        val working = input.pixels.copyOf()
        val methods = mutableListOf<String>()

        when (config.illuminationCorrection) {
            IlluminationCorrection.ADAPTIVE_GAMMA -> {
                LowLightEnhancementLab.adaptiveGammaInPlace(
                    working, 0, working.size, inputStats.first
                )
                methods += "adaptive_gamma"
            }
        }

        if (config.enableClahe) {
            LowLightEnhancementLab.clahe(
                working,
                input.width,
                input.height,
                config.claheTileSize.coerceIn(8, 128),
                config.claheClipLimit.coerceIn(1.0f, 4.0f)
            )
            methods += "clahe"
        }

        var output = working
        if (config.enableBilateral) {
            output = bilateralFilter(
                output,
                input.width,
                input.height,
                config.bilateralRadius.coerceIn(1, 3),
                config.bilateralSpatialSigma.coerceAtLeast(0.5f),
                config.bilateralRangeSigma.coerceAtLeast(1.0f)
            )
            methods += "bilateral"
        }

        var temporalUsed = false
        var temporalDifference: Float? = null
        if (config.enableTemporalDenoise && previousEnhancedFrame != null &&
            previousEnhancedFrame.width == input.width &&
            previousEnhancedFrame.height == input.height &&
            previousEnhancedFrame.frameId < input.frameId
        ) {
            val temporal = alignAndDenoise(
                output,
                previousEnhancedFrame.pixels,
                input.width,
                input.height,
                config.temporalMaxMeanDifference.coerceIn(1.0f, 40.0f),
                config.temporalBlend.coerceIn(0.0f, 0.30f)
            )
            temporalDifference = temporal.meanDifference
            if (temporal.accepted) {
                output = temporal.pixels
                temporalUsed = true
                methods += "temporal_denoise_translation_aligned"
            }
        }

        val outputStats = statistics(output)
        return LowLightEnhancementResult(
            GrayFrame(input.frameId, input.width, input.height, output),
            LowLightOfflineDiagnostics(
                inputMean = inputStats.first,
                outputMean = outputStats.first,
                inputStdDev = inputStats.second,
                outputStdDev = outputStats.second,
                methodsApplied = methods,
                temporalUsed = temporalUsed,
                temporalMeanDifference = temporalDifference,
                processingNanos = System.nanoTime() - started
            )
        )
    }

    private data class TemporalResult(
        val pixels: ByteArray,
        val accepted: Boolean,
        val meanDifference: Float
    )

    private fun bilateralFilter(
        input: ByteArray,
        width: Int,
        height: Int,
        radius: Int,
        spatialSigma: Float,
        rangeSigma: Float
    ): ByteArray {
        val output = ByteArray(input.size)
        val spatialDenominator = 2f * spatialSigma * spatialSigma
        val rangeDenominator = 2f * rangeSigma * rangeSigma
        for (y in 0 until height) for (x in 0 until width) {
            val center = input[y * width + x].toInt() and 0xff
            var weighted = 0f
            var weights = 0f
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val sx = (x + dx).coerceIn(0, width - 1)
                val sy = (y + dy).coerceIn(0, height - 1)
                val neighbor = input[sy * width + sx].toInt() and 0xff
                val spatial = exp(-(dx * dx + dy * dy) / spatialDenominator)
                val difference = (neighbor - center).toFloat()
                val range = exp(-(difference * difference) / rangeDenominator)
                val weight = spatial * range
                weighted += neighbor * weight
                weights += weight
            }
            output[y * width + x] = (weighted / weights.coerceAtLeast(1e-6f))
                .roundToInt().coerceIn(0, 255).toByte()
        }
        return output
    }

    private fun alignAndDenoise(
        current: ByteArray,
        previous: ByteArray,
        width: Int,
        height: Int,
        maxMeanDifference: Float,
        blend: Float
    ): TemporalResult {
        if (blend <= 0f || width < 8 || height < 8) {
            return TemporalResult(current, false, Float.POSITIVE_INFINITY)
        }
        var bestDx = 0
        var bestDy = 0
        var bestError = Float.POSITIVE_INFINITY
        val stepX = max(1, width / 32)
        val stepY = max(1, height / 32)
        for (dy in -2..2) for (dx in -2..2) {
            var total = 0L
            var samples = 0
            for (y in 2 until height - 2 step stepY) for (x in 2 until width - 2 step stepX) {
                val px = x + dx
                val py = y + dy
                if (px !in 0 until width || py !in 0 until height) continue
                total += abs(
                    (current[y * width + x].toInt() and 0xff) -
                        (previous[py * width + px].toInt() and 0xff)
                )
                samples++
            }
            val error = if (samples == 0) Float.POSITIVE_INFINITY else total.toFloat() / samples
            if (error < bestError) {
                bestError = error
                bestDx = dx
                bestDy = dy
            }
        }
        if (bestError > maxMeanDifference) return TemporalResult(current, false, bestError)
        val output = current.copyOf()
        for (y in 2 until height - 2) for (x in 2 until width - 2) {
            val px = x + bestDx
            val py = y + bestDy
            val index = y * width + x
            val old = previous[py * width + px].toInt() and 0xff
            val now = current[index].toInt() and 0xff
            output[index] = (now * (1f - blend) + old * blend).roundToInt()
                .coerceIn(0, 255).toByte()
        }
        return TemporalResult(output, true, bestError)
    }

    private fun statistics(pixels: ByteArray): Pair<Float, Float> {
        if (pixels.isEmpty()) return 0f to 0f
        var sum = 0.0
        for (pixel in pixels) sum += pixel.toInt() and 0xff
        val mean = sum / pixels.size
        var variance = 0.0
        for (pixel in pixels) {
            val delta = (pixel.toInt() and 0xff) - mean
            variance += delta * delta
        }
        return mean.toFloat() to sqrt(variance / pixels.size).toFloat()
    }
}
