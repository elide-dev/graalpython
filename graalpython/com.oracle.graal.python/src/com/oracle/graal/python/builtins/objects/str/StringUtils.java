/*
 * Copyright (c) 2019, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.builtins.objects.str;

import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;
import static com.oracle.truffle.api.CompilerDirectives.shouldNotReachHere;

import java.util.Iterator;
import java.util.Locale;

import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.shadowed.com.ibm.icu.lang.UCharacter;
import org.graalvm.shadowed.com.ibm.icu.lang.UCharacterCategory;
import org.graalvm.shadowed.com.ibm.icu.lang.UProperty;
import org.graalvm.shadowed.com.ibm.icu.util.ValueIterator;

import com.oracle.graal.python.util.ArrayBuilder;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.graal.python.util.TwoWaySearch;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.strings.TruffleStringBuilder;
import com.oracle.truffle.api.strings.TruffleStringBuilder.AppendCodePointNode;
import com.oracle.truffle.api.strings.TruffleStringBuilder.AppendLongNumberNode;
import com.oracle.truffle.api.strings.TruffleStringBuilder.AppendStringNode;
import com.oracle.truffle.api.strings.TruffleStringBuilderUTF32;
import com.oracle.truffle.api.strings.TruffleStringIterator;
import com.oracle.truffle.regex.chardata.UnicodeCharacterAliases;

public final class StringUtils {

    public enum StripKind {
        LEFT,
        RIGHT,
        BOTH
    }

    /**
     * corresponds to {@code unicodeobject.c:_Py_ascii_whitespace}
     */
    private static final int[] ASCII_WHITESPACE = {
                    0, 0, 0, 0, 0, 0, 0, 0,
                    /* case 0x0009: * CHARACTER TABULATION */
                    /* case 0x000A: * LINE FEED */
                    /* case 0x000B: * LINE TABULATION */
                    /* case 0x000C: * FORM FEED */
                    /* case 0x000D: * CARRIAGE RETURN */
                    0, 1, 1, 1, 1, 1, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    /* case 0x001C: * FILE SEPARATOR */
                    /* case 0x001D: * GROUP SEPARATOR */
                    /* case 0x001E: * RECORD SEPARATOR */
                    /* case 0x001F: * UNIT SEPARATOR */
                    0, 0, 0, 0, 1, 1, 1, 1,
                    /* case 0x0020: * SPACE */
                    1, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,

                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0, 0, 0
    };

    public static boolean isUnicodeWhitespace(int ch) {
        switch (ch) {
            case 0x0009:
            case 0x000A:
            case 0x000B:
            case 0x000C:
            case 0x000D:
            case 0x001C:
            case 0x001D:
            case 0x001E:
            case 0x001F:
            case 0x0020:
            case 0x0085:
            case 0x00A0:
            case 0x1680:
            case 0x2000:
            case 0x2001:
            case 0x2002:
            case 0x2003:
            case 0x2004:
            case 0x2005:
            case 0x2006:
            case 0x2007:
            case 0x2008:
            case 0x2009:
            case 0x200A:
            case 0x2028:
            case 0x2029:
            case 0x202F:
            case 0x205F:
            case 0x3000:
                return true;
            default:
                return false;
        }
    }

    public static boolean isSpace(int ch) {
        if (ch < 128) {
            return ASCII_WHITESPACE[ch] == 1;
        }
        return isUnicodeWhitespace(ch);
    }

    public static TruffleString strip(TruffleString str, StripKind stripKind, TruffleString.CodePointLengthNode codePointLengthNode, TruffleString.CodePointAtIndexUTF32Node codePointAtIndexNode,
                    TruffleString.SubstringNode substringNode) {
        int i = 0;
        int len = codePointLengthNode.execute(str, TS_ENCODING);
        if (stripKind != StripKind.RIGHT) {
            while (i < len) {
                int cp = codePointAtIndexNode.execute(str, i);
                if (!isSpace(cp)) {
                    break;
                }
                i++;
            }
        }

        int j = len;
        if (stripKind != StripKind.LEFT) {
            j--;
            while (j >= i) {
                int cp = codePointAtIndexNode.execute(str, j);
                if (!isSpace(cp)) {
                    break;
                }
                j--;
            }
            j++;
        }

        LoopNode.reportLoopCount(substringNode, len - j + i);
        return substringNode.execute(str, i, j - i, TS_ENCODING, false);
    }

    public static TruffleString strip(TruffleString str, TruffleString chars, StripKind stripKind, TruffleString.CodePointLengthNode codePointLengthNode,
                    TruffleString.CodePointAtIndexUTF32Node codePointAtIndexNode, TruffleString.IndexOfCodePointNode indexOfCodePointNode, TruffleString.SubstringNode substringNode) {
        int i = 0;
        int len = codePointLengthNode.execute(str, TS_ENCODING);
        int charsLen = codePointLengthNode.execute(chars, TS_ENCODING);
        // TODO: cpython uses a bloom filter for to skip chars that are not in the sep list:
        // to avoid the linear search in chars
        if (stripKind != StripKind.RIGHT) {
            while (i < len) {
                int cp = codePointAtIndexNode.execute(str, i);
                if (indexOfCodePointNode.execute(chars, cp, 0, charsLen, TS_ENCODING) < 0) {
                    break;
                }
                i++;
            }
        }

        int j = len;
        if (stripKind != StripKind.LEFT) {
            j--;
            while (j >= i) {
                int cp = codePointAtIndexNode.execute(str, j);
                if (indexOfCodePointNode.execute(chars, cp, 0, charsLen, TS_ENCODING) < 0) {
                    break;
                }
                j--;
            }
            j++;
        }

        LoopNode.reportLoopCount(substringNode, len - j + i);
        return substringNode.execute(str, i, j - i, TS_ENCODING, false);
    }

    @TruffleBoundary
    public static boolean isPrintable(int codepoint) {
        // ICU's definition of printability is different from CPython, so we cannot use
        // UCharacter.isPrintable
        int category = UCharacter.getType(codepoint);
        switch (category) {
            case UCharacterCategory.CONTROL:
            case UCharacterCategory.FORMAT:
            case UCharacterCategory.SURROGATE:
            case UCharacterCategory.PRIVATE_USE:
            case UCharacterCategory.UNASSIGNED:
            case UCharacterCategory.LINE_SEPARATOR:
            case UCharacterCategory.PARAGRAPH_SEPARATOR:
                return false;
            case UCharacterCategory.SPACE_SEPARATOR:
                return codepoint == ' ';
        }
        return true;
    }

    @TruffleBoundary
    public static String toLowerCase(String self) {
        return UCharacter.toLowerCase(Locale.ROOT, self);
    }

    @TruffleBoundary
    public static String toUpperCase(String str) {
        return UCharacter.toUpperCase(Locale.ROOT, str);
    }

    @TruffleBoundary
    public static boolean isAlnum(int codePoint) {
        if (UCharacter.isLetter(codePoint) || UCharacter.isDigit(codePoint) || UCharacter.hasBinaryProperty(codePoint, UProperty.NUMERIC_TYPE)) {
            return true;
        }
        int numericType = UCharacter.getIntPropertyValue(codePoint, UProperty.NUMERIC_TYPE);
        return numericType == UCharacter.NumericType.DECIMAL || numericType == UCharacter.NumericType.DIGIT || numericType == UCharacter.NumericType.NUMERIC;
    }

    @TruffleBoundary(allowInlining = true)
    public static String toString(StringBuilder sb) {
        return sb.toString();
    }

    public static int compareStrings(TruffleString a, TruffleString b, TruffleString.CompareIntsUTF32Node compareIntsUTF32Node) {
        assert TS_ENCODING == TruffleString.Encoding.UTF_32;
        return compareIntsUTF32Node.execute(a, b);
    }

    @TruffleBoundary(allowInlining = true)
    public static int compareStringsUncached(TruffleString a, TruffleString b) {
        return compareStrings(a, b, TruffleString.CompareIntsUTF32Node.getUncached());
    }

    /**
     * Python identifiers are defined to start with an XID_Start or '_' character, followed by any
     * number of XID_Continue characters. Python keywords are not treated in a special way, so they
     * are identifiers as well.
     */
    @GenerateUncached
    @GenerateInline
    @GenerateCached(value = false)
    public abstract static class IsIdentifierNode extends Node {

        public abstract boolean execute(Node inliningTarget, TruffleString str);

        @Specialization
        static boolean doString(Node inliningTarget, TruffleString str,
                        @Cached TruffleString.CreateCodePointIteratorNode createCodePointIteratorNode,
                        @Cached TruffleStringIterator.NextNode nextNode) {
            if (str.isEmpty()) {
                return false;
            }
            TruffleStringIterator it = createCodePointIteratorNode.execute(str, TS_ENCODING);
            int c = nextNode.execute(it, TS_ENCODING);
            if (c != '_' && !isIdentifierStart(c)) {
                return false;
            }
            int loopCount = 0;
            try {
                while (it.hasNext()) {
                    TruffleSafepoint.poll(inliningTarget);
                    if (CompilerDirectives.hasNextTier() && loopCount < Integer.MAX_VALUE) {
                        loopCount++;
                    }
                    c = nextNode.execute(it, TS_ENCODING);
                    if (!isIdentifierPart(c)) {
                        return false;
                    }
                }
            } finally {
                LoopNode.reportLoopCount(inliningTarget, loopCount);
            }
            return true;
        }

        @TruffleBoundary
        static boolean isIdentifierStart(int codePoint) {
            return UCharacter.hasBinaryProperty(codePoint, UProperty.XID_START);
        }

        @TruffleBoundary
        static boolean isIdentifierPart(int codePoint) {
            return UCharacter.hasBinaryProperty(codePoint, UProperty.XID_CONTINUE);
        }
    }

    @TruffleBoundary
    public static TruffleString joinUncached(TruffleString delimiter, Iterable<TruffleString> values) {
        Iterator<TruffleString> it = values.iterator();
        if (!it.hasNext()) {
            return TS_ENCODING.getEmpty();
        }
        TruffleString first = it.next();
        if (!it.hasNext()) {
            return first;
        }
        TruffleStringBuilderUTF32 sb = TruffleStringBuilder.createUTF32();
        sb.appendStringUncached(first);
        while (it.hasNext()) {
            sb.appendStringUncached(delimiter);
            sb.appendStringUncached(it.next());
        }
        return sb.toStringUncached();
    }

    private static final int TWO_WAY_MIN_SUB_LEN = 32;
    private static final int TWO_WAY_MIN_HAYSTACK_LEN = 64;

    public static int indexOf(TruffleString self, TruffleString sub, int cpStart, int cpEnd, int subLen, TruffleString.IndexOfStringNode indexOfStringNode) {
        int span = cpEnd - cpStart;
        if (subLen >= TWO_WAY_MIN_SUB_LEN && span >= TWO_WAY_MIN_HAYSTACK_LEN) {
            return span < subLen ? -1 : TwoWaySearch.indexOf(self, cpStart, cpEnd, sub, subLen);
        }
        return indexOfStringNode.execute(self, sub, cpStart, cpEnd, TS_ENCODING);
    }

    public static int lastIndexOf(TruffleString self, TruffleString sub, int cpStart, int cpEnd, int subLen, TruffleString.LastIndexOfStringNode lastIndexOfStringNode) {
        int span = cpEnd - cpStart;
        if (subLen >= TWO_WAY_MIN_SUB_LEN && span >= TWO_WAY_MIN_HAYSTACK_LEN) {
            return span < subLen ? -1 : TwoWaySearch.lastIndexOf(self, cpStart, cpEnd, sub, subLen);
        }
        return lastIndexOfStringNode.execute(self, sub, cpEnd, cpStart, TS_ENCODING);
    }

    public static TruffleString[] split(TruffleString s, TruffleString sep, TruffleString.CodePointLengthNode codePointLengthNode, TruffleString.IndexOfStringNode indexOfStringNode,
                    TruffleString.SubstringNode substringNode, TruffleString.EqualNode eqNode) {
        int selfLen = codePointLengthNode.execute(s, TS_ENCODING);
        int lastEnd = 0;
        int sepLen = codePointLengthNode.execute(sep, TS_ENCODING);
        if (selfLen == sepLen && eqNode.execute(s, sep, TS_ENCODING)) {
            return PythonUtils.EMPTY_TRUFFLESTRING_ARRAY;
        }
        ArrayBuilder<TruffleString> l = new ArrayBuilder<>();
        while (lastEnd < selfLen) {
            int nextIndex = indexOf(s, sep, lastEnd, selfLen, sepLen, indexOfStringNode);
            if (nextIndex < 0) {
                break;
            }
            l.add(substringNode.execute(s, lastEnd, nextIndex - lastEnd, TS_ENCODING, false));
            lastEnd = nextIndex + sepLen;
        }
        LoopNode.reportLoopCount(substringNode, l.size());
        l.add(substringNode.execute(s, lastEnd, selfLen - lastEnd, TS_ENCODING, false));
        return l.toArray(new TruffleString[l.size()]);
    }

    @TruffleBoundary
    public static TruffleString cat(TruffleString arg1, TruffleString arg2) {
        return arg1.concatUncached(arg2, TS_ENCODING, false);
    }

    @TruffleBoundary
    public static TruffleString cat(TruffleString... args) {
        if (args.length == 2) {
            return args[0].concatUncached(args[1], TS_ENCODING, false);
        }
        TruffleStringBuilderUTF32 sb = TruffleStringBuilder.createUTF32();
        for (TruffleString arg : args) {
            sb.appendStringUncached(arg);
        }
        return sb.toStringUncached();
    }

    /**
     * Helper node for formatting simple strings, e.g. in {@code __repr__}. Basically just a
     * convenient way of using {@link TruffleStringBuilder}. The only supported directives are:
     * <ul>
     * <li>{@code %%} - replaced by a single {@code '%'}</li>
     * <li>{@code %s} - {@linkplain AppendStringNode replaced} by the next argument, which must be a
     * {@link TruffleString} or {@link String}</li>
     * <li>{@code %c} - {@linkplain AppendCodePointNode replaced} by a single codepoint, the
     * argument must be an {@code int} or {@code char}</li>
     * <li>{@code %d} - {@linkplain AppendLongNumberNode replaced} by the decimal representation of
     * the next argument, which must be an <code>int</code> or <code>long</code></li>
     * </ul>
     */
    @GenerateUncached
    @GenerateInline(false)       // footprint reduction 56 -> 37
    public abstract static class SimpleTruffleStringFormatNode extends Node {

        public final TruffleString format(TruffleString format, Object... args) {
            return executeInternal(format, args);
        }

        public final TruffleString format(String format, Object... args) {
            return executeInternal(format, args);
        }

        abstract TruffleString executeInternal(TruffleString format, Object[] args);

        abstract TruffleString executeInternal(String format, Object[] args);

        @Specialization
        TruffleString doTruffleString(TruffleString format, Object[] args,
                        @Shared("sbToString") @Cached TruffleStringBuilder.ToStringNode toStringNode,
                        @Shared("appendSubstr") @Cached TruffleStringBuilder.AppendSubstringByteIndexNode appendSubstringByteIndexNode,
                        @Shared("appendCP") @Cached TruffleStringBuilder.AppendCodePointNode appendCodePointNode,
                        @Shared("appendStr") @Cached TruffleStringBuilder.AppendStringNode appendStringNode,
                        @Shared("appendLong") @Cached TruffleStringBuilder.AppendLongNumberNode appendLongNumberNode,
                        @Shared("byteIndexOfCodePoint") @Cached TruffleString.ByteIndexOfCodePointNode byteIndexOfCodePointNode,
                        @Shared("cpAtByteIndex") @Cached TruffleString.CodePointAtByteIndexNode codePointAtByteIndexNode,
                        @Shared("byteLenOfCP") @Cached TruffleString.ByteLengthOfCodePointNode byteLengthOfCodePointNode,
                        @Shared("js2ts") @Cached TruffleString.FromJavaStringNode fromJavaStringNode) {
            TruffleStringBuilderUTF32 sb = TruffleStringBuilder.createUTF32();
            int i = 0;
            int len = format.byteLength(TS_ENCODING);
            int nextArg = 0;
            int loopCount = 0;
            try {
                while (i < len) {
                    TruffleSafepoint.poll(this);
                    if (CompilerDirectives.hasNextTier() && loopCount < Integer.MAX_VALUE) {
                        loopCount++;
                    }
                    int j = byteIndexOfCodePointNode.execute(format, '%', i, len, TS_ENCODING);
                    if (j < 0) {
                        break;
                    }
                    appendSubstringByteIndexNode.execute(sb, format, i, j - i);
                    i = j;
                    i += byteLengthOfCodePointNode.execute(format, i, TS_ENCODING);
                    if (i >= len) {
                        throw shouldNotReachHere("Truncated format directive");
                    }
                    int c = codePointAtByteIndexNode.execute(format, i, TS_ENCODING);
                    i += byteLengthOfCodePointNode.execute(format, i, TS_ENCODING);
                    switch (c) {
                        case '%':
                            appendCodePointNode.execute(sb, '%', 1, true);
                            break;
                        case 's':
                            appendStringNode.execute(sb, asString(fetchArg(args, nextArg++), fromJavaStringNode));
                            break;
                        case 'c':
                            appendCodePointNode.execute(sb, asCodePoint(fetchArg(args, nextArg++)), 1, true);
                            break;
                        case 'd':
                            appendLongNumberNode.execute(sb, asLong(fetchArg(args, nextArg++)));
                            break;
                        default:
                            throw shouldNotReachHere("Invalid format directive");
                    }
                }
            } finally {
                LoopNode.reportLoopCount(this, loopCount);
            }
            if (nextArg != args.length) {
                throw shouldNotReachHere("Extra unprocessed arguments");
            }
            if (i < len) {
                appendSubstringByteIndexNode.execute(sb, format, i, len - i);
            }
            return toStringNode.execute(sb);
        }

        @Specialization
        TruffleString doJavaString(String format, Object[] args,
                        @Shared("sbToString") @Cached TruffleStringBuilder.ToStringNode toStringNode,
                        @Shared("appendSubstr") @Cached TruffleStringBuilder.AppendSubstringByteIndexNode appendSubstringByteIndexNode,
                        @Shared("appendCP") @Cached TruffleStringBuilder.AppendCodePointNode appendCodePointNode,
                        @Shared("appendStr") @Cached TruffleStringBuilder.AppendStringNode appendStringNode,
                        @Shared("appendLong") @Cached TruffleStringBuilder.AppendLongNumberNode appendLongNumberNode,
                        @Shared("byteIndexOfCodePoint") @Cached TruffleString.ByteIndexOfCodePointNode byteIndexOfCodePointNode,
                        @Shared("cpAtByteIndex") @Cached TruffleString.CodePointAtByteIndexNode codePointAtByteIndexNode,
                        @Shared("byteLenOfCP") @Cached TruffleString.ByteLengthOfCodePointNode byteLengthOfCodePointNode,
                        @Shared("js2ts") @Cached TruffleString.FromJavaStringNode fromJavaStringNode) {
            return doTruffleString(fromJavaStringNode.execute(format, TS_ENCODING), args, toStringNode, appendSubstringByteIndexNode, appendCodePointNode, appendStringNode, appendLongNumberNode,
                            byteIndexOfCodePointNode, codePointAtByteIndexNode, byteLengthOfCodePointNode, fromJavaStringNode);
        }

        private static Object fetchArg(Object[] args, int nextArg) {
            if (nextArg >= args.length) {
                throw shouldNotReachHere("Not enough arguments for formatting");
            }
            return args[nextArg];
        }

        private static TruffleString asString(Object arg, TruffleString.FromJavaStringNode fromJavaStringNode) {
            if (arg instanceof TruffleString) {
                return (TruffleString) arg;
            }
            if (arg instanceof String) {
                return fromJavaStringNode.execute((String) arg, TS_ENCODING);
            }
            throw shouldNotReachHere("Expected a string argument");
        }

        private static long asLong(Object arg) {
            if (arg instanceof Long) {
                return (Long) arg;
            }
            if (arg instanceof Integer) {
                return (Integer) arg;
            }
            throw shouldNotReachHere("Expected an int or long argument");
        }

        private static int asCodePoint(Object arg) {
            if (arg instanceof Integer) {
                return (Integer) arg;
            }
            if (arg instanceof Character) {
                return (Character) arg;
            }
            throw shouldNotReachHere("Expected an int or char argument");
        }

        @TruffleBoundary
        public static SimpleTruffleStringFormatNode getUncached() {
            return StringUtilsFactory.SimpleTruffleStringFormatNodeGen.getUncached();
        }
    }

    @TruffleBoundary
    public static TruffleString simpleTruffleStringFormatUncached(TruffleString format, Object... args) {
        return SimpleTruffleStringFormatNode.getUncached().format(format, args);
    }

    @TruffleBoundary
    public static TruffleString simpleTruffleStringFormatUncached(String format, Object... args) {
        return SimpleTruffleStringFormatNode.getUncached().format(format, args);
    }

    private static final int MAX_CHARACTER_NAME_LENGTH = 256;

    @TruffleBoundary
    public static int getCodePoint(String characterName) {
        // CPython's logic for resolving character names handles:
        // 1) Hangul Syllables in region AC00-D7A3 and algorithmic hex-derived ranges (CJK, Tangut,
        // Egyptian Hieroglyphs, Khitan Small Script, Nushu)
        // 2) All aliases as given in NameAliases.txt
        // 3) Explicit character names as given in UnicodeData.txt
        // Avoid UCharacter.getCharFromName, which linearly decompresses and scans all ~1,400 ICU4J
        // 32-entry character name groups (~35,000 names) on every call.
        String normalizedName = normalizeCharacterName(characterName);
        if (normalizedName == null) {
            return -1;
        }
        int algorithmic = UnicodeNameIndex.lookupAlgorithmic(normalizedName);
        if (algorithmic != UnicodeNameIndex.NOT_ALGORITHMIC) {
            return algorithmic;
        }
        Integer alias = UnicodeCharacterAliases.CHARACTER_ALIASES.get(normalizedName);
        if (alias != null) {
            return alias.intValue();
        }
        return getUnicodeNameIndex().lookup(normalizedName);
    }

    // Native Image initializes this holder at run time, after ICU becomes available.
    private static final class UnicodeNameIndexHolder {
        static final UnicodeNameIndex INSTANCE = UnicodeNameIndex.build();
    }

    private static UnicodeNameIndex getUnicodeNameIndex() {
        return ImageInfo.inImageBuildtimeCode() ? UnicodeNameIndex.build() : UnicodeNameIndexHolder.INSTANCE;
    }

    /**
     * Normalizes an ASCII Unicode character name to uppercase without allocating when the input is
     * already uppercase, or returns {@code null} if empty, overlong, or containing characters
     * outside the normative Unicode character name alphabet {@code [A-Z0-9 -]}.
     */
    private static String normalizeCharacterName(String name) {
        if (name == null) {
            return null;
        }
        int len = name.length();
        if (len == 0 || len > MAX_CHARACTER_NAME_LENGTH) {
            return null;
        }
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            if ((c >= 'A' && c <= 'Z') || c == ' ' || c == '-' || (c >= '0' && c <= '9')) {
                continue;
            }
            if (c >= 'a' && c <= 'z') {
                return normalizeCharacterNameLower(name, i, len);
            }
            return null;
        }
        return name;
    }

    private static String normalizeCharacterNameLower(String name, int firstLower, int len) {
        char[] chars = new char[len];
        name.getChars(0, firstLower, chars, 0);
        for (int i = firstLower; i < len; i++) {
            char c = name.charAt(i);
            if (c >= 'a' && c <= 'z') {
                chars[i] = (char) (c - ('a' - 'A'));
            } else if ((c >= 'A' && c <= 'Z') || c == ' ' || c == '-' || (c >= '0' && c <= '9')) {
                chars[i] = c;
            } else {
                return null;
            }
        }
        return new String(chars);
    }

    private static final class UnicodeNameIndex {
        static final int NOT_ALGORITHMIC = -2;

        private static final String PREFIX_CJK_UNIFIED = "CJK UNIFIED IDEOGRAPH-";
        private static final String PREFIX_CJK_COMPAT = "CJK COMPATIBILITY IDEOGRAPH-";
        private static final String PREFIX_HANGUL = "HANGUL SYLLABLE ";
        private static final String PREFIX_TANGUT = "TANGUT IDEOGRAPH-";
        private static final String PREFIX_EGYPTIAN = "EGYPTIAN HIEROGLYPH-";
        private static final String PREFIX_KHITAN = "KHITAN SMALL SCRIPT CHARACTER-";
        private static final String PREFIX_NUSHU = "NUSHU CHARACTER-";

        // Sorted inclusive [start, end] ranges skipped when populating the explicit name hash table
        // (algorithmic prefixes + surrogates/BMP PUA; Planes 15-16 >= 0xF0000 have no names).
        private static final int[] SKIP_RANGES = {
                        0x3400, 0x4DBF,
                        0x4E00, 0x9FFF,
                        0xAC00, 0xD7A3,
                        0xD800, 0xFA6D,
                        0xFA70, 0xFAD9,
                        0x13460, 0x143FA,
                        0x17000, 0x187FF,
                        0x18B00, 0x18CD5,
                        0x18CFF, 0x18CFF,
                        0x18D00, 0x18D1E,
                        0x1B170, 0x1B2FB,
                        0x20000, 0x2A6DF,
                        0x2A700, 0x2B81D,
                        0x2B820, 0x2CEAD,
                        0x2CEB0, 0x2EBE0,
                        0x2EBF0, 0x2EE5D,
                        0x2F800, 0x2FA1D,
                        0x30000, 0x3134A,
                        0x31350, 0x33479,
        };

        private final String[] keys;
        private final int[] codePoints;
        private final int shift;

        private UnicodeNameIndex(String[] keys, int[] codePoints, int shift) {
            this.keys = keys;
            this.codePoints = codePoints;
            this.shift = shift;
        }

        private static int slot(String key, int shift) {
            return (key.hashCode() * 0x9E3779B9) >>> shift;
        }

        static UnicodeNameIndex build() {
            int capacity = 1 << 16; // 65,536 slots (~53% load for ~34.6k explicit names)
            int shift = 32 - 16;
            int mask = capacity - 1;
            int maxLoad = (capacity * 7) / 10;
            String[] keys = new String[capacity];
            int[] codePoints = new int[capacity];
            int size = 0;

            ValueIterator it = UCharacter.getNameIterator();
            ValueIterator.Element elem = new ValueIterator.Element();
            int rangeStart = 0x0020;
            for (int i = 0; i <= SKIP_RANGES.length; i += 2) {
                int rangeLimit = (i < SKIP_RANGES.length) ? SKIP_RANGES[i] : 0xF0000;
                if (rangeStart < rangeLimit) {
                    it.setRange(rangeStart, rangeLimit);
                    while (it.next(elem)) {
                        String name = (String) elem.value;
                        int cp = elem.integer;
                        if (size >= maxLoad) {
                            capacity <<= 1;
                            shift--;
                            mask = capacity - 1;
                            maxLoad = (capacity * 7) / 10;
                            String[] newKeys = new String[capacity];
                            int[] newCps = new int[capacity];
                            for (int j = 0; j < keys.length; j++) {
                                String k = keys[j];
                                if (k != null) {
                                    int idx = slot(k, shift);
                                    while (newKeys[idx] != null) {
                                        idx = (idx + 1) & mask;
                                    }
                                    newKeys[idx] = k;
                                    newCps[idx] = codePoints[j];
                                }
                            }
                            keys = newKeys;
                            codePoints = newCps;
                        }
                        int idx = slot(name, shift);
                        while (keys[idx] != null) {
                            idx = (idx + 1) & mask;
                        }
                        keys[idx] = name;
                        codePoints[idx] = cp;
                        size++;
                    }
                }
                if (i < SKIP_RANGES.length) {
                    rangeStart = SKIP_RANGES[i + 1] + 1;
                }
            }
            return new UnicodeNameIndex(keys, codePoints, shift);
        }

        int lookup(String normalizedName) {
            String[] ks = this.keys;
            int mask = ks.length - 1;
            int idx = slot(normalizedName, this.shift);
            while (true) {
                String k = ks[idx];
                if (k == null) {
                    return -1;
                }
                if (k.equals(normalizedName)) {
                    return this.codePoints[idx];
                }
                idx = (idx + 1) & mask;
            }
        }

        static int lookupAlgorithmic(String name) {
            switch (name.charAt(0)) {
                case 'C':
                    if (name.startsWith(PREFIX_CJK_UNIFIED)) {
                        int cp = parseCanonicalHex(name, PREFIX_CJK_UNIFIED.length());
                        if (cp < 0) {
                            return -1;
                        }
                        if (isKnownCjkUnifiedIdeograph(cp) && UCharacter.getType(cp) != UCharacter.UNASSIGNED) {
                            return cp;
                        }
                        return matchesIcuName(cp, name) ? cp : -1;
                    }
                    if (name.startsWith(PREFIX_CJK_COMPAT)) {
                        int cp = parseCanonicalHex(name, PREFIX_CJK_COMPAT.length());
                        if (cp < 0) {
                            return -1;
                        }
                        if (isKnownCjkCompatibilityIdeograph(cp) && UCharacter.getType(cp) != UCharacter.UNASSIGNED) {
                            return cp;
                        }
                        return matchesIcuName(cp, name) ? cp : -1;
                    }
                    return NOT_ALGORITHMIC;
                case 'H':
                    if (name.startsWith(PREFIX_HANGUL)) {
                        return parseHangulSyllable(name);
                    }
                    return NOT_ALGORITHMIC;
                case 'T':
                    if (name.startsWith(PREFIX_TANGUT)) {
                        int cp = parseCanonicalHex(name, PREFIX_TANGUT.length());
                        if (cp < 0) {
                            return -1;
                        }
                        if (((cp >= 0x17000 && cp <= 0x187FF) || (cp >= 0x18D00 && cp <= 0x18D1E)) &&
                                        UCharacter.getType(cp) != UCharacter.UNASSIGNED) {
                            return cp;
                        }
                        return matchesIcuName(cp, name) ? cp : -1;
                    }
                    return NOT_ALGORITHMIC;
                case 'E':
                    if (name.startsWith(PREFIX_EGYPTIAN)) {
                        int cp = parseCanonicalHex(name, PREFIX_EGYPTIAN.length());
                        if (cp < 0) {
                            return -1;
                        }
                        if (cp >= 0x13460 && cp <= 0x143FA && UCharacter.getType(cp) != UCharacter.UNASSIGNED) {
                            return cp;
                        }
                        return matchesIcuName(cp, name) ? cp : -1;
                    }
                    return NOT_ALGORITHMIC;
                case 'K':
                    if (name.startsWith(PREFIX_KHITAN)) {
                        int cp = parseCanonicalHex(name, PREFIX_KHITAN.length());
                        if (cp < 0) {
                            return -1;
                        }
                        if (((cp >= 0x18B00 && cp <= 0x18CD5) || cp == 0x18CFF) &&
                                        UCharacter.getType(cp) != UCharacter.UNASSIGNED) {
                            return cp;
                        }
                        return matchesIcuName(cp, name) ? cp : -1;
                    }
                    return NOT_ALGORITHMIC;
                case 'N':
                    if (name.startsWith(PREFIX_NUSHU)) {
                        int cp = parseCanonicalHex(name, PREFIX_NUSHU.length());
                        if (cp < 0) {
                            return -1;
                        }
                        if (cp >= 0x1B170 && cp <= 0x1B2FB && UCharacter.getType(cp) != UCharacter.UNASSIGNED) {
                            return cp;
                        }
                        return matchesIcuName(cp, name) ? cp : -1;
                    }
                    return NOT_ALGORITHMIC;
                default:
                    return NOT_ALGORITHMIC;
            }
        }

        private static int parseCanonicalHex(String s, int start) {
            int hexLen = s.length() - start;
            if (hexLen < 4 || hexLen > 6 || s.charAt(start) == '0') {
                return -1;
            }
            int cp = 0;
            for (int i = start; i < s.length(); i++) {
                char c = s.charAt(i);
                int digit;
                if (c >= '0' && c <= '9') {
                    digit = c - '0';
                } else if (c >= 'A' && c <= 'F') {
                    digit = c - 'A' + 10;
                } else {
                    return -1;
                }
                cp = (cp << 4) | digit;
            }
            return cp <= 0x10FFFF ? cp : -1;
        }

        private static boolean isKnownCjkUnifiedIdeograph(int cp) {
            if (cp <= 0x9FFF) {
                return (cp >= 0x3400 && cp <= 0x4DBF) || cp >= 0x4E00;
            }
            if (cp < 0x20000 || cp > 0x33479) {
                return false;
            }
            return cp <= 0x2A6DF ||
                            (cp >= 0x2A700 && cp <= 0x2B81D) ||
                            (cp >= 0x2B820 && cp <= 0x2CEAD) ||
                            (cp >= 0x2CEB0 && cp <= 0x2EBE0) ||
                            (cp >= 0x2EBF0 && cp <= 0x2EE5D) ||
                            (cp >= 0x30000 && cp <= 0x3134A) ||
                            cp >= 0x31350;
        }

        private static boolean isKnownCjkCompatibilityIdeograph(int cp) {
            return (cp >= 0xF900 && cp <= 0xFA6D) ||
                            (cp >= 0xFA70 && cp <= 0xFAD9) ||
                            (cp >= 0x2F800 && cp <= 0x2FA1D);
        }

        private static boolean matchesIcuName(int cp, String normalizedName) {
            int type = UCharacter.getType(cp);
            if (type == UCharacter.UNASSIGNED || type == UCharacter.CONTROL ||
                            type == UCharacter.PRIVATE_USE || type == UCharacter.SURROGATE) {
                return false;
            }
            return normalizedName.equals(UCharacter.getName(cp));
        }

        private static boolean isHangulVowelChar(char c) {
            return c == 'A' || c == 'E' || c == 'I' || c == 'O' || c == 'U' || c == 'W' || c == 'Y';
        }

        private static int parseHangulSyllable(String s) {
            int prefixLen = PREFIX_HANGUL.length();
            int end = s.length();
            if (end <= prefixLen || end > prefixLen + 7) {
                return -1;
            }
            int vStart = prefixLen;
            while (vStart < end && !isHangulVowelChar(s.charAt(vStart))) {
                vStart++;
            }
            if (vStart == end || vStart - prefixLen > 2) {
                return -1;
            }
            int l = parseHangulLead(s, prefixLen, vStart);
            if (l < 0) {
                return -1;
            }
            int tStart = vStart + 1;
            while (tStart < end && isHangulVowelChar(s.charAt(tStart))) {
                tStart++;
            }
            if (tStart - vStart > 3 || end - tStart > 2) {
                return -1;
            }
            int v = parseHangulVowel(s, vStart, tStart);
            if (v < 0) {
                return -1;
            }
            int t = parseHangulTrail(s, tStart, end);
            if (t < 0) {
                return -1;
            }
            return 0xAC00 + ((l * 21) + v) * 28 + t;
        }

        private static int parseHangulLead(String s, int start, int end) {
            int len = end - start;
            if (len == 0) {
                return 11;
            }
            char c0 = s.charAt(start);
            if (len == 1) {
                return switch (c0) {
                    case 'G' -> 0;
                    case 'N' -> 2;
                    case 'D' -> 3;
                    case 'R' -> 5;
                    case 'M' -> 6;
                    case 'B' -> 7;
                    case 'S' -> 9;
                    case 'J' -> 12;
                    case 'C' -> 14;
                    case 'K' -> 15;
                    case 'T' -> 16;
                    case 'P' -> 17;
                    case 'H' -> 18;
                    default -> -1;
                };
            }
            if (len == 2 && s.charAt(start + 1) == c0) {
                return switch (c0) {
                    case 'G' -> 1;
                    case 'D' -> 4;
                    case 'B' -> 8;
                    case 'S' -> 10;
                    case 'J' -> 13;
                    default -> -1;
                };
            }
            return -1;
        }

        private static int parseHangulVowel(String s, int start, int end) {
            int len = end - start;
            char c0 = s.charAt(start);
            if (len == 1) {
                return switch (c0) {
                    case 'A' -> 0;
                    case 'E' -> 5;
                    case 'O' -> 8;
                    case 'U' -> 13;
                    case 'I' -> 20;
                    default -> -1;
                };
            }
            char c1 = s.charAt(start + 1);
            if (len == 2) {
                return switch (c0) {
                    case 'A' -> c1 == 'E' ? 1 : -1;
                    case 'Y' -> switch (c1) {
                        case 'A' -> 2;
                        case 'E' -> 7;
                        case 'O' -> 12;
                        case 'U' -> 17;
                        case 'I' -> 19;
                        default -> -1;
                    };
                    case 'E' -> switch (c1) {
                        case 'O' -> 4;
                        case 'U' -> 18;
                        default -> -1;
                    };
                    case 'W' -> switch (c1) {
                        case 'A' -> 9;
                        case 'E' -> 15;
                        case 'I' -> 16;
                        default -> -1;
                    };
                    case 'O' -> c1 == 'E' ? 11 : -1;
                    default -> -1;
                };
            }
            if (len == 3) {
                char c2 = s.charAt(start + 2);
                if (c0 == 'Y' && c1 == 'A' && c2 == 'E') {
                    return 3;
                }
                if (c0 == 'Y' && c1 == 'E' && c2 == 'O') {
                    return 6;
                }
                if (c0 == 'W' && c1 == 'A' && c2 == 'E') {
                    return 10;
                }
                if (c0 == 'W' && c1 == 'E' && c2 == 'O') {
                    return 14;
                }
            }
            return -1;
        }

        private static int parseHangulTrail(String s, int start, int end) {
            int len = end - start;
            if (len == 0) {
                return 0;
            }
            char c0 = s.charAt(start);
            if (len == 1) {
                return switch (c0) {
                    case 'G' -> 1;
                    case 'N' -> 4;
                    case 'D' -> 7;
                    case 'L' -> 8;
                    case 'M' -> 16;
                    case 'B' -> 17;
                    case 'S' -> 19;
                    case 'J' -> 22;
                    case 'C' -> 23;
                    case 'K' -> 24;
                    case 'T' -> 25;
                    case 'P' -> 26;
                    case 'H' -> 27;
                    default -> -1;
                };
            }
            if (len == 2) {
                char c1 = s.charAt(start + 1);
                return switch (c0) {
                    case 'G' -> c1 == 'G' ? 2 : (c1 == 'S' ? 3 : -1);
                    case 'N' -> c1 == 'J' ? 5 : (c1 == 'H' ? 6 : (c1 == 'G' ? 21 : -1));
                    case 'L' -> switch (c1) {
                        case 'G' -> 9;
                        case 'M' -> 10;
                        case 'B' -> 11;
                        case 'S' -> 12;
                        case 'T' -> 13;
                        case 'P' -> 14;
                        case 'H' -> 15;
                        default -> -1;
                    };
                    case 'B' -> c1 == 'S' ? 18 : -1;
                    case 'S' -> c1 == 'S' ? 20 : -1;
                    default -> -1;
                };
            }
            return -1;
        }
    }

    public static int codepointIndexToByteIndex(int codepointIndex) {
        assert TS_ENCODING == TruffleString.Encoding.UTF_32 : "must be adapted when switching to a different encoding";
        return codepointIndex << 2;
    }

    public static int byteIndexToCodepointIndex(int byteIndex) {
        assert TS_ENCODING == TruffleString.Encoding.UTF_32 : "must be adapted when switching to a different encoding";
        return byteIndex >> 2;
    }
}
