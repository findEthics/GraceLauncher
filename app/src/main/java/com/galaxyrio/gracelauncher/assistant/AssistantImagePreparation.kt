package com.galaxyrio.gracelauncher.assistant

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.nio.ByteBuffer
import kotlin.math.sqrt

internal object AssistantImagePreparation {
    const val MAX_ENCODED_BYTES = 20 * 1024 * 1024
    const val MAX_SOURCE_DIMENSION = 32_768
    const val MAX_SOURCE_PIXELS = 100_000_000L
    const val MAX_OUTPUT_DIMENSION = 2_048
    const val MAX_OUTPUT_PIXELS = 1_048_576L
    const val MAX_TGA_BYTES = 3_145_746

    private const val TGA_HEADER_BYTES = 18
    private val supportedMimeTypes = setOf("image/jpeg", "image/png", "image/webp")

    internal fun encodedImageToTga(encoded: ByteArray): ByteArray {
        requireEncodedSize(encoded.size)
        // ImageDecoder applies embedded orientation and decodeBitmap yields one still frame.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(encoded))) { decoder, info, _ ->
            if (!supportsMimeType(info.mimeType)) invalidImage()
            val size = info.size
            requireSourceDimensions(size.width, size.height)
            val (width, height) = outputSize(size.width, size.height)
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
            decoder.setTargetSize(width, height)
        }
        return try {
            bitmapToTga(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    /** Shared by image decoding and locally rendered PDF pages; the caller retains [bitmap]. */
    internal fun bitmapToTga(bitmap: Bitmap): ByteArray {
        if (bitmap.isRecycled) invalidImage()
        val (width, height) = outputSize(bitmap.width, bitmap.height)
        val bounded = if (width == bitmap.width && height == bitmap.height) bitmap
            else Bitmap.createScaledBitmap(bitmap, width, height, true)
        return try {
            val pixels = IntArray(width * height)
            bounded.getPixels(pixels, 0, width, 0, 0, width, height)
            encodeTga(width, height, pixels)
        } finally {
            if (bounded !== bitmap) bounded.recycle()
        }
    }

    internal fun supportsMimeType(mimeType: String?) = mimeType in supportedMimeTypes

    internal fun requireEncodedSize(size: Int) {
        if (size !in 1..MAX_ENCODED_BYTES) invalidImage()
    }

    internal fun requireSourceDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || width > MAX_SOURCE_DIMENSION || height > MAX_SOURCE_DIMENSION ||
            width.toLong() * height > MAX_SOURCE_PIXELS
        ) invalidImage()
    }

    internal fun outputSize(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) invalidImage()
        val pixels = width.toLong() * height
        var scale = minOf(1.0, MAX_OUTPUT_DIMENSION.toDouble() / maxOf(width, height))
        if (pixels > MAX_OUTPUT_PIXELS) scale = minOf(scale, sqrt(MAX_OUTPUT_PIXELS.toDouble() / pixels))
        var outputWidth = (width * scale).toInt().coerceAtLeast(1)
        var outputHeight = (height * scale).toInt().coerceAtLeast(1)
        while (outputWidth > MAX_OUTPUT_DIMENSION || outputHeight > MAX_OUTPUT_DIMENSION ||
            outputWidth.toLong() * outputHeight > MAX_OUTPUT_PIXELS
        ) {
            if (outputWidth >= outputHeight && outputWidth > 1) outputWidth-- else outputHeight--
        }
        return outputWidth to outputHeight
    }

    internal fun tgaByteCount(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0 || width > MAX_OUTPUT_DIMENSION || height > MAX_OUTPUT_DIMENSION) invalidImage()
        val pixels = width.toLong() * height
        val bytes = TGA_HEADER_BYTES + pixels * 3
        if (pixels > MAX_OUTPUT_PIXELS || bytes > MAX_TGA_BYTES) invalidImage()
        return bytes.toInt()
    }

    internal fun encodeTga(width: Int, height: Int, pixels: IntArray, orientation: Int = 1): ByteArray {
        val byteCount = tgaByteCount(width, height)
        if (pixels.size.toLong() != width.toLong() * height) invalidImage()

        val normalizedOrientation = orientation.takeIf { it in 1..8 } ?: 1
        val rotated = normalizedOrientation >= 5
        val outputWidth = if (rotated) height else width
        val outputHeight = if (rotated) width else height
        val tga = ByteArray(byteCount)
        tga[2] = 2 // uncompressed true-color
        tga[12] = outputWidth.toByte()
        tga[13] = (outputWidth ushr 8).toByte()
        tga[14] = outputHeight.toByte()
        tga[15] = (outputHeight ushr 8).toByte()
        tga[16] = 24
        tga[17] = 0x20 // top-left origin

        for (y in 0 until height) for (x in 0 until width) {
            var targetX = x
            var targetY = y
            when (normalizedOrientation) {
                2 -> targetX = width - 1 - x
                3 -> { targetX = width - 1 - x; targetY = height - 1 - y }
                4 -> targetY = height - 1 - y
                5 -> { targetX = y; targetY = x }
                6 -> { targetX = height - 1 - y; targetY = x }
                7 -> { targetX = height - 1 - y; targetY = width - 1 - x }
                8 -> { targetX = y; targetY = width - 1 - x }
            }
            val pixel = pixels[y * width + x]
            val alpha = pixel ushr 24
            val offset = TGA_HEADER_BYTES + (targetY * outputWidth + targetX) * 3
            // TGA is 24-bit, so preserve transparent artwork against a white matte.
            tga[offset] = matteWhite(pixel and 0xFF, alpha).toByte()
            tga[offset + 1] = matteWhite((pixel ushr 8) and 0xFF, alpha).toByte()
            tga[offset + 2] = matteWhite((pixel ushr 16) and 0xFF, alpha).toByte()
        }
        return tga
    }

    private fun matteWhite(channel: Int, alpha: Int) = (channel * alpha + 255 * (255 - alpha) + 127) / 255

    private fun invalidImage(): Nothing = throw IllegalArgumentException("Unsupported or invalid image")
}
