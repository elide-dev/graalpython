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

import java.math.BigInteger;

/**
 * Conversion between numbers and their JSON text, working directly on byte buffers.
 * <p>
 * Parsing follows Lemire, "Number Parsing at a Gigabyte per Second" (2021). Printing follows
 * Giulietti, "The Schubfach way to render doubles" (2020), and lays the digits out like Python's
 * {@code float.__repr__}. Both need the same table of 128-bit approximations of powers of ten.
 */
final class JSONNumbers {

    /** More than any {@code long} or {@code double} needs, including slack for 8-byte stores. */
    static final int MAX_NUMBER_LENGTH = 40;

    private static final int MIN_POWER = -342;
    private static final int MAX_POWER = 324;
    /** Powers of ten that still are exact when they are cut off to 128 bits. */
    private static final int MAX_EXACT_POWER = 55;

    /**
     * For each power {@code k} the two halves of the smallest {@code g} with
     * {@code 10^k <= g * 2^e} and {@code 2^127 <= g < 2^128}.
     */
    private static final long[] POWERS = createPowers();
    private static final double[] SMALL_POWERS = {1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15, 1e16, 1e17, 1e18, 1e19, 1e20, 1e21, 1e22};
    private static final long[] LONG_POWERS = createLongPowers();
    /** Two ASCII digits for each number below 100, first digit in the low byte. */
    private static final short[] DIGIT_PAIRS = createDigitPairs();

    private static final long FRACTION_MASK = (1L << 52) - 1;

    private JSONNumbers() {
    }

    private static long[] createPowers() {
        long[] result = new long[(MAX_POWER - MIN_POWER + 1) * 2];
        BigInteger one = BigInteger.ONE;
        for (int k = MIN_POWER; k <= MAX_POWER; k++) {
            BigInteger power = BigInteger.TEN.pow(Math.abs(k));
            BigInteger g;
            if (k < 0) {
                g = one.shiftLeft(power.bitLength() + 127).divide(power).add(one);
            } else {
                int shift = power.bitLength() - 128;
                g = shift <= 0 ? power.shiftLeft(-shift) : power.shiftRight(shift);
                if (k > MAX_EXACT_POWER) {
                    g = g.add(one);
                }
            }
            assert g.bitLength() == 128;
            result[(k - MIN_POWER) * 2] = g.shiftRight(64).longValue();
            result[(k - MIN_POWER) * 2 + 1] = g.longValue();
        }
        return result;
    }

    private static long[] createLongPowers() {
        long[] result = new long[19];
        result[0] = 1;
        for (int i = 1; i < result.length; i++) {
            result[i] = result[i - 1] * 10;
        }
        return result;
    }

    private static short[] createDigitPairs() {
        short[] result = new short[100];
        for (int i = 0; i < result.length; i++) {
            result[i] = (short) (('0' + i / 10) | ('0' + i % 10) << 8);
        }
        return result;
    }

    // -------------------------------------------------------------------------------------------
    // Parsing

    /**
     * The {@code double} nearest to {@code digits * 10^exponent}, where {@code digits} is unsigned.
     * Returns NaN in the rare cases which 128 bits of precision cannot decide.
     */
    static double toDouble(long digits, int exponent) {
        if (digits == 0) {
            return 0;
        }
        if (exponent >= -22 && exponent <= 22 && (digits >>> 53) == 0) {
            // Both operands are exact, so that the hardware rounds correctly.
            return exponent < 0 ? digits / SMALL_POWERS[-exponent] : digits * SMALL_POWERS[exponent];
        }
        return toDoubleFromProduct(digits, exponent);
    }

    private static double toDoubleFromProduct(long digits, int exponent) {
        if (exponent < MIN_POWER) {
            return 0;
        }
        if (exponent > 308) {
            return Double.POSITIVE_INFINITY;
        }
        int shift = Long.numberOfLeadingZeros(digits);
        long w = digits << shift;
        int entry = (exponent - MIN_POWER) * 2;
        long powerHigh = POWERS[entry];
        long high = Math.unsignedMultiplyHigh(w, powerHigh);
        long low = w * powerHigh;
        if ((high & 0x1FF) == 0x1FF) {
            // The low half of the power can carry into the bits that decide about rounding.
            long powerLow = exponent > MAX_EXACT_POWER ? POWERS[entry + 1] - 1 : POWERS[entry + 1];
            long carry = Math.unsignedMultiplyHigh(w, powerLow);
            low += carry;
            if (Long.compareUnsigned(low, carry) < 0) {
                high++;
            }
            if (low == -1L && (exponent < -27 || exponent > MAX_EXACT_POWER)) {
                return Double.NaN;
            }
        }
        int topBit = (int) (high >>> 63);
        long mantissa = high >>> (topBit + 9);
        int biasedExponent = ((217706 * exponent) >> 16) + 63 + topBit - shift + 1023;
        if (biasedExponent <= 0) {
            return toSubnormal(mantissa, biasedExponent);
        }
        if (Long.compareUnsigned(low, 1) <= 0 && exponent >= -4 && exponent <= 23 && (mantissa & 3) == 1 && (mantissa << (topBit + 9)) == high) {
            // Exactly half way between two doubles: round to even.
            mantissa &= ~1L;
        }
        mantissa = (mantissa + (mantissa & 1)) >>> 1;
        if (mantissa >= (2L << 52)) {
            mantissa = 1L << 52;
            biasedExponent++;
        }
        if (biasedExponent >= 0x7FF) {
            return Double.POSITIVE_INFINITY;
        }
        return Double.longBitsToDouble((mantissa & FRACTION_MASK) | (long) biasedExponent << 52);
    }

    private static double toSubnormal(long mantissa, int biasedExponent) {
        int shift = 1 - biasedExponent;
        if (shift >= 64) {
            return 0;
        }
        long shifted = mantissa >>> shift;
        // Rounding up to 2^52 yields the bits of the smallest normal number.
        return Double.longBitsToDouble((shifted + (shifted & 1)) >>> 1);
    }

    // -------------------------------------------------------------------------------------------
    // Printing. All methods return the position after the text.

    static int write(byte[] buffer, int start, long value) {
        int pos = start;
        long v = value;
        if (v < 0) {
            if (v == Long.MIN_VALUE) {
                buffer[pos++] = '-';
                buffer[pos++] = '9';
                v = 223372036854775808L;
            } else {
                buffer[pos++] = '-';
                v = -v;
            }
        }
        return writeDigits(buffer, pos, v, digitCount(v));
    }

    private static int digitCount(long value) {
        int estimate = (64 - Long.numberOfLeadingZeros(value | 1)) * 1233 >> 12;
        return estimate < LONG_POWERS.length && value >= LONG_POWERS[estimate] ? estimate + 1 : Math.max(estimate, 1);
    }

    private static int writeDigits(byte[] buffer, int start, long value, int count) {
        int end = start + count;
        int pos = end;
        long rest = value;
        while (rest > Integer.MAX_VALUE) {
            long quotient = rest / 100;
            pos -= 2;
            JSONText.CHAR_AT.set(buffer, pos, (char) DIGIT_PAIRS[(int) (rest - quotient * 100)]);
            rest = quotient;
        }
        int small = (int) rest;
        while (small >= 100) {
            int quotient = small / 100;
            pos -= 2;
            JSONText.CHAR_AT.set(buffer, pos, (char) DIGIT_PAIRS[small - quotient * 100]);
            small = quotient;
        }
        if (pos - start >= 2) {
            JSONText.CHAR_AT.set(buffer, pos - 2, (char) DIGIT_PAIRS[small]);
        } else if (pos > start) {
            buffer[start] = (byte) ('0' + small);
        }
        return end;
    }

    /** Writes a finite number like {@code float.__repr__}. */
    static int write(byte[] buffer, int start, double value) {
        long bits = Double.doubleToRawLongBits(value);
        int pos = start;
        if (bits < 0) {
            buffer[pos++] = '-';
            bits &= Long.MAX_VALUE;
        }
        if (bits == 0) {
            return writePointZero(writeDigits(buffer, pos, 0, 1), buffer);
        }
        int biasedExponent = (int) (bits >>> 52);
        long fraction = bits & FRACTION_MASK;
        if (biasedExponent >= 1023 && biasedExponent <= 1023 + 52) {
            long mantissa = fraction | (1L << 52);
            int shift = 1023 + 52 - biasedExponent;
            if (Long.numberOfTrailingZeros(mantissa) >= shift) {
                long integer = mantissa >>> shift;
                return writePointZero(writeDigits(buffer, pos, integer, digitCount(integer)), buffer);
            }
        }
        return writeShortest(buffer, pos, biasedExponent, fraction);
    }

    private static int writePointZero(int pos, byte[] buffer) {
        buffer[pos] = '.';
        buffer[pos + 1] = '0';
        return pos + 2;
    }

    /**
     * Finds the shortest decimal in the rounding interval of the number, and the closest one to
     * the number if there are several. All quantities are scaled by 4 so that the interval bounds
     * are integers.
     */
    private static int writeShortest(byte[] buffer, int start, int biasedExponent, long fraction) {
        long mantissa = biasedExponent == 0 ? fraction : fraction | (1L << 52);
        int exponent = Math.max(biasedExponent, 1) - 1075;
        // Below a power of two, doubles are twice as dense.
        boolean denserBelow = fraction == 0 && biasedExponent > 1;
        // floor(log10(2^exponent)), or floor(log10(3/4 * 2^exponent))
        int k = (exponent * 1262611 - (denserBelow ? 524031 : 0)) >> 22;
        // 1 + exponent + floor(log2(10^-k))
        int shift = 1 + exponent + ((-k * 1741647) >> 19);
        int entry = (-k - MIN_POWER) * 2;
        long powerHigh = POWERS[entry];
        long powerLow = POWERS[entry + 1];

        long middle = mantissa << 2;
        long scaled = multiplyRoundToOdd(powerHigh, powerLow, middle << shift);
        long odd = mantissa & 1;
        long lower = multiplyRoundToOdd(powerHigh, powerLow, (middle - (denserBelow ? 1 : 2)) << shift) + odd;
        long upper = multiplyRoundToOdd(powerHigh, powerLow, (middle + 2) << shift) - odd;

        long digits = scaled >>> 2;
        if (digits >= 10) {
            long tens = digits / 10;
            boolean downInside = lower <= tens * 40;
            boolean upInside = tens * 40 + 40 <= upper;
            if (downInside != upInside) {
                return writeDecimal(buffer, start, upInside ? tens + 1 : tens, k + 1);
            }
        }
        boolean downInside = lower <= digits * 4;
        boolean upInside = digits * 4 + 4 <= upper;
        if (downInside != upInside) {
            digits += upInside ? 1 : 0;
        } else {
            long half = digits * 4 + 2;
            digits += scaled > half || (scaled == half && (digits & 1) != 0) ? 1 : 0;
        }
        return writeDecimal(buffer, start, digits, k);
    }

    /** The product divided by 2^128. The lowest bit is also set if the result is inexact. */
    private static long multiplyRoundToOdd(long powerHigh, long powerLow, long factor) {
        long low = powerHigh * factor;
        long high = Math.unsignedMultiplyHigh(powerHigh, factor);
        long carry = Math.unsignedMultiplyHigh(powerLow, factor);
        low += carry;
        if (Long.compareUnsigned(low, carry) < 0) {
            high++;
        }
        return high | (Long.compareUnsigned(low, 1) > 0 ? 1 : 0);
    }

    private static int writeDecimal(byte[] buffer, int start, long allDigits, int allDigitsExponent) {
        long digits = allDigits;
        int exponent = allDigitsExponent;
        if (digits % 100_000_000 == 0) {
            digits /= 100_000_000;
            exponent += 8;
        }
        if (digits % 10_000 == 0) {
            digits /= 10_000;
            exponent += 4;
        }
        while (digits % 10 == 0) {
            digits /= 10;
            exponent++;
        }
        int count = digitCount(digits);
        int point = count + exponent;
        if (point > 16 || point < -3) {
            return writeScientific(buffer, start, digits, count, point - 1);
        }
        if (point <= 0) {
            // 0.000ddd
            JSONText.LONG_AT.set(buffer, start, 0x3030303030302E30L);
            return writeDigits(buffer, start + 2 - point, digits, count);
        }
        if (point < count) {
            // dd.dddd
            writeDigits(buffer, start + 1, digits, count);
            for (int i = 0; i < point; i++) {
                buffer[start + i] = buffer[start + i + 1];
            }
            buffer[start + point] = '.';
            return start + count + 1;
        }
        // ddd000.0
        int pos = writeDigits(buffer, start, digits, count);
        while (pos < start + point) {
            buffer[pos++] = '0';
        }
        return writePointZero(pos, buffer);
    }

    private static int writeScientific(byte[] buffer, int start, long digits, int count, int exponent) {
        int pos = writeDigits(buffer, start + 1, digits, count);
        buffer[start] = buffer[start + 1];
        if (count > 1) {
            buffer[start + 1] = '.';
        } else {
            pos--;
        }
        buffer[pos++] = 'e';
        buffer[pos++] = (byte) (exponent < 0 ? '-' : '+');
        int magnitude = Math.abs(exponent);
        return writeDigits(buffer, pos, magnitude, magnitude >= 100 ? 3 : 2);
    }
}
