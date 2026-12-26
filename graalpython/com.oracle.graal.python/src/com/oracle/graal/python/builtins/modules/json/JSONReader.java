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
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.modules.SysModuleBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.common.EconomicMapStorage;
import com.oracle.graal.python.builtins.objects.common.EmptyStorage;
import com.oracle.graal.python.builtins.objects.common.HashingStorage;
import com.oracle.graal.python.builtins.objects.ints.PInt;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.runtime.sequence.storage.DoubleSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.EmptySequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.IntSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.LongSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.ObjectSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.SequenceStorage;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.object.Shape;
import com.oracle.truffle.api.strings.TruffleString;

/**
 * Parses JSON text into Python objects.
 * <p>
 * This is ordinary Java code behind a {@link TruffleBoundary}. It is a loop over many token kinds
 * that shares nothing with the calling Python code, so partial evaluation would only produce one
 * very large compilation unit whose speed depends on which documents happened to be parsed first.
 * <p>
 * The parser reads the storage of the string directly and never calls Python code. When it needs a
 * hook to be called, it returns {@link #CALL}, and continues where it stopped after
 * {@link #resume(Object)}. Positions are code point indices, like in Python.
 */
final class JSONReader extends JSONText {

    // Results of start() and resume()
    /** The document is complete, see {@link #getResult()} and {@link #position}. */
    static final int DONE = 0;
    /** The result of calling {@link #callable} with {@link #argument} is needed. */
    static final int CALL = 1;
    /** The string {@link #argument} needs to be converted to an int, subject to the digit limit. */
    static final int CONVERT_INT = 2;
    /** Not valid JSON, see {@link #errorMessage} and {@link #position}. */
    static final int ERROR = 3;
    /** There is no value at {@link #position}. */
    static final int STOP = 4;
    static final int TOO_DEEP = 5;
    // Internal states
    private static final int NEED_VALUE = 6;
    private static final int HAVE_VALUE = 7;

    static final int MAX_DEPTH = 50_000;

    private static final int UNICODE_ESCAPE = '\\' | 'u' << 8;
    private static final int UNICODE_ESCAPE_LENGTH = 6;

    // What the current container holds. Lists of numbers keep them unboxed in `numbers`.
    private static final int EMPTY = 0;
    private static final int INTS = 1;
    private static final int LONGS = 2;
    private static final int DOUBLES = 3;
    private static final int OBJECTS = 4;
    private static final int DICT = 5;

    private static final int MIN_CAPACITY = 16;
    /** A document can be small although the one before it was large. */
    private static final int MAX_INITIAL_CAPACITY = 1024;

    private static final TruffleString T_NAN = tsLiteral("NaN");
    private static final TruffleString T_INFINITY = tsLiteral("Infinity");
    private static final TruffleString T_NEGATIVE_INFINITY = tsLiteral("-Infinity");

    private static final long[] NO_NUMBERS = new long[0];
    private static final byte[] HEX_VALUES = createHexValues();

    private TruffleString string;

    // Configuration
    private boolean strict;
    private final Object objectHook;
    private final Object objectPairsHook;
    private final Object parseFloat;
    private final Object parseInt;
    private final Object parseConstant;
    private final JSONKeyCache keys;
    private final PythonLanguage language;
    private final Shape listShape;
    private final Shape dictShape;

    // Output
    int position;
    Object callable;
    Object argument;
    TruffleString errorMessage;

    /*
     * Finished values of all open containers, those of the innermost one last. Dicts alternate
     * between keys and values. A list with only numbers so far uses the same indices in `numbers`.
     *
     * These arrays are not kept for the next document, because storing references into an array that
     * has survived a garbage collection is much slower than allocating a new one.
     */
    private Object[] values;
    private long[] numbers = NO_NUMBERS;
    private int top;
    private int highestTop;

    // The innermost container
    private int content = OBJECTS;
    private int start;
    /** The last key that was read, for guessing the next one. */
    private JSONKeyCache.Key lastKey;

    // The containers around it: 2 * start, plus 1 for dicts
    private int[] outer;
    private JSONKeyCache.Key[] outerKeys;
    private int depth;

    // Text of a string with escapes
    private byte[] decoded = PythonUtils.EMPTY_BYTE_ARRAY;
    private int decodedStride;
    private int decodedLength;
    /** The stride that would have been enough so far. The next string starts with it. */
    private int neededStride;

    JSONReader(PythonLanguage language, PJSONScanner scanner, TruffleString input) {
        setInput(input, scanner.strict);
        this.language = language;
        this.listShape = PythonBuiltinClassType.PList.getInstanceShape(language);
        this.dictShape = PythonBuiltinClassType.PDict.getInstanceShape(language);
        this.objectHook = scanner.objectHook;
        this.objectPairsHook = scanner.objectPairsHook;
        this.parseFloat = scanner.parseFloat;
        this.parseInt = scanner.parseInt;
        this.parseConstant = scanner.parseConstant;
        this.keys = scanner.keys;
        this.lastKey = keys.startDocument();
        this.values = new Object[Math.max(MIN_CAPACITY, scanner.expectedValues)];
        this.outer = new int[MIN_CAPACITY];
        this.outerKeys = new JSONKeyCache.Key[MIN_CAPACITY];
    }

    /** Creates a reader that can only be used for {@link #readStringLiteral}. */
    JSONReader(TruffleString input, boolean strict) {
        setInput(input, strict);
        this.language = null;
        this.listShape = null;
        this.dictShape = null;
        this.objectHook = null;
        this.objectPairsHook = null;
        this.parseFloat = null;
        this.parseInt = null;
        this.parseConstant = null;
        this.keys = null;
    }

    private void setInput(TruffleString input, boolean isStrict) {
        setText(input);
        string = input;
        strict = isStrict;
    }

    private static byte[] createHexValues() {
        byte[] result = new byte[256];
        Arrays.fill(result, (byte) -1);
        for (int i = 0; i < 16; i++) {
            result[Character.forDigit(i, 16)] = (byte) i;
            result[Character.toUpperCase(Character.forDigit(i, 16))] = (byte) i;
        }
        return result;
    }

    /** Parses the value at the given index. Returns one of the constants above. */
    @TruffleBoundary
    int start(int index) {
        position = index;
        return parse(NEED_VALUE);
    }

    Object getResult() {
        assert top == 1;
        return values[0];
    }

    /** Number of values to have space for the next time, if the next document is similar. */
    int getUsedCapacity() {
        return Math.min(highestTop + 1, MAX_INITIAL_CAPACITY);
    }

    /** Continues with the value that was asked for. */
    @TruffleBoundary
    int resume(Object value) {
        pushObject(value);
        return parse(HAVE_VALUE);
    }

    private int parse(int state) {
        int current = state;
        while (true) {
            if (current == NEED_VALUE) {
                current = readValue();
            } else if (current == HAVE_VALUE) {
                if (depth == 0) {
                    return DONE;
                }
                current = readNext();
            } else {
                return current;
            }
        }
    }

    // -------------------------------------------------------------------------------------------
    // Input

    /** The character at the given index, or -1 at the end of the text. */
    private int peek(int index) {
        return index < length ? charAt(index) : -1;
    }

    private int skipWhitespace(int index) {
        int i = index;
        if (stride == 0) {
            byte[] input = text;
            int start = offset;
            int end = length;
            while (i < end && isWhitespace(input[start + i])) {
                i++;
            }
            return i;
        }
        while (i < length && isWhitespace(wideCharAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isWhitespace(int c) {
        return c == ' ' || c == '\n' || c == '\r' || c == '\t';
    }

    private boolean matches(int index, String expected) {
        if (length - index < expected.length()) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            int c = stride == 0 ? text[offset + index + i] : wideCharAt(index + i);
            if (c != expected.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    private TruffleString substring(int from, int to) {
        return TruffleString.SubstringByteIndexNode.getUncached().execute(string, from << 2, (to - from) << 2, TS_ENCODING, false);
    }

    private int error(TruffleString message, int index) {
        errorMessage = message;
        position = index;
        return ERROR;
    }

    /** Like {@link #error}, for methods that return a position. */
    private int fail(TruffleString message, int index) {
        error(message, index);
        return -1;
    }

    private int stop(int index) {
        position = index;
        return STOP;
    }

    private int call(Object function, Object functionArgument) {
        callable = function;
        argument = functionArgument;
        return CALL;
    }

    // -------------------------------------------------------------------------------------------
    // Values and containers

    private int readValue() {
        int index = position;
        int c = stride == 0 && index < length ? text[offset + index] & 0xFF : peek(index);
        switch (c) {
            case '"': {
                TruffleString value = readString(index + 1);
                if (value == null) {
                    return ERROR;
                }
                if (content > DOUBLES && top < values.length) {
                    values[top++] = value;
                } else {
                    pushObject(value);
                }
                return HAVE_VALUE;
            }
            case '{':
                return openDict(index + 1);
            case '[':
                return openList(index + 1);
            case 'n':
                return matches(index, "null") ? constant(PNone.NONE, index + 4) : stop(index);
            case 't':
                return matches(index, "true") ? constant(Boolean.TRUE, index + 4) : stop(index);
            case 'f':
                return matches(index, "false") ? constant(Boolean.FALSE, index + 5) : stop(index);
            case 'N':
                return matches(index, "NaN") ? doubleConstant(Double.NaN, T_NAN, index + 3) : stop(index);
            case 'I':
                return matches(index, "Infinity") ? doubleConstant(Double.POSITIVE_INFINITY, T_INFINITY, index + 8) : stop(index);
            default:
                return readNumber(index, c);
        }
    }

    private int constant(Object value, int end) {
        position = end;
        pushObject(value);
        return HAVE_VALUE;
    }

    private int doubleConstant(double value, TruffleString name, int end) {
        position = end;
        if (parseConstant != PNone.NONE) {
            return call(parseConstant, name);
        }
        pushDouble(value);
        return HAVE_VALUE;
    }

    /** Continues after a value inside of a container. */
    private int readNext() {
        int index = position;
        int c = stride == 0 && index < length ? text[offset + index] & 0xFF : peek(index);
        if (isWhitespace(c)) {
            index = skipWhitespace(index);
            c = peek(index);
        }
        boolean inDict = content == DICT;
        if (c == ',') {
            int next = index + 1;
            int following = stride == 0 && next < length ? text[offset + next] & 0xFF : peek(next);
            if (following == ' ') {
                next++;
                following = stride == 0 && next < length ? text[offset + next] & 0xFF : peek(next);
            }
            if (isWhitespace(following)) {
                next = skipWhitespace(next);
                following = peek(next);
            }
            if (inDict) {
                if (following == '"') {
                    return readKey(next, lastKey.next, false);
                }
                return following == '}' ? error(ErrorMessages.ILLEGAL_TRAILING_COMMA_BEFORE_END_OF_OBJECT, index)
                                : error(ErrorMessages.EXPECTING_PROP_NAME_ECLOSED_IN_DBL_QUOTES, next);
            }
            if (following == ']') {
                return error(ErrorMessages.ILLEGAL_TRAILING_COMMA_BEFORE_END_OF_ARRAY, index);
            }
            position = next;
            return NEED_VALUE;
        }
        if (c == (inDict ? '}' : ']')) {
            position = index + 1;
            return inDict ? closeDict() : closeList();
        }
        return error(ErrorMessages.EXPECTING_COMMA_DELIMITER, index);
    }

    private boolean open(int newContent) {
        if (content <= DOUBLES) {
            boxNumbers();
        }
        if (depth == outer.length) {
            outer = Arrays.copyOf(outer, depth * 2);
            outerKeys = Arrays.copyOf(outerKeys, depth * 2);
        }
        outer[depth] = start * 2 + (content == DICT ? 1 : 0);
        outerKeys[depth] = lastKey;
        depth++;
        start = top;
        content = newContent;
        return depth <= MAX_DEPTH;
    }

    private void close(Object value) {
        highestTop = Math.max(highestTop, top);
        top = start;
        depth--;
        int saved = outer[depth];
        lastKey = outerKeys[depth];
        start = saved >> 1;
        content = (saved & 1) != 0 ? DICT : OBJECTS;
        if (value != null) {
            if (top == values.length) {
                // The container was a list of numbers.
                growValues();
            }
            values[top++] = value;
        }
    }

    private int openList(int afterBracket) {
        int index = skipWhitespace(afterBracket);
        if (peek(index) == ']') {
            position = index + 1;
            pushObject(PFactory.createList(PythonBuiltinClassType.PList, listShape, EmptySequenceStorage.INSTANCE));
            return HAVE_VALUE;
        }
        position = index;
        return open(EMPTY) ? NEED_VALUE : TOO_DEEP;
    }

    private int closeList() {
        close(PFactory.createList(PythonBuiltinClassType.PList, listShape, createListStorage()));
        return HAVE_VALUE;
    }

    private SequenceStorage createListStorage() {
        int size = top - start;
        switch (content) {
            case INTS: {
                int[] ints = new int[size];
                for (int i = 0; i < size; i++) {
                    ints[i] = (int) numbers[start + i];
                }
                return new IntSequenceStorage(ints);
            }
            case LONGS:
                return new LongSequenceStorage(Arrays.copyOfRange(numbers, start, top));
            case DOUBLES: {
                double[] doubles = new double[size];
                for (int i = 0; i < size; i++) {
                    doubles[i] = Double.longBitsToDouble(numbers[start + i]);
                }
                return new DoubleSequenceStorage(doubles);
            }
            default:
                return new ObjectSequenceStorage(Arrays.copyOfRange(values, start, top));
        }
    }

    private int openDict(int afterBrace) {
        int index = skipWhitespace(afterBrace);
        int c = peek(index);
        if (c == '"') {
            return open(DICT) ? readKey(index, lastKey.firstInside, true) : TOO_DEEP;
        }
        if (c != '}') {
            return error(ErrorMessages.EXPECTING_PROP_NAME_ECLOSED_IN_DBL_QUOTES, index);
        }
        position = index + 1;
        if (objectPairsHook == PNone.NONE && objectHook == PNone.NONE) {
            pushObject(PFactory.createDict(PythonBuiltinClassType.PDict, dictShape, EmptyStorage.INSTANCE));
            return HAVE_VALUE;
        }
        return open(DICT) ? closeDict() : TOO_DEEP;
    }

    private int closeDict() {
        if (objectPairsHook != PNone.NONE) {
            Object[] pairs = new Object[(top - start) / 2];
            for (int i = 0; i < pairs.length; i++) {
                pairs[i] = PFactory.createTuple(language, new Object[]{values[start + i * 2], values[start + i * 2 + 1]});
            }
            close(null);
            return call(objectPairsHook, PFactory.createList(language, pairs));
        }
        HashingStorage storage = EmptyStorage.INSTANCE;
        if (top > start) {
            storage = createDictStorage(Arrays.copyOfRange(values, start, top));
        }
        Object dict = PFactory.createDict(PythonBuiltinClassType.PDict, dictShape, storage);
        if (objectHook != PNone.NONE) {
            close(null);
            return call(objectHook, dict);
        }
        close(dict);
        return HAVE_VALUE;
    }

    private EconomicMapStorage createDictStorage(Object[] entries) {
        JSONKeyCache.Layout layout = lastKey.layout;
        if (layout != null && layout.matches(entries)) {
            return EconomicMapStorage.fromUniqueStringEntries(entries, layout.hashIndex);
        }
        int count = entries.length / 2;
        EconomicMapStorage storage = EconomicMapStorage.fromStringEntries(entries, count, TruffleString.HashCodeNode.getUncached(), TruffleString.EqualNode.getUncached());
        if (storage.length() == count) {
            lastKey.closedWith(entries, storage);
        }
        return storage;
    }

    /**
     * Reads a key, the colon and the space around it.
     *
     * @param guess the key that came next the last time around, if any.
     */
    private int readKey(int quote, JSONKeyCache.Key guess, boolean first) {
        int index = quote + 1;
        JSONKeyCache.Key key;
        if (guess != null && guess.isAt(text, offset + (index << stride), offset + (length << stride), stride)) {
            key = guess;
            index += key.length + 1;
        } else {
            key = readOtherKey(index);
            if (key == null) {
                return ERROR;
            }
            index = position;
            if (!key.isKept) {
                // Must not be referenced.
            } else if (first) {
                lastKey.firstInside = key;
            } else {
                lastKey.next = key;
            }
        }
        lastKey = key;
        int c = stride == 0 && index < length ? text[offset + index] & 0xFF : peek(index);
        if (c != ':') {
            index = skipWhitespace(index);
            if (peek(index) != ':') {
                return error(ErrorMessages.EXPECTING_COLON_DELIMITER, index);
            }
        }
        index++;
        c = stride == 0 && index < length ? text[offset + index] & 0xFF : peek(index);
        if (c == ' ') {
            index++;
            c = stride == 0 && index < length ? text[offset + index] & 0xFF : peek(index);
        }
        position = isWhitespace(c) ? skipWhitespace(index) : index;
        if (top == values.length) {
            growValues();
        }
        values[top++] = key.string;
        return NEED_VALUE;
    }

    /** Reads a key and leaves {@link #position} after the closing quote. */
    private JSONKeyCache.Key readOtherKey(int index) {
        int end = findStop(index);
        int c = stride == 0 && end < length ? text[offset + end] & 0xFF : peek(end);
        if (c == '"') {
            position = end + 1;
            JSONKeyCache.Key key = keys.find(text, offset + (index << stride), end - index, stride);
            return key != null ? key : keys.add(text, offset + (index << stride), end - index, stride, substring(index, end));
        }
        TruffleString decodedKey = decodeString(index, end);
        if (decodedKey == null) {
            return null;
        }
        // The cache compares undecoded text, so that known keys need not be decoded.
        int size = position - 1 - index;
        JSONKeyCache.Key key = keys.find(text, offset + (index << stride), size, stride);
        return key != null ? key : keys.add(text, offset + (index << stride), size, stride, decodedKey);
    }

    // -------------------------------------------------------------------------------------------
    // The value stack

    private void growValues() {
        values = Arrays.copyOf(values, top * 2);
    }

    private void pushObject(Object value) {
        if (content <= DOUBLES) {
            boxNumbers();
        }
        if (top == values.length) {
            growValues();
        }
        values[top++] = value;
    }

    private void boxNumbers() {
        if (values.length <= top) {
            values = Arrays.copyOf(values, Math.max(top + 1, numbers.length));
        }
        for (int i = start; i < top; i++) {
            long number = numbers[i];
            values[i] = content == DOUBLES ? (Object) Double.longBitsToDouble(number) : boxLong(number);
        }
        content = OBJECTS;
    }

    private static Object boxLong(long value) {
        if (PInt.isIntRange(value)) {
            return (int) value;
        }
        return value;
    }

    private void pushNumber(long bits) {
        if (top == numbers.length) {
            numbers = Arrays.copyOf(numbers, top * 2);
        }
        numbers[top++] = bits;
    }

    private void pushLong(long value) {
        boolean isInt = PInt.isIntRange(value);
        switch (content) {
            case EMPTY:
                ensureNumbers();
                content = isInt ? INTS : LONGS;
                pushNumber(value);
                break;
            case INTS:
                content = isInt ? INTS : LONGS;
                pushNumber(value);
                break;
            case LONGS:
                pushNumber(value);
                break;
            default:
                pushObject(boxLong(value));
                break;
        }
    }

    private void pushDouble(double value) {
        if (content == EMPTY) {
            ensureNumbers();
            content = DOUBLES;
        }
        if (content == DOUBLES) {
            pushNumber(Double.doubleToRawLongBits(value));
        } else {
            pushObject(value);
        }
    }

    private void ensureNumbers() {
        if (top >= numbers.length) {
            numbers = Arrays.copyOf(numbers, Math.max(top + 1, values.length));
        }
    }

    // -------------------------------------------------------------------------------------------
    // Numbers

    private int readNumber(int from, int firstChar) {
        int i = from;
        int c = firstChar;
        // The character at index i is input[start + i]. What follows the number may be negative.
        byte[] input = text;
        int start = offset;
        int limit = length;
        if (stride != 0) {
            input = narrowNumber(from);
            start = -from;
            limit = from + input.length;
        }
        boolean negative = c == '-';
        if (negative) {
            c = ++i < limit ? input[start + i] : -1;
        }
        int digitsStart = i;
        long digits = 0;
        if (c == '0') {
            c = ++i < limit ? input[start + i] : -1;
        } else if (isDigit(c)) {
            do {
                digits = digits * 10 + (c - '0');
                c = ++i < limit ? input[start + i] : -1;
            } while (isDigit(c));
        } else if (negative && c == 'I' && matches(i, "Infinity")) {
            return doubleConstant(Double.NEGATIVE_INFINITY, T_NEGATIVE_INFINITY, i + 8);
        } else {
            return stop(from);
        }
        int digitCount = i - digitsStart;
        int exponent = 0;
        boolean isFloat = false;
        if (c == '.' && i + 1 < limit && isDigit(input[start + i + 1])) {
            isFloat = true;
            int fractionStart = ++i;
            c = input[start + i];
            do {
                digits = digits * 10 + (c - '0');
                c = ++i < limit ? input[start + i] : -1;
            } while (isDigit(c));
            exponent = fractionStart - i;
            digitCount -= exponent;
        }
        if (c == 'e' || c == 'E') {
            int j = i + 1;
            c = j < limit ? input[start + j] : -1;
            boolean negativeExponent = c == '-';
            if (c == '-' || c == '+') {
                c = ++j < limit ? input[start + j] : -1;
            }
            if (isDigit(c)) {
                int explicit = 0;
                do {
                    // Larger exponents make no difference, other than overflowing.
                    explicit = Math.min(explicit * 10 + (c - '0'), 100_000_000);
                    c = ++j < limit ? input[start + j] : -1;
                } while (isDigit(c));
                exponent += negativeExponent ? -explicit : explicit;
                isFloat = true;
                i = j;
            }
        }
        position = i;
        if (isFloat) {
            if (parseFloat != PNone.NONE) {
                return call(parseFloat, substring(from, i));
            }
            double value = digitCount <= 19 ? JSONNumbers.toDouble(digits, exponent) : Double.NaN;
            if (Double.isNaN(value)) {
                pushDouble(Double.parseDouble(ascii(from, i)));
            } else {
                pushDouble(negative ? -value : value);
            }
            return HAVE_VALUE;
        }
        if (parseInt != PNone.NONE) {
            return call(parseInt, substring(from, i));
        }
        if (digitCount <= 18 || (digitCount == 19 && digits >= 0)) {
            pushLong(negative ? -digits : digits);
            return HAVE_VALUE;
        }
        if (digitCount > SysModuleBuiltins.INT_MAX_STR_DIGITS_THRESHOLD) {
            argument = substring(from, i);
            return CONVERT_INT;
        }
        BigInteger value = new BigInteger(ascii(from, i));
        if (value.bitLength() < Long.SIZE) {
            pushLong(value.longValue());
        } else {
            pushObject(PFactory.createInt(language, value));
        }
        return HAVE_VALUE;
    }

    /** Everything that can belong to a number, and one more character which cannot, if there is one. */
    private byte[] narrowNumber(int from) {
        int end = from;
        while (end < length) {
            int c = wideCharAt(end++);
            if (!isDigit(c) && c != '.' && c != '-' && c != '+' && c != 'e' && c != 'E') {
                break;
            }
        }
        byte[] narrow = new byte[end - from];
        for (int i = 0; i < narrow.length; i++) {
            int c = wideCharAt(from + i);
            narrow[i] = c < 0x80 ? (byte) c : -1;
        }
        return narrow;
    }

    /** Text which is known to be ASCII. */
    private String ascii(int from, int to) {
        if (stride == 0) {
            return new String(text, offset + from, to - from, StandardCharsets.ISO_8859_1);
        }
        byte[] bytes = new byte[to - from];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) wideCharAt(from + i);
        }
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    // -------------------------------------------------------------------------------------------
    // Strings

    /**
     * Implements {@code json.decoder.scanstring}. Returns null in case of an error. Afterwards,
     * {@link #position} is either the end of the string literal, or the position of the error.
     *
     * @param index position after the opening quote.
     */
    @TruffleBoundary
    TruffleString readStringLiteral(int index) {
        return readString(index);
    }

    private TruffleString readString(int index) {
        int end = findStop(index);
        int c = stride == 0 && end < length ? text[offset + end] & 0xFF : peek(end);
        if (c == '"') {
            position = end + 1;
            return substring(index, end);
        }
        return decodeString(index, end);
    }

    /**
     * Marks the bytes which are a quote, a backslash or a control character by their highest bit.
     * Only the lowest mark is reliable.
     */
    private static long stops(long word, long quotes, long limits) {
        return (((word ^ quotes) - limits) | ((word ^ ('\\' * ONES)) - ONES)) & ~word & HIGH_BITS;
    }

    private boolean isStop(int c) {
        return c == '"' || c == '\\' || (c < ' ' && strict);
    }

    /** Index of the next quote, backslash or control character, or of the end of the text. */
    private int findStop(int from) {
        if (stride != 0) {
            return findWideStop(from, strict);
        }
        byte[] input = text;
        // Swaps '"' with the space, so that one comparison finds quotes and control characters.
        long quotes = (strict ? '"' ^ ' ' : '"') * ONES;
        long limits = strict ? (' ' + 1) * ONES : ONES;
        int index = from;
        int limit = length - 4 * Long.BYTES;
        while (index <= limit) {
            int at = offset + index;
            long first = stops((long) LONG_AT.get(input, at), quotes, limits) | stops((long) LONG_AT.get(input, at + Long.BYTES), quotes, limits);
            long second = stops((long) LONG_AT.get(input, at + 2 * Long.BYTES), quotes, limits) |
                            stops((long) LONG_AT.get(input, at + 3 * Long.BYTES), quotes, limits);
            if ((first | second) != 0) {
                break;
            }
            index += 4 * Long.BYTES;
        }
        limit = length - Long.BYTES;
        while (index <= limit) {
            long marks = stops((long) LONG_AT.get(input, offset + index), quotes, limits);
            if (marks != 0) {
                return index + (Long.numberOfTrailingZeros(marks) >> 3);
            }
            index += Long.BYTES;
        }
        limit = length;
        while (index < limit && !isStop(input[offset + index] & 0xFF)) {
            index++;
        }
        return index;
    }

    /**
     * Reads the rest of a string that does not only consist of plain characters.
     *
     * @param from position after the opening quote.
     * @param firstStop position of the first character that needs attention.
     */
    private TruffleString decodeString(int from, int firstStop) {
        decodedStride = Math.max(neededStride, stride);
        neededStride = 0;
        decodedLength = 0;
        int plainStart = from;
        int index = firstStop;
        while (true) {
            if (index > plainStart) {
                appendPlain(plainStart, index);
            }
            int c = peek(index);
            if (c == '"') {
                position = index + 1;
                return createString(decoded, decodedStride, decodedLength, true);
            }
            if (c >= 0 && c != '\\') {
                error(ErrorMessages.INVALID_CTRL_CHARACTER_AT, index);
                return null;
            }
            if (index + 1 >= length) {
                error(ErrorMessages.UNTERMINATED_STR_STARTING_AT, from - 1);
                return null;
            }
            index = decodeEscape(index);
            if (index < 0) {
                return null;
            }
            if (stride == 0) {
                index = decodeUnicodeEscapes(index);
            }
            plainStart = index;
            c = peek(index);
            if (c != '\\' && c != '"') {
                index = findStop(index);
            }
        }
    }

    /** Appends the character for the escape sequence and returns its end, or -1 for an error. */
    private int decodeEscape(int backslash) {
        int c = charAt(backslash + 1);
        switch (c) {
            case '"':
            case '\\':
            case '/':
                break;
            case 'b':
                c = '\b';
                break;
            case 'f':
                c = '\f';
                break;
            case 'n':
                c = '\n';
                break;
            case 'r':
                c = '\r';
                break;
            case 't':
                c = '\t';
                break;
            case 'u':
                return decodeUnicodeEscape(backslash);
            default:
                return fail(ErrorMessages.INVALID_ESCAPE, backslash);
        }
        appendDecoded(c);
        return backslash + 2;
    }

    private int decodeUnicodeEscape(int backslash) {
        int end = backslash + 6;
        int c = end <= length ? readHex(backslash + 2) : -1;
        if (c < 0) {
            return fail(ErrorMessages.INVALID_UXXXX_ESCAPE, backslash + 1);
        }
        if (c >= Character.MIN_HIGH_SURROGATE && c <= Character.MAX_HIGH_SURROGATE && end + 6 < length && charAt(end) == '\\' && charAt(end + 1) == 'u') {
            int low = readHex(end + 2);
            if (low < 0) {
                return fail(ErrorMessages.INVALID_UXXXX_ESCAPE, end + 1);
            }
            if (low >= Character.MIN_LOW_SURROGATE && low <= Character.MAX_LOW_SURROGATE) {
                c = Character.toCodePoint((char) c, (char) low);
                end += 6;
            }
        }
        appendDecoded(c);
        return end;
    }

    /**
     * Decodes as many consecutive escape sequences for UTF-16 code units as possible, and returns
     * the end of the last one. Everything unusual is left to {@link #decodeUnicodeEscape}.
     */
    private int decodeUnicodeEscapes(int from) {
        byte[] input = text;
        byte[] output = decoded;
        int outputStride = decodedStride;
        int count = decodedLength;
        int capacity = output.length >> outputStride;
        int needed = neededStride;
        int start = offset + from;
        // Space for two escape sequences, the second of which is read as eight bytes.
        int limit = offset + length - UNICODE_ESCAPE_LENGTH - Long.BYTES;
        int i = start;
        while (i <= limit && count < capacity) {
            long word = (long) LONG_AT.get(input, i);
            int c = hexValue(word);
            if ((word & 0xFFFF) != UNICODE_ESCAPE || c < 0) {
                break;
            }
            int next = i + UNICODE_ESCAPE_LENGTH;
            if (Character.isSurrogate((char) c)) {
                word = (long) LONG_AT.get(input, next);
                int low = hexValue(word);
                if (!Character.isHighSurrogate((char) c) || (word & 0xFFFF) != UNICODE_ESCAPE || low < 0 || !Character.isLowSurrogate((char) low)) {
                    break;
                }
                c = Character.toCodePoint((char) c, (char) low);
                next += UNICODE_ESCAPE_LENGTH;
            }
            int charStride = c <= 0xFF ? 0 : c <= 0xFFFF ? 1 : 2;
            if (charStride > outputStride) {
                break;
            }
            needed = Math.max(needed, charStride);
            if (outputStride == 1) {
                CHAR_AT.set(output, count << 1, (char) c);
            } else if (outputStride == 0) {
                output[count] = (byte) c;
            } else {
                INT_AT.set(output, count << 2, c);
            }
            count++;
            i = next;
        }
        neededStride = needed;
        decodedLength = count;
        return from + i - start;
    }

    /** The value of the four hexadecimal digits in the bytes 2 to 5, or a negative number. */
    private static int hexValue(long word) {
        return HEX_VALUES[(int) (word >>> 16) & 0xFF] << 12 | HEX_VALUES[(int) (word >>> 24) & 0xFF] << 8 |
                        HEX_VALUES[(int) (word >>> 32) & 0xFF] << 4 | HEX_VALUES[(int) (word >>> 40) & 0xFF];
    }

    /** The value of four hexadecimal digits, or a negative number. */
    private int readHex(int index) {
        return hexValue(index) << 12 | hexValue(index + 1) << 8 | hexValue(index + 2) << 4 | hexValue(index + 3);
    }

    private int hexValue(int index) {
        int c = charAt(index);
        return c < HEX_VALUES.length ? HEX_VALUES[c] : -1;
    }

    private void appendDecoded(int c) {
        int needed = strideFor(c);
        neededStride = Math.max(neededStride, needed);
        if (needed > decodedStride) {
            widenDecoded(needed);
        }
        ensureDecoded(1);
        storeChar(decoded, decodedLength++, decodedStride, c);
    }

    private void appendPlain(int from, int to) {
        int size = to - from;
        neededStride = Math.max(neededStride, stride);
        ensureDecoded(size);
        copyChars(text, offset + (from << stride), stride, decoded, decodedLength, decodedStride, size);
        decodedLength += size;
    }

    private void ensureDecoded(int additional) {
        long needed = (long) (decodedLength + additional) << decodedStride;
        if (needed > decoded.length) {
            decoded = Arrays.copyOf(decoded, PythonUtils.toIntError(Math.max(needed, Math.min(decoded.length * 2L + 64, Integer.MAX_VALUE - 8))));
        }
    }

    private void widenDecoded(int newStride) {
        byte[] wider = new byte[PythonUtils.toIntError(Math.max(((long) decodedLength << newStride) + 64, decoded.length))];
        copyChars(decoded, 0, decodedStride, wider, 0, newStride, decodedLength);
        decoded = wider;
        decodedStride = newStride;
    }
}
