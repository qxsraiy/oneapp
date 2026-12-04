package com.oneapp.widget.icon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** 纯 Kotlin ICO 解析：支持内嵌 PNG 和传统 DIB（1/4/8/24/32bpp） */
object IcoDecoder {

    fun isIco(bytes: ByteArray): Boolean {
        if (bytes.size < 6) return false
        return bytes[0] == 0.toByte() && bytes[1] == 0.toByte() &&
            (bytes[2] == 1.toByte() || bytes[2] == 2.toByte()) && bytes[3] == 0.toByte()
    }

    fun decodeLargest(bytes: ByteArray): Bitmap? {
        if (!isIco(bytes)) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(4)
        val count = buf.short.toInt() and 0xFFFF
        if (count == 0 || bytes.size < 6 + count * 16) return null

        data class Entry(val w: Int, val h: Int, val size: Int, val offset: Int)
        val entries = (0 until count).map {
            val rawW = buf.get().toInt() and 0xFF
            val rawH = buf.get().toInt() and 0xFF
            buf.get(); buf.get()
            buf.short; buf.short
            val size = buf.int
            val offset = buf.int
            Entry(if (rawW == 0) 256 else rawW, if (rawH == 0) 256 else rawH, size, offset)
        }.filter { it.offset >= 6 && it.size > 0 && it.offset + it.size <= bytes.size }

        for (entry in entries.sortedByDescending { it.w * it.h }) {
            if (isPng(bytes, entry.offset, entry.size)) {
                BitmapFactory.decodeByteArray(bytes, entry.offset, entry.size)?.let { return it }
            }
            decodeDib(bytes, entry.offset, entry.size)?.let { return it }
        }
        return null
    }

    private fun isPng(bytes: ByteArray, offset: Int, size: Int): Boolean {
        if (size < 8) return false
        return bytes[offset] == 0x89.toByte() && bytes[offset + 1] == 0x50.toByte() &&
            bytes[offset + 2] == 0x4E.toByte() && bytes[offset + 3] == 0x47.toByte()
    }

    private fun decodeDib(bytes: ByteArray, offset: Int, size: Int): Bitmap? {
        if (size < 40) return null
        val buf = ByteBuffer.wrap(bytes, offset, size).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = buf.int
        if (headerSize < 40) return null
        val width = buf.int
        val totalHeight = buf.int
        val planes = buf.short.toInt() and 0xFFFF
        val bpp = buf.short.toInt() and 0xFFFF
        val compression = buf.int
        buf.position(offset + 32)
        val colorsUsed = buf.int
        if (width <= 0 || totalHeight == 0 || planes != 1 || (compression != 0 && compression != 3)) return null
        val height = abs(totalHeight) / 2
        if (height <= 0) return null
        val topDown = totalHeight < 0
        val paletteCount = if (bpp <= 8) (if (colorsUsed > 0) colorsUsed else (1 shl bpp)) else 0
        val paletteOffset = offset + headerSize
        if (paletteOffset + paletteCount * 4 > offset + size) return null
        val palette = IntArray(paletteCount)
        for (i in 0 until paletteCount) {
            val p = paletteOffset + i * 4
            val b = bytes[p].toInt() and 0xFF
            val g = bytes[p + 1].toInt() and 0xFF
            val r = bytes[p + 2].toInt() and 0xFF
            palette[i] = Color.argb(255, r, g, b)
        }
        val xorOffset = paletteOffset + paletteCount * 4
        val xorRowStride = ((width * bpp + 31) / 32) * 4
        val andOffset = xorOffset + xorRowStride * height
        val andRowStride = ((width + 31) / 32) * 4
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val y = if (topDown) row else (height - 1 - row)
            val rowStart = xorOffset + row * xorRowStride
            if (rowStart + xorRowStride > offset + size) return null
            for (x in 0 until width) {
                var argb = when (bpp) {
                    32 -> {
                        val p = rowStart + x * 4
                        Color.argb(
                            bytes[p + 3].toInt() and 0xFF,
                            bytes[p + 2].toInt() and 0xFF,
                            bytes[p + 1].toInt() and 0xFF,
                            bytes[p].toInt() and 0xFF
                        )
                    }
                    24 -> {
                        val p = rowStart + x * 3
                        Color.argb(255, bytes[p + 2].toInt() and 0xFF, bytes[p + 1].toInt() and 0xFF, bytes[p].toInt() and 0xFF)
                    }
                    8 -> { val idx = bytes[rowStart + x].toInt() and 0xFF; if (idx < palette.size) palette[idx] else Color.TRANSPARENT }
                    4 -> {
                        val bVal = bytes[rowStart + x / 2].toInt() and 0xFF
                        val idx = if (x % 2 == 0) (bVal ushr 4) else (bVal and 0x0F)
                        if (idx < palette.size) palette[idx] else Color.TRANSPARENT
                    }
                    1 -> {
                        val bVal = bytes[rowStart + x / 8].toInt() and 0xFF
                        val idx = (bVal ushr (7 - (x % 8))) and 1
                        if (idx < palette.size) palette[idx] else Color.TRANSPARENT
                    }
                    else -> return null
                }
                if (bpp != 32 && andOffset + (row + 1) * andRowStride <= offset + size) {
                    val andByte = bytes[andOffset + row * andRowStride + x / 8].toInt() and 0xFF
                    if (((andByte ushr (7 - (x % 8))) and 1) == 1) argb = Color.TRANSPARENT
                }
                pixels[y * width + x] = argb
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
