/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.oracle.graal.python.builtins.modules.json;

import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

import com.oracle.truffle.api.strings.InternalByteArray;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.strings.TruffleString.CompactionLevel;
import com.oracle.truffle.api.strings.TruffleString.Encoding;

/** Direct access to the characters of a string. */
abstract class JSONText {

    /** Multiplying a character with this repeats it in each byte. */
    static final long ONES = 0x0101010101010101L;
    static final long HIGH_BITS = 0x8080808080808080L;

    // A native image only inlines small methods ahead of time. The accessors of PythonUtils are too
    // large, and so is any method around them, which makes each access in a loop a call. These
    // handles are expanded in place and check the bounds, but only if the loops use them directly.
    // All supported platforms are little-endian.
    static final VarHandle LONG_AT = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    static final VarHandle INT_AT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    static final VarHandle CHAR_AT = MethodHandles.byteArrayViewVarHandle(char[].class, ByteOrder.LITTLE_ENDIAN);

    /** The character at index i is stored in 2^stride bytes at offset + (i << stride). */
    byte[] text;
    int offset;
    int stride;
    int length;

    /** Uses the characters of the given string, without copying them unless they are native. */
    final void setText(TruffleString string) {
        CompactionLevel level = string.getStringCompactionLevelUncached(TS_ENCODING);
        // The characters are already stored like this, so nothing gets converted.
        Encoding encoding = switch (level) {
            case S1 -> Encoding.ISO_8859_1;
            case S2 -> Encoding.UTF_16;
            case S4 -> TS_ENCODING;
        };
        InternalByteArray array = string.switchEncodingUncached(encoding).getInternalByteArrayUncached(encoding);
        text = array.getArray();
        offset = array.getOffset();
        stride = level.ordinal();
        length = array.getLength() >> stride;
    }

    final int charAt(int index) {
        if (stride == 0) {
            return text[offset + index] & 0xFF;
        }
        return wideCharAt(index);
    }

    final int wideCharAt(int index) {
        int byteIndex = offset + (index << stride);
        return stride == 1 ? (char) CHAR_AT.get(text, byteIndex) : (int) INT_AT.get(text, byteIndex);
    }

    /**
     * Index of the next quote, backslash or (optionally) control character in text with more than one
     * byte per character, or of the end of the text. Checks 8 bytes at a time.
     */
    final int findWideStop(int from, boolean findControls) {
        byte[] input = text;
        long ones = stride == 1 ? 0x0001000100010001L : 0x0000000100000001L;
        long highBits = ones << (Byte.SIZE << stride) - 1;
        // Swaps '"' with the space, so that one comparison finds quotes and control characters.
        long quotes = (findControls ? '"' ^ ' ' : '"') * ones;
        long limits = findControls ? (' ' + 1) * ones : ones;
        long backslashes = '\\' * ones;
        long aboveAscii = ~(0x7F * ones);
        int charsPerWord = Long.BYTES >> stride;
        int index = from;
        for (int limit = length - 4 * charsPerWord; index <= limit; index += 4 * charsPerWord) {
            int at = offset + (index << stride);
            long word1 = (long) LONG_AT.get(input, at);
            long word2 = (long) LONG_AT.get(input, at + Long.BYTES);
            long word3 = (long) LONG_AT.get(input, at + 2 * Long.BYTES);
            long word4 = (long) LONG_AT.get(input, at + 3 * Long.BYTES);
            // Text without any ASCII characters is common, and quick to recognize.
            long ascii = (((word1 & aboveAscii) - ones) & ~word1) | (((word2 & aboveAscii) - ones) & ~word2) |
                            (((word3 & aboveAscii) - ones) & ~word3) | (((word4 & aboveAscii) - ones) & ~word4);
            if ((ascii & highBits) == 0) {
                continue;
            }
            long first = wideStops(word1, quotes, limits, backslashes, ones) | wideStops(word2, quotes, limits, backslashes, ones);
            long second = wideStops(word3, quotes, limits, backslashes, ones) | wideStops(word4, quotes, limits, backslashes, ones);
            if (((first | second) & highBits) != 0) {
                break;
            }
        }
        for (int limit = length - charsPerWord; index <= limit; index += charsPerWord) {
            long word = (long) LONG_AT.get(input, offset + (index << stride));
            // Only the lowest mark is reliable.
            long marks = wideStops(word, quotes, limits, backslashes, ones) & highBits;
            if (marks != 0) {
                return index + (Long.numberOfTrailingZeros(marks) >> 3 + stride);
            }
        }
        while (index < length) {
            int c = wideCharAt(index);
            if (c == '"' || c == '\\' || (findControls && c < ' ')) {
                break;
            }
            index++;
        }
        return index;
    }

    /** The bytes needed for each character of a string that contains the given one. */
    static int strideFor(int c) {
        return c <= 0xFF ? 0 : c <= 0xFFFF && !Character.isSurrogate((char) c) ? 1 : 2;
    }

    private static long wideStops(long word, long quotes, long limits, long backslashes, long ones) {
        return (((word ^ quotes) - limits) | ((word ^ backslashes) - ones)) & ~word;
    }

    static void storeChar(byte[] target, int index, int stride, int c) {
        switch (stride) {
            case 0:
                target[index] = (byte) c;
                break;
            case 1:
                CHAR_AT.set(target, index << 1, (char) c);
                break;
            default:
                INT_AT.set(target, index << 2, c);
                break;
        }
    }

    /**
     * Copies characters to a buffer with at least as many bytes per character. The source index is
     * in bytes, the target index in characters.
     */
    static void copyChars(byte[] source, int sourceByteIndex, int sourceStride, byte[] target, int targetIndex, int targetStride, int count) {
        int targetByteIndex = targetIndex << targetStride;
        if (sourceStride == targetStride) {
            System.arraycopy(source, sourceByteIndex, target, targetByteIndex, count << sourceStride);
        } else if (targetStride == 1) {
            for (int i = 0; i < count; i++) {
                CHAR_AT.set(target, targetByteIndex + i * 2, (char) (source[sourceByteIndex + i] & 0xFF));
            }
        } else if (sourceStride == 0) {
            for (int i = 0; i < count; i++) {
                INT_AT.set(target, targetByteIndex + i * 4, source[sourceByteIndex + i] & 0xFF);
            }
        } else {
            for (int i = 0; i < count; i++) {
                INT_AT.set(target, targetByteIndex + i * 4, (int) (char) CHAR_AT.get(source, sourceByteIndex + i * 2));
            }
        }
    }

    static TruffleString createString(byte[] chars, int stride, int length, boolean copy) {
        CompactionLevel level = switch (stride) {
            case 0 -> CompactionLevel.S1;
            case 1 -> CompactionLevel.S2;
            default -> CompactionLevel.S4;
        };
        return TruffleString.FromByteArrayWithCompactionUTF32Node.getUncached().execute(chars, 0, length << stride, level, copy);
    }
}
