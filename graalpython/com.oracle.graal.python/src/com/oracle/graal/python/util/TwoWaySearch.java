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
        long f1 = maxSuffixBytes(needle, m, false, false);
        long f2 = maxSuffixBytes(needle, m, true, false);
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

        if (regionEqualsBytes(needle, 0, needle, period, ell + 1, false, m)) {
            int memory = -1;
            int pos = start;
            int limit = end - m;
            while (pos <= limit) {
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
            }
        } else {
            period = Math.max(ell + 1, m - ell - 1) + 1;
            int pos = start;
            int limit = end - m;
            while (pos <= limit) {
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
        long f1 = maxSuffixBytes(needle, m, false, true);
        long f2 = maxSuffixBytes(needle, m, true, true);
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
        if (regionEqualsBytes(needle, 0, needle, period, ell + 1, true, m)) {
            int memory = -1;
            int revPos = 0;
            while (revPos <= revLimit) {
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
            }
        } else {
            period = Math.max(ell + 1, m - ell - 1) + 1;
            int revPos = 0;
            while (revPos <= revLimit) {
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
    public static int lastIndexOf(TruffleString haystack, int start, int end, TruffleString needle, int m) {
        int n = end - start;
        if (m <= 0) {
            return n >= 0 ? end : -1;
        }
        if (n < m) {
            return -1;
        }
        TruffleString.CodePointAtIndexUTF32Node cpAt = TruffleString.CodePointAtIndexUTF32Node.getUncached();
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
