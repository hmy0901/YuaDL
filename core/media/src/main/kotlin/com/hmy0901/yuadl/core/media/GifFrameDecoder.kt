package com.hmy0901.yuadl.core.media

import java.io.File
import java.util.Arrays

data class DecodedGifFrame(
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
    val delayMs: Int,
    val startTimeMs: Long
)

data class DecodedGifSequence(
    val width: Int,
    val height: Int,
    val loopCount: Int,
    val totalDurationMs: Long,
    val frames: List<DecodedGifFrame>
) {
    /**
     * Picks the decoded GIF frame active at [timeMs], looping cleanly if [timeMs] exceeds [totalDurationMs].
     */
    fun frameAtTimeMs(timeMs: Long): DecodedGifFrame {
        if (frames.size <= 1 || totalDurationMs <= 0L) return frames.first()
        val wrapped = ((timeMs % totalDurationMs) + totalDurationMs) % totalDurationMs
        // Binary search by startTimeMs
        var lo = 0
        var hi = frames.lastIndex
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (frames[mid].startTimeMs <= wrapped) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return frames[ans]
    }
}

/**
 * Self-contained pure-Kotlin GIF87a/GIF89a multi-frame decoder (LZW, local/global color tables,
 * transparency, interlace, disposal methods 0..3, per-frame delays, NETSCAPE2.0 loop count).
 * Zero Android framework dependency — works identically in JVM unit tests and Android slideshow synthesis.
 */
object GifFrameDecoder {

    private const val MAX_DECODABLE_GIF_PIXELS_PER_FRAME = 4096 * 4096
    private const val MAX_DECODABLE_FRAMES = 600

    fun decodeFile(file: File, maxFrames: Int = MAX_DECODABLE_FRAMES): DecodedGifSequence? {
        if (!file.exists() || !file.isFile || file.length() > 32L * 1024L * 1024L) return null
        return decodeBytes(file.readBytes(), maxFrames)
    }

    fun decodeBytes(data: ByteArray, maxFrames: Int = MAX_DECODABLE_FRAMES): DecodedGifSequence? {
        if (data.size < 14) return null
        val header = String(data, 0, 6, Charsets.ISO_8859_1)
        if (header != "GIF87a" && header != "GIF89a") return null

        val width = u16le(data, 6)
        val height = u16le(data, 8)
        if (width <= 0 || height <= 0 || width.toLong() * height.toLong() > MAX_DECODABLE_GIF_PIXELS_PER_FRAME) {
            return null
        }

        var pos = 10
        val lsdPacked = u8(data, pos++)
        val bgColorIdx = u8(data, pos++)
        pos++ // pixel aspect ratio

        val hasGct = (lsdPacked and 0x80) != 0
        val gctCount = 1 shl ((lsdPacked and 0x07) + 1)
        val gct = if (hasGct && pos + gctCount * 3 <= data.size) {
            readColorTable(data, pos, gctCount).also { pos += gctCount * 3 }
        } else null

        val canvas = IntArray(width * height) { 0xFF000000.toInt() }
        var previousCanvas = canvas.copyOf()
        val frames = mutableListOf<DecodedGifFrame>()

        var loopCount = 0
        var delayMs = 100
        var disposal = 0
        var hasTrans = false
        var transIdx = -1
        var elapsedMs = 0L

        while (pos < data.size && frames.size < maxFrames) {
            when (u8(data, pos++)) {
                0x3B -> break // Trailer
                0x21 -> { // Extension
                    if (pos >= data.size) break
                    val label = u8(data, pos++)
                    if (label == 0xF9 && pos + 5 <= data.size) {
                        val bSize = u8(data, pos++)
                        if (bSize == 4 && pos + 4 <= data.size) {
                            val gcePacked = u8(data, pos)
                            disposal = (gcePacked shr 2) and 0x07
                            hasTrans = (gcePacked and 0x01) != 0
                            val rawCs = u16le(data, pos + 1)
                            delayMs = if (rawCs <= 1) 100 else rawCs * 10
                            transIdx = u8(data, pos + 3)
                            pos += 4
                            if (pos < data.size && u8(data, pos) == 0) pos++
                        } else {
                            pos += bSize
                            pos = skipSubBlocks(data, pos)
                        }
                    } else if (label == 0xFF && pos + 12 <= data.size) {
                        val appSize = u8(data, pos++)
                        if (appSize == 11 && pos + 11 <= data.size) {
                            val appId = String(data, pos, 11, Charsets.ISO_8859_1)
                            pos += 11
                            if (appId == "NETSCAPE2.0" || appId == "ANIMEXTS1.0") {
                                if (pos + 4 <= data.size && u8(data, pos) >= 3 && u8(data, pos + 1) == 1) {
                                    loopCount = u16le(data, pos + 2)
                                }
                            }
                        } else {
                            pos += appSize
                        }
                        pos = skipSubBlocks(data, pos)
                    } else {
                        pos = skipSubBlocks(data, pos)
                    }
                }
                0x2C -> { // Image descriptor
                    if (pos + 9 > data.size) break
                    val ix = u16le(data, pos)
                    val iy = u16le(data, pos + 2)
                    val iw = u16le(data, pos + 4)
                    val ih = u16le(data, pos + 6)
                    val imgPacked = u8(data, pos + 8)
                    pos += 9

                    val hasLct = (imgPacked and 0x80) != 0
                    val interlaced = (imgPacked and 0x40) != 0
                    val lctCount = 1 shl ((imgPacked and 0x07) + 1)
                    val activeTable = if (hasLct && pos + lctCount * 3 <= data.size) {
                        readColorTable(data, pos, lctCount).also { pos += lctCount * 3 }
                    } else {
                        gct
                    } ?: break

                    if (pos >= data.size) break
                    val minCodeSize = u8(data, pos++)
                    val (lzwData, nextPos) = readSubBlocks(data, pos)
                    pos = nextPos

                    if (disposal == 3) {
                        previousCanvas = canvas.copyOf()
                    }

                    val indices = decodeLzw(lzwData, minCodeSize, iw * ih)
                    var srcRow = 0
                    val passStarts = if (interlaced) intArrayOf(0, 4, 2, 1) else intArrayOf(0)
                    val passSteps = if (interlaced) intArrayOf(8, 8, 4, 2) else intArrayOf(1)

                    for (p in passStarts.indices) {
                        var y = passStarts[p]
                        while (y < ih && srcRow < ih) {
                            val dstY = iy + y
                            if (dstY in 0 until height) {
                                val dstRowOff = dstY * width
                                val srcRowOff = srcRow * iw
                                for (x in 0 until iw) {
                                    val dstX = ix + x
                                    if (dstX !in 0 until width) continue
                                    val colorIdx = indices[srcRowOff + x].toInt() and 0xFF
                                    if (hasTrans && colorIdx == transIdx) continue
                                    if (colorIdx < activeTable.size) {
                                        canvas[dstRowOff + dstX] = activeTable[colorIdx]
                                    }
                                }
                            }
                            srcRow++
                            y += passSteps[p]
                        }
                    }

                    frames += DecodedGifFrame(
                        width = width,
                        height = height,
                        argbPixels = canvas.copyOf(),
                        delayMs = delayMs,
                        startTimeMs = elapsedMs
                    )
                    elapsedMs += delayMs.toLong()

                    // Apply post-frame disposal
                    when (disposal) {
                        2 -> {
                            val fill = if (hasTrans) 0xFF000000.toInt() else (gct?.getOrNull(bgColorIdx) ?: 0xFF000000.toInt())
                            for (y in iy until minOf(height, iy + ih)) {
                                val rowOff = y * width
                                for (x in ix until minOf(width, ix + iw)) {
                                    canvas[rowOff + x] = fill
                                }
                            }
                        }
                        3 -> System.arraycopy(previousCanvas, 0, canvas, 0, canvas.size)
                    }

                    // Reset per-frame GCE state
                    disposal = 0
                    hasTrans = false
                    transIdx = -1
                    delayMs = 100
                }
                else -> break
            }
        }

        if (frames.isEmpty()) return null
        return DecodedGifSequence(
            width = width,
            height = height,
            loopCount = loopCount,
            totalDurationMs = elapsedMs,
            frames = frames
        )
    }

    private fun readColorTable(data: ByteArray, offset: Int, count: Int): IntArray {
        val table = IntArray(count)
        var p = offset
        for (i in 0 until count) {
            val r = u8(data, p++)
            val g = u8(data, p++)
            val b = u8(data, p++)
            table[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return table
    }

    private fun skipSubBlocks(data: ByteArray, start: Int): Int {
        var pos = start
        while (pos < data.size) {
            val len = u8(data, pos++)
            if (len == 0) break
            pos += len
        }
        return pos.coerceAtMost(data.size)
    }

    private fun readSubBlocks(data: ByteArray, start: Int): Pair<ByteArray, Int> {
        var pos = start
        var total = 0
        var scan = start
        while (scan < data.size) {
            val len = u8(data, scan++)
            if (len == 0) break
            val safe = minOf(len, data.size - scan)
            total += safe
            scan += safe
        }
        val out = ByteArray(total)
        var outPos = 0
        while (pos < data.size) {
            val len = u8(data, pos++)
            if (len == 0) break
            val safe = minOf(len, data.size - pos)
            System.arraycopy(data, pos, out, outPos, safe)
            outPos += safe
            pos += safe
        }
        return out to pos.coerceAtMost(data.size)
    }

    private fun decodeLzw(stream: ByteArray, minCodeSize: Int, pixelCount: Int): ByteArray {
        val out = ByteArray(pixelCount)
        if (minCodeSize < 2 || minCodeSize > 11 || pixelCount <= 0) return out
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        var codeSize = minCodeSize + 1
        var codeMask = (1 shl codeSize) - 1
        var available = eoiCode + 1

        val prefix = IntArray(4096)
        val suffix = ByteArray(4096)
        val pixelStack = ByteArray(4097)
        for (i in 0 until clearCode) {
            prefix[i] = 0
            suffix[i] = i.toByte()
        }

        var bitBuf = 0
        var bitsInBuf = 0
        var bytePos = 0
        var outPos = 0
        var oldCode = -1
        var firstChar = 0
        var stackTop = 0

        while (outPos < pixelCount) {
            if (stackTop == 0) {
                while (bitsInBuf < codeSize && bytePos < stream.size) {
                    bitBuf = bitBuf or ((stream[bytePos++].toInt() and 0xFF) shl bitsInBuf)
                    bitsInBuf += 8
                }
                if (bitsInBuf < codeSize) break
                val code = bitBuf and codeMask
                bitBuf = bitBuf ushr codeSize
                bitsInBuf -= codeSize

                if (code == clearCode) {
                    codeSize = minCodeSize + 1
                    codeMask = (1 shl codeSize) - 1
                    available = eoiCode + 1
                    oldCode = -1
                    continue
                }
                if (code == eoiCode) break
                if (oldCode == -1) {
                    if (code >= clearCode) break
                    pixelStack[stackTop++] = suffix[code]
                    oldCode = code
                    firstChar = code
                    continue
                }

                var inCode = code
                var cur = code
                if (cur >= available) {
                    if (cur > available) break
                    pixelStack[stackTop++] = firstChar.toByte()
                    cur = oldCode
                }
                while (cur >= clearCode) {
                    if (stackTop >= pixelStack.size) break
                    pixelStack[stackTop++] = suffix[cur]
                    cur = prefix[cur]
                }
                firstChar = suffix[cur].toInt() and 0xFF
                if (stackTop < pixelStack.size) {
                    pixelStack[stackTop++] = firstChar.toByte()
                }

                if (available < 4096) {
                    prefix[available] = oldCode
                    suffix[available] = firstChar.toByte()
                    available++
                    if ((available and codeMask) == 0 && available < 4096) {
                        codeSize++
                        codeMask = (1 shl codeSize) - 1
                    }
                }
                oldCode = inCode
            }
            out[outPos++] = pixelStack[--stackTop]
        }
        return out
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun u16le(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
}
