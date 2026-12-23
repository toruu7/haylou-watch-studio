package com.yingsheng.hayloufun.hr.dials

/**
 * Pure-JVM 6-point safety validator for Haylou Watch 4S (LS25 / 466x466 AMOLED) .bin watchfaces.
 *
 * Every watchface — whether bundled from presets, compiled on-phone from a photo, or imported
 * from storage — MUST pass this validator before it is staged to DialBridgeProvider.
 *
 * This guarantees that truncated, oversized, corrupt, or non-Watch-4S binaries can NEVER reach
 * Haylou Fun or the Watch 4S flash memory.
 */
object WatchfaceValidator {

    const val WATCH_W = 466
    const val WATCH_H = 466
    const val PREV_W = 280
    const val PREV_H = 280
    const val DIGIT_W = 46
    const val DIGIT_H = 71
    const val MIN_WATCH_BIN_BYTES = 10_240
    const val MAX_WATCH_BIN_BYTES = 960_000
    const val HEADER_SIMPLE_SIZE = 0x98

    data class ValidationResult(
        val valid: Boolean,
        val sizeBytes: Int,
        val flashSectors: Int,
        val numElements: Int,
        val previewOffset: Int,
        val reason: String
    )

    fun validate(data: ByteArray): ValidationResult {
        val size = data.size
        val sectors = (size + 4095) / 4096

        if (size < MIN_WATCH_BIN_BYTES) {
            return fail(size, sectors, 0, 0, "File too small ($size B < $MIN_WATCH_BIN_BYTES B)")
        }
        if (size > MAX_WATCH_BIN_BYTES) {
            return fail(size, sectors, 0, 0, "Exceeds Watch 4S 960 KB flash ceiling ($size B)")
        }
        if (size % 4 != 0) {
            return fail(size, sectors, 0, 0, "File size ($size B) is not 4-byte aligned")
        }

        val numElems = u16(data, 0)
        val unk = u16(data, 2)
        val prevOff = u32(data, 4)
        val prevW = u16(data, 8)
        val prevH = u16(data, 10)

        if (numElems < 2 || numElems > 64) {
            return fail(size, sectors, numElems, prevOff, "Invalid element count: $numElems")
        }
        if (unk != 0xFFFF) {
            return fail(size, sectors, numElems, prevOff, "Invalid header magic 0x${unk.toString(16)} (expected 0xFFFF)")
        }
        if (prevW != PREV_W || prevH != PREV_H) {
            return fail(size, sectors, numElems, prevOff, "Invalid preview dimensions ${prevW}x${prevH} (expected 280x280)")
        }
        val section1Off = u16(data, 12)
        val section2Off = u16(data, 14)
        if (prevOff < 0x40 || prevOff > size - prevH * 4) {
            return fail(size, sectors, numElems, prevOff, "Preview offset $prevOff out of bounds for $size B file")
        }
        if (section1Off != 0 && section1Off != 0x0010) {
            return fail(size, sectors, numElems, prevOff, "Invalid section1 offset 0x${section1Off.toString(16)}")
        }
        if (section2Off < 0x0010 || section2Off >= prevOff || (section1Off != 0 && section2Off <= section1Off)) {
            return fail(size, sectors, numElems, prevOff, "Invalid section2 offset 0x${section2Off.toString(16)}")
        }

        // Verify EVERY SINGLE ROW of the 280x280 preview RLE blob decodes to exactly 280 pixels
        val prevErr = verifyRleBlob(data, prevOff, PREV_W, PREV_H, "preview")
        if (prevErr != null) {
            return fail(size, sectors, numElems, prevOff, prevErr)
        }

        // Every other image: digit tables and all layout elements, whatever the design uses
        val layoutErr = verifyLayout(data, section1Off, section2Off, prevOff)
        if (layoutErr != null) {
            return fail(size, sectors, numElems, prevOff, layoutErr)
        }

        // For standard 2-element custom watchfaces (our on-phone compiler & pure-image dials),
        // also verify the 466x466 background and all 10 digit blobs (46x71) in full!
        if (numElems == 2 && u16(data, 12) == 0x0010 && u16(data, 14) == 0x0065 && size > HEADER_SIMPLE_SIZE) {
            val bgOff = u32(data, 0x6B)
            val bgW = u16(data, 0x6F)
            val bgH = u16(data, 0x71)
            if (bgW != WATCH_W || bgH != WATCH_H) {
                return fail(size, sectors, numElems, prevOff, "Background size ${bgW}x${bgH} != 466x466")
            }
            val bgErr = verifyRleBlob(data, bgOff, WATCH_W, WATCH_H, "background")
            if (bgErr != null) {
                return fail(size, sectors, numElems, prevOff, bgErr)
            }
            for (d in 0 until 10) {
                val entryOff = 0x13 + d * 8
                val digOff = u32(data, entryOff)
                val digW = u16(data, entryOff + 4)
                val digH = u16(data, entryOff + 6)
                if (digW != DIGIT_W || digH != DIGIT_H) {
                    return fail(size, sectors, numElems, prevOff, "Digit[$d] size ${digW}x${digH} != 46x71")
                }
                val digErr = verifyRleBlob(data, digOff, DIGIT_W, DIGIT_H, "digit[$d]")
                if (digErr != null) {
                    return fail(size, sectors, numElems, prevOff, digErr)
                }
            }
        }

        // For 4-digit-table Fluid Number watchfaces (section2Off == 0x015E, header == 0x190),
        // also deep-verify the 466x466 background and all 40 quadrant digit blobs in full!
        if (numElems == 2 && section1Off == 0x0010 && section2Off == 0x015E && size > 0x190) {
            val bgOff = u32(data, 0x164)
            val bgW = u16(data, 0x168)
            val bgH = u16(data, 0x16A)
            if (bgW != WATCH_W || bgH != WATCH_H) {
                return fail(size, sectors, numElems, prevOff, "Fluid BG size ${bgW}x${bgH} != 466x466")
            }
            val bgErr = verifyRleBlob(data, bgOff, WATCH_W, WATCH_H, "fluid_bg")
            if (bgErr != null) {
                return fail(size, sectors, numElems, prevOff, bgErr)
            }
            for (q in 0 until 4) {
                val tblOff = 0x10 + q * 83
                if (data[tblOff] != 0x01.toByte() || data[tblOff + 1] != 0x01.toByte() || (data[tblOff + 2].toInt() and 0xFF) != q) {
                    return fail(size, sectors, numElems, prevOff, "Fluid DT#$q header malformed")
                }
                for (d in 0 until 10) {
                    val entryOff = tblOff + 3 + d * 8
                    val digOff = u32(data, entryOff)
                    val digW = u16(data, entryOff + 4)
                    val digH = u16(data, entryOff + 6)
                    if (digW <= 0 || digH <= 0 || digW > WATCH_W || digH > WATCH_H) {
                        return fail(size, sectors, numElems, prevOff, "Fluid DT#$q[$d] invalid size ${digW}x${digH}")
                    }
                    val digErr = verifyRleBlob(data, digOff, digW, digH, "fluid_dt${q}[$d]")
                    if (digErr != null) {
                        return fail(size, sectors, numElems, prevOff, digErr)
                    }
                }
            }
        }

        return ValidationResult(
            valid = true,
            sizeBytes = size,
            flashSectors = sectors,
            numElements = numElems,
            previewOffset = prevOff,
            reason = "Valid Watch 4S binary (${size / 1024} KB · $sectors sectors)"
        )
    }

    /** Fixed-size layout opcodes: op -> (size, first image reference, image count). */
    private val FIXED_ELEMENTS = mapOf(
        0x00 to Triple(14, 6, 1), 0x02 to Triple(34, 26, 1), 0x05 to Triple(19, 6, 1),
        0x06 to Triple(26, 0, 0), 0x07 to Triple(26, 0, 0), 0x08 to Triple(42, 32, 1),
        0x09 to Triple(17, 0, 0), 0x0A to Triple(19, 7, 1), 0x0D to Triple(12, 0, 0),
        0x0E to Triple(198, 6, 24), 0x0F to Triple(12, 0, 0), 0x11 to Triple(27, 11, 2),
        0x14 to Triple(23, 7, 2), 0x15 to Triple(8, 0, 0), 0x18 to Triple(12, 0, 0),
        0x1C to Triple(32, 8, 3), 0x1D to Triple(3, 0, 0), 0x1F to Triple(22, 6, 2),
        0x23 to Triple(10, 2, 1), 0x25 to Triple(26, 0, 0)
    )

    /** Digit table index bytes inside an element (which digit images it draws with). */
    private fun digitRefs(op: Int, count: Int): IntRange = when (op) {
        0x02 -> 2..5
        0x06, 0x07, 0x08, 0x09, 0x15, 0x1C, 0x25 -> 2..2
        0x0D, 0x0F, 0x18 -> 2..3
        0x10 -> 3 until 3 + count
        else -> IntRange.EMPTY
    }

    /** Walks the digit tables and layout stream and checks every image they point to. */
    private fun verifyLayout(data: ByteArray, tablesOff: Int, layoutOff: Int, prevOff: Int): String? {
        val checked = HashSet<Triple<Int, Int, Int>>()
        fun image(label: String, off: Int, w: Int, h: Int): String? {
            if (off == 0 || w == 0 || h == 0 || !checked.add(Triple(off, w, h))) return null
            if (w > WATCH_W || h > WATCH_H) return "$label invalid size ${w}x$h"
            return verifyRleBlob(data, off, w, h, label)
        }

        var tables = 0
        if (tablesOff != 0) {
            var t = tablesOff
            if (u16(data, t) == 0x0200) t += 8 // animation descriptor 00 02 00 00 00 02 01 00
            while (t + 2 <= layoutOff && u16(data, t) != 0) {
                if (u16(data, t) != 0x0101 || t + 83 > layoutOff) return "Malformed digit table at $t"
                for (d in 0 until 10) {
                    val e = t + 3 + d * 8
                    image("digit table $tables digit $d", u32(data, e), u16(data, e + 4), u16(data, e + 6))
                        ?.let { return it }
                }
                tables++
                t += 83
            }
        }

        var p = layoutOff
        var index = 0
        while (p + 2 <= prevOff) {
            if (u16(data, p) == 0) return null
            if (data[p].toInt() != 0x01) return "Malformed layout at $p"
            val op = data[p + 1].toInt() and 0xFF
            val b2 = data[p + 2].toInt() and 0xFF
            val b3 = data[p + 3].toInt() and 0xFF
            val (len, at, count) = when (op) {
                0x04 -> (if (b2 == 0x02) 14 else 7).let { Triple(7 + it * 8, 7, it) }
                0x10 -> Triple(3 + b2 * 5, 0, 0)
                0x12, 0x1A -> Triple(8 + b3 * 8, 8, b3)
                0x1B -> Triple(7 + b2 * 8, 7, b2)
                0x2E -> Triple(15 + b3 * 4, 15, b3)
                else -> FIXED_ELEMENTS[op] ?: return "Unknown layout opcode 0x${op.toString(16)} at $p"
            }
            if (p + len > prevOff) return "Layout element at $p runs past the layout"
            index++
            for (i in 0 until count) {
                val label = "element $index image ${i + 1}"
                val err = if (op == 0x2E) {
                    image(label, u32(data, p + 15 + i * 4), u16(data, p + 11), u16(data, p + 13))
                } else {
                    val e = p + at + i * 8
                    image(label, u32(data, e), u16(data, e + 4), u16(data, e + 6))
                }
                if (err != null) return err
            }
            for (i in digitRefs(op, b2)) {
                val table = data[p + i].toInt() and 0xFF
                if (table >= tables && table != 0xFF) return "element $index uses missing digit table $table"
            }
            p += len
        }
        return "Layout has no end marker"
    }

    /**
     * Decodes a Watch 4S ARGB565-RLE blob row-by-row to verify every row's offset, length,
     * and exact pixel count. Never allocates a pixel buffer.
     */
    fun verifyRleBlob(data: ByteArray, blobStart: Int, width: Int, height: Int, label: String): String? {
        if (blobStart < 0 || blobStart > data.size - height * 4) {
            return "$label row table out of bounds at $blobStart"
        }
        val rowTableBytes = height * 4
        for (y in 0 until height) {
            val entry = u32(data, blobStart + y * 4)
            val rowOff = entry and 0x1FFFFF
            val rowLen = entry ushr 21
            if (rowOff < rowTableBytes || rowLen <= 0) {
                return "$label row $y invalid header (off=$rowOff, len=$rowLen)"
            }
            val absStart = blobStart + rowOff
            val absEnd = absStart + rowLen
            if (absEnd > data.size) {
                return "$label row $y extends past EOF ($absEnd > ${data.size})"
            }
            var pos = absStart
            var pixels = 0
            while (pos < absEnd) {
                val hdr = data[pos++].toInt() and 0xFF
                if ((hdr and 0x80) != 0) {
                    val runLen = hdr and 0x7F
                    if (runLen == 0 || pos + 3 > absEnd) {
                        return "$label row $y truncated repeat run at offset ${pos - absStart}"
                    }
                    pos += 3
                    pixels += runLen
                } else {
                    val litLen = hdr
                    val need = litLen * 3
                    if (litLen == 0 || pos + need > absEnd) {
                        return "$label row $y truncated literal run at offset ${pos - absStart}"
                    }
                    pos += need
                    pixels += litLen
                }
            }
            if (pixels != width) {
                return "$label row $y decoded $pixels px (expected $width)"
            }
        }
        return null
    }

    private fun fail(size: Int, sectors: Int, elems: Int, prevOff: Int, reason: String) =
        ValidationResult(false, size, sectors, elems, prevOff, reason)

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
}
