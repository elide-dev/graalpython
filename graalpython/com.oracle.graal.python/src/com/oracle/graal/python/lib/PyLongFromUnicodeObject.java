/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.lib;

import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;

import java.math.BigInteger;

import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.modules.SysModuleBuiltins;
import com.oracle.graal.python.builtins.objects.bytes.BytesNodes;
import com.oracle.graal.python.builtins.objects.ints.PInt;
import com.oracle.graal.python.builtins.objects.str.StringNodes;
import com.oracle.graal.python.builtins.objects.str.StringUtils;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.util.CastToTruffleStringNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.HostCompilerDirectives.InliningCutoff;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.TruffleString;

/**
 * Parse an integer from a string.
 */
@GenerateInline(inlineByDefault = true)
@GenerateUncached
public abstract class PyLongFromUnicodeObject extends Node {
    public final Object execute(Node inliningTarget, Object string, int base) {
        return execute(inliningTarget, string, base, null, 0);
    }

    public abstract Object execute(Node inliningTarget, Object string, int base, byte[] originalBytes, int originalBytesLen);

    public final Object executeCached(Object string, int base) {
        return execute(null, string, base);
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    public static Object executeUncached(Object string, int base) {
        return PyLongFromUnicodeObjectNodeGen.getUncached().execute(null, string, base);
    }

    @Specialization
    static Object doString(Node inliningTarget, Object stringObj, int base, byte[] originalBytes, int originalBytesLen,
                    @Cached CastToTruffleStringNode cast,
                    @Cached TruffleString.ParseLongNode parseLongNode,
                    @Cached InlinedConditionProfile intOrLongResult,
                    @Cached GenericIntParserNode genericParser) {
        TruffleString string = cast.castKnownString(inliningTarget, stringObj);
        /*
         * For other bases, we would have to pre-process the possible 0? prefix. That applies even
         * to decimal literals with base 0 as they have to reject leading zeros.
         */
        if (base == 10 && string.byteLength(TS_ENCODING) <= (SysModuleBuiltins.INT_MAX_STR_DIGITS_THRESHOLD << 2)) {
            try {
                long result = parseLongNode.execute(string, 10);
                if (intOrLongResult.profile(inliningTarget, PInt.isIntRange(result))) {
                    return (int) result;
                }
                return result;
            } catch (TruffleString.NumberFormatException e) {
                // Fall through to the generic parser
            }
        }
        return parseGeneric(string, base, originalBytes, originalBytesLen, genericParser);
    }

    @InliningCutoff
    private static Object parseGeneric(TruffleString string, int base, byte[] originalBytes, int originalBytesLen, GenericIntParserNode fromString) {
        return fromString.execute(string, base, originalBytes, originalBytesLen);
    }

    @GenerateInline(false) // Slow path
    @GenerateUncached
    abstract static class GenericIntParserNode extends Node {
        private static final int[] LEAF_DIGITS = new int[Character.MAX_RADIX + 1];
        private static final long[] RADIX_POW = new long[Character.MAX_RADIX + 1];

        static {
            for (int r = Character.MIN_RADIX; r <= Character.MAX_RADIX; r++) {
                long limit = Long.MAX_VALUE / r;
                long pow = r;
                int digits = 1;
                while (pow <= limit) {
                    pow *= r;
                    digits++;
                }
                LEAF_DIGITS[r] = digits;
                RADIX_POW[r] = pow;
            }
        }

        public abstract Object execute(TruffleString number, int base, byte[] originalBytes, int originalBytesLen);

        @Specialization
        static Object doGeneric(TruffleString numberTs, int base, byte[] originalBytes, int originalBytesLen,
                        @Bind Node inliningTarget,
                        @Cached TruffleString.ToJavaStringNode toJavaStringNode,
                        @Cached InlinedBranchProfile invalidBase,
                        @Cached InlinedBranchProfile notSimpleDecimalLiteralProfile,
                        @Cached InlinedBranchProfile invalidValueProfile,
                        @Cached PRaiseNode raiseNode,
                        @Cached StringNodes.StringReprNode stringReprNode,
                        @Cached BytesNodes.BytesReprNode bytesReprNode) {
            String number = toJavaStringNode.execute(numberTs);
            if ((base != 0 && base < 2) || base > 36) {
                invalidBase.enter(inliningTarget);
                throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.INT_BASE_MUST_BE_2_AND_36_OR_0);
            }
            notSimpleDecimalLiteralProfile.enter(inliningTarget);
            PythonContext context = PythonContext.get(inliningTarget);
            Object value = stringToIntInternal(inliningTarget, number, base, context);
            if (value == null) {
                invalidValueProfile.enter(inliningTarget);
                Object repr;
                if (originalBytes == null) {
                    repr = stringReprNode.execute(numberTs);
                } else {
                    repr = bytesReprNode.execute(inliningTarget, PFactory.createBytes(context.getLanguage(inliningTarget), originalBytes, originalBytesLen));
                }
                throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.INVALID_LITERAL_FOR_INT_WITH_BASE, base, repr);
            }
            return value;
        }

        @TruffleBoundary
        private static Object stringToIntInternal(Node inliningTarget, String str, int possibleBase, PythonContext context) {
            int base = possibleBase;
            int b = 0;
            int e = str.length();

            // Py_UNICODE_ISSPACE / str.isspace, not Java Character.isWhitespace
            while (b < e && StringUtils.isSpace(str.charAt(b))) {
                b++;
            }

            while (e > b && StringUtils.isSpace(str.charAt(e - 1))) {
                e--;
            }

            boolean acceptUnderscore = false;
            boolean raiseIfNotZero = false;
            char sign = 0;
            if (b < e) {
                sign = str.charAt(b);
                if (sign == '-' || sign == '+') {
                    b++;
                }

                if (b < e && str.charAt(b) == '0') {
                    char next = b + 1 < e ? Character.toUpperCase(str.charAt(b + 1)) : '?';
                    if (base == 0) {
                        if (next == 'X') {
                            base = 16;
                        } else if (next == 'O') {
                            base = 8;
                        } else if (next == 'B') {
                            base = 2;
                        } else {
                            raiseIfNotZero = true;
                        }
                    }
                    if (base == 16 && next == 'X' || base == 8 && next == 'O' || base == 2 && next == 'B') {
                        b += 2;
                        acceptUnderscore = true;
                    }
                }
            }

            if (base == 0) {
                base = 10;
            }

            int leafDigits = LEAF_DIGITS[base];
            int totalDigits = 0;
            int nonZeroDigits = 0;
            int firstNonZeroPos = -1;
            int firstNonZeroDigit = 0;
            long smallAcc = 0;

            for (int i = b; i < e; i++) {
                char c = str.charAt(i);
                if (c == '_') {
                    if (!acceptUnderscore || i == e - 1) {
                        return null;
                    }
                    acceptUnderscore = false;
                } else {
                    acceptUnderscore = true;
                    int d = Character.digit(c, base);
                    if (d == -1) {
                        return null;
                    }
                    totalDigits++;
                    if (firstNonZeroPos < 0) {
                        if (d != 0) {
                            firstNonZeroPos = i;
                            firstNonZeroDigit = d;
                            nonZeroDigits = 1;
                            smallAcc = d;
                        }
                    } else {
                        nonZeroDigits++;
                        if (nonZeroDigits <= leafDigits) {
                            smallAcc = smallAcc * base + d;
                        }
                    }
                }
            }

            if (totalDigits == 0) {
                return null;
            }

            checkMaxDigits(inliningTarget, context, totalDigits, base);

            if (nonZeroDigits == 0) {
                return 0;
            }
            if (raiseIfNotZero) {
                return null;
            }

            boolean negative = sign == '-';
            if (nonZeroDigits <= leafDigits) {
                long signed = negative ? -smallAcc : smallAcc;
                if (PInt.isIntRange(signed)) {
                    return (int) signed;
                }
                return signed;
            }

            BigInteger bi;
            if ((base & (base - 1)) == 0) {
                bi = parsePowerOfTwo(inliningTarget, str, firstNonZeroPos, e, nonZeroDigits, firstNonZeroDigit, base, negative);
            } else {
                bi = parseDivideAndConquer(inliningTarget, str, firstNonZeroPos, e, nonZeroDigits, base, negative);
            }

            if (bi.bitLength() < 63 || (bi.bitLength() == 63 && negative && bi.equals(BigInteger.valueOf(Long.MIN_VALUE)))) {
                long signed = bi.longValue();
                if (PInt.isIntRange(signed)) {
                    return (int) signed;
                }
                return signed;
            }
            return PFactory.createInt(context.getLanguage(), bi);
        }

        @TruffleBoundary
        private static BigInteger parsePowerOfTwo(Node inliningTarget, String str, int firstNonZeroPos, int end, int nonZeroDigits, int firstNonZeroDigit, int base, boolean negative) {
            int bitsPerDigit = Integer.numberOfTrailingZeros(base);
            int topBits = Integer.SIZE - Integer.numberOfLeadingZeros(firstNonZeroDigit);
            long totalBits = (long) (nonZeroDigits - 1) * bitsPerDigit + topBits;
            long byteLenLong = (totalBits + 7) >>> 3;
            if (byteLenLong > PythonUtils.MAX_ARRAY_SIZE || !PythonUtils.canAllocateArrayBytes(byteLenLong)) {
                throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.MemoryError);
            }
            int byteLen = (int) byteLenLong;
            byte[] mag;
            try {
                mag = new byte[byteLen];
            } catch (OutOfMemoryError oom) {
                throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.MemoryError);
            }
            int bitBuf = 0;
            int bitCount = 0;
            int byteIdx = byteLen - 1;
            for (int i = end - 1; i >= firstNonZeroPos; i--) {
                char c = str.charAt(i);
                if (c == '_') {
                    continue;
                }
                int d = Character.digit(c, base);
                bitBuf |= d << bitCount;
                bitCount += bitsPerDigit;
                if (bitCount >= Byte.SIZE) {
                    mag[byteIdx--] = (byte) bitBuf;
                    bitBuf >>>= Byte.SIZE;
                    bitCount -= Byte.SIZE;
                }
            }
            if (byteIdx >= 0) {
                assert byteIdx == 0 && bitBuf > 0;
                mag[0] = (byte) bitBuf;
            } else {
                assert byteIdx == -1 && bitBuf == 0;
            }
            return new BigInteger(negative ? -1 : 1, mag);
        }

        @TruffleBoundary
        private static BigInteger parseDivideAndConquer(Node inliningTarget, String str, int firstNonZeroPos, int end, int nonZeroDigits, int base, boolean negative) {
            if (!PythonUtils.canAllocateArrayBytes(nonZeroDigits)) {
                throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.MemoryError);
            }
            byte[] digits;
            try {
                digits = new byte[nonZeroDigits];
            } catch (OutOfMemoryError oom) {
                throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.MemoryError);
            }
            int idx = 0;
            for (int i = firstNonZeroPos; i < end; i++) {
                char c = str.charAt(i);
                if (c != '_') {
                    digits[idx++] = (byte) Character.digit(c, base);
                }
            }
            assert idx == nonZeroDigits;

            int leafDigits = LEAF_DIGITS[base];
            int maxLevels = 0;
            while ((leafDigits << maxLevels) < nonZeroDigits && (leafDigits << maxLevels) > 0) {
                maxLevels++;
            }
            BigInteger[] powers = new BigInteger[maxLevels];
            if (maxLevels > 0) {
                powers[0] = BigInteger.valueOf(RADIX_POW[base]);
                for (int k = 1; k < maxLevels; k++) {
                    powers[k] = powers[k - 1].multiply(powers[k - 1]);
                }
            }
            BigInteger mag = parseRange(digits, 0, nonZeroDigits, base, leafDigits, powers, maxLevels - 1);
            return negative ? mag.negate() : mag;
        }

        @TruffleBoundary
        private static BigInteger parseRange(byte[] digits, int lo, int hi, int base, int leafDigits, BigInteger[] powers, int maxLevel) {
            int len = hi - lo;
            if (len <= leafDigits) {
                long val = 0;
                for (int i = lo; i < hi; i++) {
                    val = val * base + digits[i];
                }
                return val == 0 ? BigInteger.ZERO : BigInteger.valueOf(val);
            }
            int k = maxLevel;
            while ((leafDigits << k) >= len) {
                k--;
            }
            int splitRight = leafDigits << k;
            int mid = hi - splitRight;
            BigInteger high = parseRange(digits, lo, mid, base, leafDigits, powers, k);
            BigInteger low = parseRange(digits, mid, hi, base, leafDigits, powers, k - 1);
            if (high.signum() == 0) {
                return low;
            }
            BigInteger shifted = high.multiply(powers[k]);
            return low.signum() == 0 ? shifted : shifted.add(low);
        }

        private static void checkMaxDigits(Node inliningTarget, PythonContext context, int digits, int base) {
            if (digits > SysModuleBuiltins.INT_MAX_STR_DIGITS_THRESHOLD && Integer.bitCount(base) != 1) {
                int maxDigits = context.getIntMaxStrDigits();
                if (maxDigits > 0 && digits > maxDigits) {
                    throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.EXCEEDS_THE_LIMIT_FOR_INTEGER_STRING_CONVERSION_D, maxDigits,
                                    digits);
                }
            }
        }
    }

    @NeverDefault
    public static PyLongFromUnicodeObject create() {
        return PyLongFromUnicodeObjectNodeGen.create();
    }
}
