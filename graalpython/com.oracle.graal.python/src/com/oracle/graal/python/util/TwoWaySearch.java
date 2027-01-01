/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.util;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;

/**
 * Linear-time {@code O(N + M)}, constant-space {@code O(1)} Crochemore-Perrin Two-Way substring
 * search for {@code byte[]} and {@link TruffleString}, avoiding quadratic {@code O(N * M)} blowups
 * on periodic needles such as {@code "abcab" * k + "da"}.
 */
public final class TwoWaySearch {

    private TwoWaySearch() {
    }

    public static int indexOf(byte[] haystack, int start, int end, byte[] needle, int m) {
        int n = end - start;
        if (m <= 0) {
            return n >= 0 ? start : -1;
        }
        if (n < m) {
            return -1;
        }
        byte firstByte = needle[0];
        if (m == 1) {
            for (int i = start; i < end; i++) {
                if (haystack[i] == firstByte) {
                    return i;
                }
            }
            return -1;
        }
        byte lastByte = needle[m - 1];
        long prefixBloomMask = 0L;
        int md2 = m;
        for (int k = 0; k < m - 1; k++) {
            byte b = needle[k];
            prefixBloomMask |= 1L << (b & 63);
            if (b == lastByte) {
                md2 = m - 1 - k;
            }
        }
        long fullBloomMask = prefixBloomMask | (1L << (lastByte & 63));

        boolean factorized = false;
        boolean periodic = false;
        int ell = 0;
        int period = 0;
        int memory = -1;
        int pos = start;
        int limit = end - m;
        while (pos <= limit) {
            if (memory < 0) {
                while (pos <= limit) {
                    byte tail = haystack[pos + m - 1];
                    if (tail != lastByte) {
                        if ((prefixBloomMask & (1L << (tail & 63))) == 0L) {
                            pos += m;
                        } else if (pos < limit && (fullBloomMask & (1L << (haystack[pos + m] & 63))) == 0L) {
                            pos += m + 1;
                        } else {
                            pos++;
                        }
                        continue;
                    }
                    if (haystack[pos] == firstByte) {
                        break;
                    }
                    if (pos < limit && (fullBloomMask & (1L << (haystack[pos + m] & 63))) == 0L) {
                        pos += m + 1;
                    } else {
                        pos += md2;
                    }
                }
                if (pos > limit) {
                    return -1;
                }
                if (!factorized) {
                    long f1 = maxSuffixBytes(needle, m, false, false);
                    long f2 = maxSuffixBytes(needle, m, true, false);
                    int ms1 = (int) (f1 >> 32);
                    int p1 = (int) f1;
                    int ms2 = (int) (f2 >> 32);
                    int p2 = (int) f2;
                    if (ms1 > ms2) {
                        ell = ms1;
                        period = p1;
                    } else {
                        ell = ms2;
                        period = p2;
                    }
                    periodic = regionEqualsBytes(needle, 0, needle, period, ell + 1, false, m);
                    if (!periodic) {
                        period = Math.max(ell + 1, m - ell - 1) + 1;
                    }
                    factorized = true;
                }
            }
            if (periodic) {
                int i = Math.max(ell, memory) + 1;
                while (i < m && needle[i] == haystack[pos + i]) {
                    i++;
                }
                if (i < m) {
                    pos += i - ell;
                    memory = -1;
                } else {
                    int j = ell;
                    while (j > memory && needle[j] == haystack[pos + j]) {
                        j--;
                    }
                    if (j <= memory) {
                        return pos;
                    }
                    pos += period;
                    memory = m - period - 1;
                }
            } else {
                int i = ell + 1;
                while (i < m && needle[i] == haystack[pos + i]) {
                    i++;
                }
                if (i < m) {
                    pos += i - ell;
                } else {
                    int j = ell;
                    while (j >= 0 && needle[j] == haystack[pos + j]) {
                        j--;
                    }
                    if (j < 0) {
                        return pos;
                    }
                    pos += period;
                }
            }
        }
        return -1;
    }

    public static int lastIndexOf(byte[] haystack, int start, int end, byte[] needle, int m) {
        int n = end - start;
        if (m <= 0) {
            return n >= 0 ? end : -1;
        }
        if (n < m) {
            return -1;
        }
        byte firstByte = needle[0];
        if (m == 1) {
            for (int i = end - 1; i >= start; i--) {
                if (haystack[i] == firstByte) {
                    return i;
                }
            }
            return -1;
        }
        byte lastByte = needle[m - 1];
        long suffixBloomMask = 0L;
        int md2 = m;
        for (int k = 1; k < m; k++) {
            byte b = needle[k];
            suffixBloomMask |= 1L << (b & 63);
            if (b == firstByte && md2 == m) {
                md2 = k;
            }
        }
        long fullBloomMask = suffixBloomMask | (1L << (firstByte & 63));

        boolean factorized = false;
        boolean periodic = false;
        int ell = 0;
        int period = 0;
        int memory = -1;
        int revLimit = n - m;
        int revPos = 0;
        while (revPos <= revLimit) {
            if (memory < 0) {
                while (revPos <= revLimit) {
                    int winStart = end - m - revPos;
                    byte head = haystack[winStart];
                    if (head != firstByte) {
                        if ((suffixBloomMask & (1L << (head & 63))) == 0L) {
                            revPos += m;
                        } else if (revPos < revLimit && (fullBloomMask & (1L << (haystack[winStart - 1] & 63))) == 0L) {
                            revPos += m + 1;
                        } else {
                            revPos++;
                        }
                        continue;
                    }
                    if (haystack[end - 1 - revPos] == lastByte) {
                        break;
                    }
                    if (revPos < revLimit && (fullBloomMask & (1L << (haystack[winStart - 1] & 63))) == 0L) {
                        revPos += m + 1;
                    } else {
                        revPos += md2;
                    }
                }
                if (revPos > revLimit) {
                    return -1;
                }
                if (!factorized) {
                    long f1 = maxSuffixBytes(needle, m, false, true);
                    long f2 = maxSuffixBytes(needle, m, true, true);
                    int ms1 = (int) (f1 >> 32);
                    int p1 = (int) f1;
                    int ms2 = (int) (f2 >> 32);
                    int p2 = (int) f2;
                    if (ms1 > ms2) {
                        ell = ms1;
                        period = p1;
                    } else {
                        ell = ms2;
                        period = p2;
                    }
                    periodic = regionEqualsBytes(needle, 0, needle, period, ell + 1, true, m);
                    if (!periodic) {
                        period = Math.max(ell + 1, m - ell - 1) + 1;
                    }
                    factorized = true;
                }
            }
            if (periodic) {
                int i = Math.max(ell, memory) + 1;
                while (i < m && needle[m - 1 - i] == haystack[end - 1 - (revPos + i)]) {
                    i++;
                }
                if (i < m) {
                    revPos += i - ell;
                    memory = -1;
                } else {
                    int j = ell;
                    while (j > memory && needle[m - 1 - j] == haystack[end - 1 - (revPos + j)]) {
                        j--;
                    }
                    if (j <= memory) {
                        return end - m - revPos;
                    }
                    revPos += period;
                    memory = m - period - 1;
                }
            } else {
                int i = ell + 1;
                while (i < m && needle[m - 1 - i] == haystack[end - 1 - (revPos + i)]) {
                    i++;
                }
                if (i < m) {
                    revPos += i - ell;
                } else {
                    int j = ell;
                    while (j >= 0 && needle[m - 1 - j] == haystack[end - 1 - (revPos + j)]) {
                        j--;
                    }
                    if (j < 0) {
                        return end - m - revPos;
                    }
                    revPos += period;
                }
            }
        }
        return -1;
    }

    private static final int MAX_BUFFERED_STRING_NEEDLE = 8192;

    @TruffleBoundary
    public static int indexOf(TruffleString haystack, int start, int end, TruffleString needle, int m) {
        int n = end - start;
        if (m <= 0) {
            return n >= 0 ? start : -1;
        }
        if (n < m) {
            return -1;
        }
        TruffleString.CodePointAtIndexUTF32Node cpAt = TruffleString.CodePointAtIndexUTF32Node.getUncached();
        if (m <= MAX_BUFFERED_STRING_NEEDLE) {
            int[] needleCps = new int[m];
            for (int k = 0; k < m; k++) {
                needleCps[k] = cpAt.execute(needle, k);
            }
            return indexOfBufferedString(haystack, start, end, needleCps, m, cpAt);
        }
        long f1 = maxSuffixString(needle, m, false, false, cpAt);
        long f2 = maxSuffixString(needle, m, true, false, cpAt);
        int ms1 = (int) (f1 >> 32);
        int p1 = (int) f1;
        int ms2 = (int) (f2 >> 32);
        int p2 = (int) f2;
        int ell;
        int period;
        if (ms1 > ms2) {
            ell = ms1;
            period = p1;
        } else {
            ell = ms2;
            period = p2;
        }

        if (regionEqualsString(needle, 0, period, ell + 1, false, m, cpAt)) {
            int memory = -1;
            int pos = start;
            int limit = end - m;
            while (pos <= limit) {
                int i = Math.max(ell, memory) + 1;
                while (i < m && cpAt.execute(needle, i) == cpAt.execute(haystack, pos + i)) {
                    i++;
                }
                if (i < m) {
                    pos += i - ell;
                    memory = -1;
                } else {
                    int j = ell;
                    while (j > memory && cpAt.execute(needle, j) == cpAt.execute(haystack, pos + j)) {
                        j--;
                    }
                    if (j <= memory) {
                        return pos;
                    }
                    pos += period;
                    memory = m - period - 1;
                }
            }
        } else {
            period = Math.max(ell + 1, m - ell - 1) + 1;
            int pos = start;
            int limit = end - m;
            while (pos <= limit) {
                int i = ell + 1;
                while (i < m && cpAt.execute(needle, i) == cpAt.execute(haystack, pos + i)) {
                    i++;
                }
                if (i < m) {
                    pos += i - ell;
                } else {
                    int j = ell;
                    while (j >= 0 && cpAt.execute(needle, j) == cpAt.execute(haystack, pos + j)) {
                        j--;
                    }
                    if (j < 0) {
                        return pos;
                    }
                    pos += period;
                }
            }
        }
        return -1;
    }

    @TruffleBoundary
    private static int indexOfBufferedString(TruffleString haystack, int start, int end, int[] needle, int m, TruffleString.CodePointAtIndexUTF32Node cpAt) {
        int firstCp = needle[0];
        if (m == 1) {
            for (int i = start; i < end; i++) {
                if (cpAt.execute(haystack, i) == firstCp) {
                    return i;
                }
            }
            return -1;
        }
        int lastCp = needle[m - 1];
        long prefixBloomMask = 0L;
        int md2 = m;
        for (int k = 0; k < m - 1; k++) {
            int cp = needle[k];
            prefixBloomMask |= 1L << (cp & 63);
            if (cp == lastCp) {
                md2 = m - 1 - k;
            }
        }
        long fullBloomMask = prefixBloomMask | (1L << (lastCp & 63));

        boolean factorized = false;
        boolean periodic = false;
        int ell = 0;
        int period = 0;
        int memory = -1;
        int pos = start;
        int limit = end - m;
        while (pos <= limit) {
            if (memory < 0) {
                while (pos <= limit) {
                    int tail = cpAt.execute(haystack, pos + m - 1);
                    if (tail != lastCp) {
                        if ((prefixBloomMask & (1L << (tail & 63))) == 0L) {
                            pos += m;
                        } else if (pos < limit && (fullBloomMask & (1L << (cpAt.execute(haystack, pos + m) & 63))) == 0L) {
                            pos += m + 1;
                        } else {
                            pos++;
                        }
                        continue;
                    }
                    if (cpAt.execute(haystack, pos) == firstCp) {
                        break;
                    }
                    if (pos < limit && (fullBloomMask & (1L << (cpAt.execute(haystack, pos + m) & 63))) == 0L) {
                        pos += m + 1;
                    } else {
                        pos += md2;
                    }
                }
                if (pos > limit) {
                    return -1;
                }
                if (!factorized) {
                    long f1 = maxSuffixInts(needle, m, false, false);
                    long f2 = maxSuffixInts(needle, m, true, false);
                    int ms1 = (int) (f1 >> 32);
                    int p1 = (int) f1;
                    int ms2 = (int) (f2 >> 32);
                    int p2 = (int) f2;
                    if (ms1 > ms2) {
                        ell = ms1;
                        period = p1;
                    } else {
                        ell = ms2;
                        period = p2;
                    }
                    periodic = regionEqualsInts(needle, 0, period, ell + 1, false, m);
                    if (!periodic) {
                        period = Math.max(ell + 1, m - ell - 1) + 1;
                    }
                    factorized = true;
                }
            }
            if (periodic) {
                int i = Math.max(ell, memory) + 1;
                while (i < m && needle[i] == cpAt.execute(haystack, pos + i)) {
                    i++;
                }
                if (i < m) {
                    pos += i - ell;
                    memory = -1;
                } else {
                    int j = ell;
                    while (j > memory && needle[j] == cpAt.execute(haystack, pos + j)) {
                        j--;
                    }
                    if (j <= memory) {
                        return pos;
                    }
                    pos += period;
                    memory = m - period - 1;
                }
            } else {
                int i = ell + 1;
                while (i < m && needle[i] == cpAt.execute(haystack, pos + i)) {
                    i++;
                }
                if (i < m) {
                    pos += i - ell;
                } else {
                    int j = ell;
                    while (j >= 0 && needle[j] == cpAt.execute(haystack, pos + j)) {
                        j--;
                    }
                    if (j < 0) {
                        return pos;
                    }
                    pos += period;
                }
            }
        }
        return -1;
    }

    @TruffleBoundary
    public static int lastIndexOf(TruffleString haystack, int start, int end, TruffleString needle, int m) {
        int n = end - start;
        if (m <= 0) {
            return n >= 0 ? end : -1;
        }
        if (n < m) {
            return -1;
        }
        TruffleString.CodePointAtIndexUTF32Node cpAt = TruffleString.CodePointAtIndexUTF32Node.getUncached();
        if (m <= MAX_BUFFERED_STRING_NEEDLE) {
            int[] needleCps = new int[m];
            for (int k = 0; k < m; k++) {
                needleCps[k] = cpAt.execute(needle, k);
            }
            return lastIndexOfBufferedString(haystack, start, end, needleCps, m, cpAt);
        }
        long f1 = maxSuffixString(needle, m, false, true, cpAt);
        long f2 = maxSuffixString(needle, m, true, true, cpAt);
        int ms1 = (int) (f1 >> 32);
        int p1 = (int) f1;
        int ms2 = (int) (f2 >> 32);
        int p2 = (int) f2;
        int ell;
        int period;
        if (ms1 > ms2) {
            ell = ms1;
            period = p1;
        } else {
            ell = ms2;
            period = p2;
        }

        int revLimit = n - m;
        if (regionEqualsString(needle, 0, period, ell + 1, true, m, cpAt)) {
            int memory = -1;
            int revPos = 0;
            while (revPos <= revLimit) {
                int i = Math.max(ell, memory) + 1;
                while (i < m && cpAt.execute(needle, m - 1 - i) == cpAt.execute(haystack, end - 1 - (revPos + i))) {
                    i++;
                }
                if (i < m) {
                    revPos += i - ell;
                    memory = -1;
                } else {
                    int j = ell;
                    while (j > memory && cpAt.execute(needle, m - 1 - j) == cpAt.execute(haystack, end - 1 - (revPos + j))) {
                        j--;
                    }
                    if (j <= memory) {
                        return end - m - revPos;
                    }
                    revPos += period;
                    memory = m - period - 1;
                }
            }
        } else {
            period = Math.max(ell + 1, m - ell - 1) + 1;
            int revPos = 0;
            while (revPos <= revLimit) {
                int i = ell + 1;
                while (i < m && cpAt.execute(needle, m - 1 - i) == cpAt.execute(haystack, end - 1 - (revPos + i))) {
                    i++;
                }
                if (i < m) {
                    revPos += i - ell;
                } else {
                    int j = ell;
                    while (j >= 0 && cpAt.execute(needle, m - 1 - j) == cpAt.execute(haystack, end - 1 - (revPos + j))) {
                        j--;
                    }
                    if (j < 0) {
                        return end - m - revPos;
                    }
                    revPos += period;
                }
            }
        }
        return -1;
    }

    @TruffleBoundary
    private static int lastIndexOfBufferedString(TruffleString haystack, int start, int end, int[] needle, int m, TruffleString.CodePointAtIndexUTF32Node cpAt) {
        int firstCp = needle[0];
        if (m == 1) {
            for (int i = end - 1; i >= start; i--) {
                if (cpAt.execute(haystack, i) == firstCp) {
                    return i;
                }
            }
            return -1;
        }
        int lastCp = needle[m - 1];
        long suffixBloomMask = 0L;
        int md2 = m;
        for (int k = 1; k < m; k++) {
            int cp = needle[k];
            suffixBloomMask |= 1L << (cp & 63);
            if (cp == firstCp && md2 == m) {
                md2 = k;
            }
        }
        long fullBloomMask = suffixBloomMask | (1L << (firstCp & 63));

        boolean factorized = false;
        boolean periodic = false;
        int ell = 0;
        int period = 0;
        int memory = -1;
        int revLimit = nLength(start, end) - m;
        int revPos = 0;
        while (revPos <= revLimit) {
            if (memory < 0) {
                while (revPos <= revLimit) {
                    int winStart = end - m - revPos;
                    int head = cpAt.execute(haystack, winStart);
                    if (head != firstCp) {
                        if ((suffixBloomMask & (1L << (head & 63))) == 0L) {
                            revPos += m;
                        } else if (revPos < revLimit && (fullBloomMask & (1L << (cpAt.execute(haystack, winStart - 1) & 63))) == 0L) {
                            revPos += m + 1;
                        } else {
                            revPos++;
                        }
                        continue;
                    }
                    if (cpAt.execute(haystack, end - 1 - revPos) == lastCp) {
                        break;
                    }
                    if (revPos < revLimit && (fullBloomMask & (1L << (cpAt.execute(haystack, winStart - 1) & 63))) == 0L) {
                        revPos += m + 1;
                    } else {
                        revPos += md2;
                    }
                }
                if (revPos > revLimit) {
                    return -1;
                }
                if (!factorized) {
                    long f1 = maxSuffixInts(needle, m, false, true);
                    long f2 = maxSuffixInts(needle, m, true, true);
                    int ms1 = (int) (f1 >> 32);
                    int p1 = (int) f1;
                    int ms2 = (int) (f2 >> 32);
                    int p2 = (int) f2;
                    if (ms1 > ms2) {
                        ell = ms1;
                        period = p1;
                    } else {
                        ell = ms2;
                        period = p2;
                    }
                    periodic = regionEqualsInts(needle, 0, period, ell + 1, true, m);
                    if (!periodic) {
                        period = Math.max(ell + 1, m - ell - 1) + 1;
                    }
                    factorized = true;
                }
            }
            if (periodic) {
                int i = Math.max(ell, memory) + 1;
                while (i < m && needle[m - 1 - i] == cpAt.execute(haystack, end - 1 - (revPos + i))) {
                    i++;
                }
                if (i < m) {
                    revPos += i - ell;
                    memory = -1;
                } else {
                    int j = ell;
                    while (j > memory && needle[m - 1 - j] == cpAt.execute(haystack, end - 1 - (revPos + j))) {
                        j--;
                    }
                    if (j <= memory) {
                        return end - m - revPos;
                    }
                    revPos += period;
                    memory = m - period - 1;
                }
            } else {
                int i = ell + 1;
                while (i < m && needle[m - 1 - i] == cpAt.execute(haystack, end - 1 - (revPos + i))) {
                    i++;
                }
                if (i < m) {
                    revPos += i - ell;
                } else {
                    int j = ell;
                    while (j >= 0 && needle[m - 1 - j] == cpAt.execute(haystack, end - 1 - (revPos + j))) {
                        j--;
                    }
                    if (j < 0) {
                        return end - m - revPos;
                    }
                    revPos += period;
                }
            }
        }
        return -1;
    }

    private static int nLength(int start, int end) {
        return end - start;
    }

    private static long maxSuffixInts(int[] needle, int m, boolean inverseOrder, boolean reverse) {
        int ms = -1;
        int j = 0;
        int k = 1;
        int p = 1;
        while (j + k < m) {
            int a = reverse ? needle[m - 1 - (j + k)] : needle[j + k];
            int b = reverse ? needle[m - 1 - (ms + k)] : needle[ms + k];
            boolean less = inverseOrder ? (a > b) : (a < b);
            if (less) {
                j += k;
                k = 1;
                p = j - ms;
            } else if (a == b) {
                if (k != p) {
                    k++;
                } else {
                    j += p;
                    k = 1;
                }
            } else {
                ms = j;
                j = ms + 1;
                k = 1;
                p = 1;
            }
        }
        return (((long) ms) << 32) | (p & 0xFFFFFFFFL);
    }

    private static boolean regionEqualsInts(int[] needle, int aOff, int bOff, int len, boolean reverse, int m) {
        if (!reverse) {
            for (int i = 0; i < len; i++) {
                if (needle[aOff + i] != needle[bOff + i]) {
                    return false;
                }
            }
        } else {
            for (int i = 0; i < len; i++) {
                if (needle[m - 1 - (aOff + i)] != needle[m - 1 - (bOff + i)]) {
                    return false;
                }
            }
        }
        return true;
    }

    private static long maxSuffixBytes(byte[] needle, int m, boolean inverseOrder, boolean reverse) {
        int ms = -1;
        int j = 0;
        int k = 1;
        int p = 1;
        while (j + k < m) {
            int a = byteAt(needle, m, j + k, reverse);
            int b = byteAt(needle, m, ms + k, reverse);
            boolean less = inverseOrder ? (a > b) : (a < b);
            if (less) {
                j += k;
                k = 1;
                p = j - ms;
            } else if (a == b) {
                if (k != p) {
                    k++;
                } else {
                    j += p;
                    k = 1;
                }
            } else {
                ms = j;
                j = ms + 1;
                k = 1;
                p = 1;
            }
        }
        return (((long) ms) << 32) | (p & 0xFFFFFFFFL);
    }

    private static int byteAt(byte[] needle, int m, int idx, boolean reverse) {
        return (reverse ? needle[m - 1 - idx] : needle[idx]) & 0xFF;
    }

    private static boolean regionEqualsBytes(byte[] a, int aOff, byte[] b, int bOff, int len, boolean reverse, int m) {
        if (!reverse) {
            for (int i = 0; i < len; i++) {
                if (a[aOff + i] != b[bOff + i]) {
                    return false;
                }
            }
        } else {
            for (int i = 0; i < len; i++) {
                if (a[m - 1 - (aOff + i)] != b[m - 1 - (bOff + i)]) {
                    return false;
                }
            }
        }
        return true;
    }

    private static long maxSuffixString(TruffleString needle, int m, boolean inverseOrder, boolean reverse, TruffleString.CodePointAtIndexUTF32Node cpAt) {
        int ms = -1;
        int j = 0;
        int k = 1;
        int p = 1;
        while (j + k < m) {
            int a = cpAt.execute(needle, reverse ? (m - 1 - (j + k)) : (j + k));
            int b = cpAt.execute(needle, reverse ? (m - 1 - (ms + k)) : (ms + k));
            boolean less = inverseOrder ? (a > b) : (a < b);
            if (less) {
                j += k;
                k = 1;
                p = j - ms;
            } else if (a == b) {
                if (k != p) {
                    k++;
                } else {
                    j += p;
                    k = 1;
                }
            } else {
                ms = j;
                j = ms + 1;
                k = 1;
                p = 1;
            }
        }
        return (((long) ms) << 32) | (p & 0xFFFFFFFFL);
    }

    private static boolean regionEqualsString(TruffleString needle, int aOff, int bOff, int len, boolean reverse, int m, TruffleString.CodePointAtIndexUTF32Node cpAt) {
        if (!reverse) {
            for (int i = 0; i < len; i++) {
                if (cpAt.execute(needle, aOff + i) != cpAt.execute(needle, bOff + i)) {
                    return false;
                }
            }
        } else {
            for (int i = 0; i < len; i++) {
                if (cpAt.execute(needle, m - 1 - (aOff + i)) != cpAt.execute(needle, m - 1 - (bOff + i))) {
                    return false;
                }
            }
        }
        return true;
    }
}
