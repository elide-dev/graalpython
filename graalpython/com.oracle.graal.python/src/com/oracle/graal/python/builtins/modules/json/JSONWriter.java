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

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.IdentityHashMap;

import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.cext.PythonAbstractNativeObject;
import com.oracle.graal.python.builtins.objects.cext.structs.CFields;
import com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess;
import com.oracle.graal.python.builtins.objects.common.EconomicMapStorage;
import com.oracle.graal.python.builtins.objects.common.HashingStorage;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageGetIterator;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIterator;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorKey;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorNext;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorValue;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageLen;
import com.oracle.graal.python.builtins.objects.common.SequenceStorageNodes;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.floats.PFloat;
import com.oracle.graal.python.builtins.objects.ints.PInt;
import com.oracle.graal.python.builtins.objects.list.PList;
import com.oracle.graal.python.builtins.objects.str.PString;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.lib.PyObjectReprAsTruffleStringNode;
import com.oracle.graal.python.lib.PyTupleCheckExactNode;
import com.oracle.graal.python.lib.PyTupleCheckNode;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PGuards;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.builtins.TupleNodes;
import com.oracle.graal.python.nodes.classes.IsSubtypeNode;
import com.oracle.graal.python.nodes.object.GetClassNode;
import com.oracle.graal.python.nodes.util.CannotCastException;
import com.oracle.graal.python.nodes.util.CastToTruffleStringNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.sequence.storage.DoubleSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.IntSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.LongSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.ObjectSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.SequenceStorage;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

/**
 * Writes Python objects as JSON text.
 * <p>
 * Like {@link JSONReader}, this is ordinary Java code that never calls Python code. When a Python
 * function is needed, it returns what to do with {@link #argument}, and continues where it stopped after {@link #resume(Object)}.
 */
final class JSONWriter extends JSONText {

    // Results of start() and resume()
    /** All text is written, see {@link #getResult()}. */
    static final int DONE = 0;
    /** Needs the result of the {@code default} function. */
    static final int CALL_DEFAULT = 1;
    /** Needs the result of the string encoder. */
    static final int CALL_ENCODER = 2;
    /** Needs a list with the items of a dict. */
    static final int GET_ITEMS = 3;
    /** Needs a list with the elements of an instance of a list or tuple subclass. */
    static final int GET_ELEMENTS = 4;
    static final int TOO_DEEP = 5;
    // Internal states
    /** A value was written completely. */
    private static final int WRITTEN = -1;
    /** There is a new innermost container. */
    private static final int OPENED = -2;
    private static final int SKIPPED = -3;

    // Kinds of containers
    private static final byte ROOT = 0;
    /** `source` is a list, a tuple or the storage of a tuple. */
    private static final byte ELEMENTS = 1;
    /** `source` is the dictionary storage on which iteration began. */
    private static final byte MAP = 2;
    /** `source` is an array that alternates between keys and values. */
    private static final byte ENTRIES = 3;
    /** `source` is a list that should contain tuples of a key and a value. */
    private static final byte ITEMS = 4;
    /** Not a container, but an object that was replaced by the {@code default} function. */
    private static final byte REPLACED = 5;
    /** `source` is a live iterator over other builtin dictionary storage, including instance attributes. */
    private static final byte DICT_ITERATOR = 6;

    // What to do with the value passed to resume()
    private static final int USE_AS_VALUE = 0;
    private static final int USE_AS_TEXT = 1;
    private static final int USE_AS_KEY_TEXT = 2;
    private static final int USE_AS_ITEMS = 3;
    private static final int USE_AS_ELEMENTS = 4;

    /** Up to this depth, finding a circular reference by looking at all containers is fast. */
    private static final int MAX_SCANNED_DEPTH = 32;
    private static final int INITIAL_DEPTH = 8;
    private static final int MIN_CAPACITY = 1024;
    private static final int MAX_SHARED_CAPACITY = 1 << 18;
    /** Not all virtual machines support arrays that are larger than this. */
    private static final int MAX_CAPACITY = Integer.MAX_VALUE - Long.BYTES;
    private static final int KEY_CACHE_SIZE = 64;
    /** Number of keys that are written before the cache gets used. */
    private static final int KEY_CACHE_THRESHOLD = 8;
    /** Strings are escaped in parts of this size, to not reserve much more than is needed. */
    private static final int WIDE_CHUNK = 512;
    private static final int MAX_ESCAPE_LENGTH = 6;
    /** Space for a surrogate pair, plus what the last eight byte write may touch. */
    private static final int MAX_ESCAPED_LENGTH = 2 * MAX_ESCAPE_LENGTH;
    private static final int SLACK = 2 * MAX_ESCAPED_LENGTH;

    private static final long NULL = word("null");
    private static final long TRUE = word("true");
    private static final long FALSE = word("false");

    private static final long UNICODE_ESCAPE = '\\' | 'u' << 8;

    /** For each byte, its two hexadecimal digits. */
    private static final short[] HEX = new short[256];
    /**
     * For each Latin-1 character, how it is written in ASCII, with the length in the highest byte.
     */
    private static final long[] ESCAPES = new long[256];

    static {
        for (int i = 0; i < 256; i++) {
            HEX[i] = (short) (Character.forDigit(i >> 4, 16) | Character.forDigit(i & 0xF, 16) << 8);
        }
        for (int i = 0; i < 256; i++) {
            boolean isPlain = i >= ' ' && i < 0x7F;
            ESCAPES[i] = isPlain ? i | 1L << 56 : unicodeEscape(i) | (long) MAX_ESCAPE_LENGTH << 56;
        }
        String characters = "\"\\\b\f\n\r\t";
        String letters = "\"\\bfnrt";
        for (int i = 0; i < characters.length(); i++) {
            ESCAPES[characters.charAt(i)] = '\\' | letters.charAt(i) << 8 | 2L << 56;
        }
    }

    private final PJSONEncoder encoder;
    private final Node raisingNode;
    private final boolean fast;
    /** Selects the characters above 0x7e in {@link #stops}. */
    private final long asciiMask;
    private final Separator itemSeparator;
    private final Separator keySeparator;

    /** Latin-1 text. Text after {@link #flushed} belongs to the end of {@link #wide}. */
    private byte[] buffer;
    private int end;
    private int flushed;
    /** Everything up to and including the last string with characters outside of Latin-1. */
    private byte[] wide;
    private int wideStride;
    private int wideLength;

    // The innermost container
    private byte kind = ROOT;
    private Object owner;
    private Object source;
    private int index;
    private boolean first = true;

    // The containers around it
    private byte[] outerKinds = PythonUtils.EMPTY_BYTE_ARRAY;
    private Object[] outerOwners;
    private Object[] outerSources;
    private int[] outerIndexes;
    private int depth;
    private IdentityHashMap<Object, Object> allOwners;
    private int indentLevel;

    /** The keys that were written last, and where the text with their separator is in the buffer. */
    private TruffleString[] cachedKeys;
    private long[] cachedKeyTexts;
    private int keysUntilCache = KEY_CACHE_THRESHOLD;

    Object argument;
    private Object pendingValue;
    private int use;

    /** Text between values. It usually fits into eight bytes. */
    private static final class Separator {
        private final TruffleString string;
        private final long word;
        /** Number of characters, or -1 if it does not fit. */
        private final int length;

        private Separator(TruffleString string) {
            this.string = string;
            String s = string.toJavaStringUncached();
            byte[] bytes = s.getBytes(StandardCharsets.US_ASCII);
            boolean fits = bytes.length <= Long.BYTES && s.equals(new String(bytes, StandardCharsets.US_ASCII));
            this.length = fits ? bytes.length : -1;
            this.word = fits ? (long) LONG_AT.get(Arrays.copyOf(bytes, Long.BYTES), 0) : 0;
        }
    }

    @TruffleBoundary
    JSONWriter(PJSONEncoder encoder, int indentLevel, Node raisingNode) {
        this.encoder = encoder;
        this.raisingNode = raisingNode;
        this.fast = encoder.fastEncode != PJSONEncoder.FastEncode.None;
        this.asciiMask = encoder.fastEncode == PJSONEncoder.FastEncode.FastEncodeAscii ? HIGH_BITS : 0;
        this.itemSeparator = new Separator(encoder.itemSeparator);
        this.keySeparator = new Separator(encoder.keySeparator);
        this.indentLevel = indentLevel;
        this.buffer = takeBuffer();
    }

    /** For {@link #quote}. */
    private JSONWriter(boolean ascii) {
        this.encoder = null;
        this.raisingNode = null;
        this.fast = true;
        this.asciiMask = ascii ? HIGH_BITS : 0;
        this.itemSeparator = null;
        this.keySeparator = null;
        this.buffer = takeBuffer();
    }

    private static byte[] takeBuffer() {
        try {
            PythonContext context = PythonContext.get(null);
            byte[] shared = context.getThreadState(context.getLanguage()).takeJsonWriterBuffer();
            if (shared != null) {
                return shared;
            }
        } catch (IllegalStateException ignored) {
            // Allocate a fresh buffer when no context is active on the current thread.
        }
        return new byte[MIN_CAPACITY];
    }

    private static void releaseBuffer(byte[] buffer) {
        try {
            PythonContext context = PythonContext.get(null);
            context.getThreadState(context.getLanguage()).releaseJsonWriterBuffer(buffer);
        } catch (IllegalStateException ignored) {
            // Nothing to release when no context is active on the current thread.
        }
    }

    /** Implements {@code json.encoder.encode_basestring} and {@code encode_basestring_ascii}. */
    @TruffleBoundary
    static TruffleString quote(TruffleString string, boolean ascii) {
        JSONWriter writer = new JSONWriter(ascii);
        writer.writeQuoted(string);
        return writer.getResult();
    }

    private static long word(String text) {
        byte[] bytes = Arrays.copyOf(text.getBytes(StandardCharsets.US_ASCII), Long.BYTES);
        return (long) LONG_AT.get(bytes, 0);
    }

    /** Returns the text. The writer cannot be used any more after that. */
    @TruffleBoundary
    TruffleString getResult() {
        boolean isShared = buffer.length <= MAX_SHARED_CAPACITY;
        TruffleString result;
        if (wide == null) {
            result = createString(buffer, 0, end, isShared || isWasteful(buffer, end));
        } else {
            flush(0, 0);
            result = createString(wide, wideStride, wideLength, isWasteful(wide, wideLength << wideStride));
        }
        if (isShared) {
            releaseBuffer(buffer);
        }
        buffer = null;
        return result;
    }

    /** Whether a string should not keep the array, because too much of it is unused. */
    private static boolean isWasteful(byte[] array, int used) {
        return used < array.length - (array.length >> 3);
    }

    /** Writes the value. Returns one of the constants above. */
    @TruffleBoundary
    int start(Object value) {
        return write(writeValue(value));
    }

    /** Continues with the value that was asked for. */
    @TruffleBoundary
    int resume(Object value) {
        return write(useAnswer(value));
    }

    private int write(int firstResult) {
        int result = firstResult;
        while (result < 0) {
            switch (kind) {
                case ELEMENTS:
                    result = writeElements();
                    break;
                case MAP:
                    result = writeMap();
                    break;
                case DICT_ITERATOR:
                    result = writeDictIterator();
                    break;
                case ENTRIES:
                    result = writeEntries();
                    break;
                case ITEMS:
                    result = writeItems();
                    break;
                case REPLACED:
                    pop();
                    break;
                default:
                    return DONE;
            }
        }
        return result;
    }

    private int useAnswer(Object value) {
        switch (use) {
            case USE_AS_VALUE:
                return writeValue(value);
            case USE_AS_TEXT:
                writeEncoded(value);
                return WRITTEN;
            case USE_AS_KEY_TEXT:
                writeEncoded(value);
                writeSeparator(keySeparator);
                return writeValue(pendingValue);
            case USE_AS_ITEMS:
                return open(pendingValue, ITEMS, value, '{');
            default:
                if (((PList) value).getSequenceStorage().length() == 0) {
                    writeEmpty('[', ']');
                    return WRITTEN;
                }
                checkCircular(pendingValue);
                return open(pendingValue, ELEMENTS, value, '[');
        }
    }

    private int ask(int request, Object requestArgument, int useAnswerAs) {
        argument = requestArgument;
        use = useAnswerAs;
        return request;
    }

    // -------------------------------------------------------------------------------------------
    // Containers

    private int open(Object newOwner, byte newKind, Object newSource, char bracket) {
        reserve(1);
        buffer[end++] = (byte) bracket;
        indentLevel++;
        return push(newOwner, newKind, newSource) ? OPENED : TOO_DEEP;
    }

    private void writeEmpty(char open, char close) {
        reserve(2);
        buffer[end++] = (byte) open;
        buffer[end++] = (byte) close;
    }

    private int close(char bracket) {
        indentLevel--;
        if (encoder.indent != null && !first) {
            writeNewline();
        }
        reserve(1);
        buffer[end++] = (byte) bracket;
        pop();
        return WRITTEN;
    }

    private boolean push(Object newOwner, byte newKind, Object newSource) {
        if (depth == outerKinds.length) {
            growStack();
        }
        outerKinds[depth] = kind;
        outerOwners[depth] = owner;
        outerSources[depth] = source;
        outerIndexes[depth] = index;
        depth++;
        kind = newKind;
        owner = newOwner;
        source = newSource;
        index = 0;
        first = true;
        if (allOwners != null) {
            allOwners.put(newOwner, newOwner);
        }
        return depth <= JSONReader.MAX_DEPTH;
    }

    private void growStack() {
        if (depth == 0) {
            outerKinds = new byte[INITIAL_DEPTH];
            outerOwners = new Object[INITIAL_DEPTH];
            outerSources = new Object[INITIAL_DEPTH];
            outerIndexes = new int[INITIAL_DEPTH];
        } else {
            outerKinds = Arrays.copyOf(outerKinds, depth * 2);
            outerOwners = Arrays.copyOf(outerOwners, depth * 2);
            outerSources = Arrays.copyOf(outerSources, depth * 2);
            outerIndexes = Arrays.copyOf(outerIndexes, depth * 2);
        }
    }

    private void pop() {
        if (allOwners != null) {
            allOwners.remove(owner);
        }
        depth--;
        kind = outerKinds[depth];
        owner = outerOwners[depth];
        source = outerSources[depth];
        index = outerIndexes[depth];
        first = false;
    }

    private void checkCircular(Object value) {
        if (encoder.markers == PNone.NONE) {
            return;
        }
        boolean found;
        if (depth <= MAX_SCANNED_DEPTH) {
            found = owner == value && depth > 0;
            for (int i = 1; i < depth && !found; i++) {
                found = outerOwners[i] == value;
            }
        } else {
            if (allOwners == null) {
                allOwners = new IdentityHashMap<>();
                allOwners.put(owner, owner);
                for (int i = 1; i < depth; i++) {
                    allOwners.put(outerOwners[i], outerOwners[i]);
                }
            }
            found = allOwners.containsKey(value);
        }
        if (found) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.CIRCULAR_REFERENCE_DETECTED);
        }
    }

    private int openList(PList list) {
        if (!PGuards.isBuiltinList(list)) {
            pendingValue = list;
            return ask(GET_ELEMENTS, list, USE_AS_ELEMENTS);
        }
        return openElements(list, list, list.getSequenceStorage());
    }

    private int openTuple(Object tuple) {
        if (tuple instanceof PTuple managed && PGuards.isBuiltinTuple(managed)) {
            return openElements(tuple, tuple, managed.getSequenceStorage());
        }
        if (!PyTupleCheckExactNode.executeUncached(tuple)) {
            pendingValue = tuple;
            return ask(GET_ELEMENTS, tuple, USE_AS_ELEMENTS);
        }
        SequenceStorage storage = TupleNodes.GetTupleStorage.executeUncached(tuple);
        return openElements(tuple, storage, storage);
    }

    private int openElements(Object newOwner, Object newSource, SequenceStorage storage) {
        if (storage.length() == 0) {
            writeEmpty('[', ']');
            return WRITTEN;
        }
        checkCircular(newOwner);
        return open(newOwner, ELEMENTS, newSource, '[');
    }

    private int openDict(PDict dict) {
        HashingStorage storage = dict.getDictStorage();
        int size = HashingStorageLen.executeUncached(storage);
        // An empty instance of a subclass can still return something from items().
        boolean isBuiltin = PGuards.isBuiltinDict(dict);
        if (size == 0 && isBuiltin) {
            writeEmpty('{', '}');
            return WRITTEN;
        }
        checkCircular(dict);
        if (isBuiltin && !encoder.sortKeys) {
            if (storage instanceof EconomicMapStorage) {
                return open(dict, MAP, storage, '{');
            }
            // A default callback can replace or delete an attribute before we reach it.
            return open(dict, DICT_ITERATOR, new DictCursor(storage, HashingStorageGetIterator.executeUncached(storage)), '{');
        }
        if (isBuiltin) {
            Object[] entries = copyEntries(storage, size);
            if (sortByStringKeys(entries)) {
                return open(dict, ENTRIES, entries, '{');
            }
        }
        pendingValue = dict;
        return ask(GET_ITEMS, dict, USE_AS_ITEMS);
    }

    private static Object[] copyEntries(HashingStorage storage, int size) {
        Object[] entries = new Object[size * 2];
        int i = 0;
        HashingStorageIterator iterator = HashingStorageGetIterator.executeUncached(storage);
        while (i < entries.length && HashingStorageIteratorNext.executeUncached(storage, iterator)) {
            entries[i++] = HashingStorageIteratorKey.executeUncached(storage, iterator);
            entries[i++] = HashingStorageIteratorValue.executeUncached(storage, iterator);
        }
        return entries;
    }

    /** Returns false if there are other keys than strings. Those need to be compared by Python. */
    private static boolean sortByStringKeys(Object[] entries) {
        record Entry(TruffleString key, Object value) {
        }
        Entry[] sorted = new Entry[entries.length / 2];
        for (int i = 0; i < sorted.length; i++) {
            if (!(entries[i * 2] instanceof TruffleString key)) {
                return false;
            }
            sorted[i] = new Entry(key, entries[i * 2 + 1]);
        }
        TruffleString.CompareIntsUTF32Node compare = TruffleString.CompareIntsUTF32Node.getUncached();
        Arrays.sort(sorted, (a, b) -> compare.execute(a.key, b.key));
        for (int i = 0; i < sorted.length; i++) {
            entries[i * 2] = sorted[i].key;
            entries[i * 2 + 1] = sorted[i].value;
        }
        return true;
    }

    private int writeElements() {
        SequenceStorage storage;
        if (source instanceof PList list) {
            storage = list.getSequenceStorage();
        } else if (source instanceof PTuple tuple) {
            storage = tuple.getSequenceStorage();
        } else {
            storage = (SequenceStorage) source;
        }
        int size = storage.length();
        if (storage instanceof ObjectSequenceStorage objects) {
            Object[] array = objects.getInternalObjectArray();
            while (index < size) {
                Object value = array[index++];
                writeItemSeparator();
                int result = writeValue(value);
                if (result != WRITTEN) {
                    return result;
                }
            }
        } else if (storage instanceof IntSequenceStorage ints) {
            int[] array = ints.getInternalIntArray();
            while (index < size) {
                writeItemSeparator();
                writeLong(array[index++]);
            }
        } else if (storage instanceof LongSequenceStorage longs) {
            long[] array = longs.getInternalLongArray();
            while (index < size) {
                writeItemSeparator();
                writeLong(array[index++]);
            }
        } else if (storage instanceof DoubleSequenceStorage doubles) {
            double[] array = doubles.getInternalDoubleArray();
            while (index < size) {
                writeItemSeparator();
                writeDouble(array[index++]);
            }
        } else {
            while (index < size) {
                Object value = SequenceStorageNodes.GetItemScalarNode.executeUncached(storage, index++);
                writeItemSeparator();
                int result = writeValue(value);
                if (result != WRITTEN) {
                    return result;
                }
            }
        }
        return close(']');
    }

    private int writeMap() {
        // A callback can replace the dict's storage. The saved index belongs to the original map.
        EconomicMapStorage map = (EconomicMapStorage) source;
        Object[] entries = map.getEntryArray();
        int limit = map.getEntryArrayEnd();
        while (index < limit) {
            Object key = entries[index * 2];
            Object value = entries[index * 2 + 1];
            index++;
            if (value != null) {
                int result = writeEntry(key, value);
                if (result != WRITTEN) {
                    return result;
                }
            }
        }
        return close('}');
    }

    private record DictCursor(HashingStorage storage, HashingStorageIterator iterator) {
    }

    private int writeDictIterator() {
        DictCursor cursor = (DictCursor) source;
        HashingStorage storage = cursor.storage();
        HashingStorageIterator iterator = cursor.iterator();
        while (HashingStorageIteratorNext.executeUncached(storage, iterator)) {
            Object key = HashingStorageIteratorKey.executeUncached(storage, iterator);
            int result = writeEntry(key, HashingStorageIteratorValue.executeUncached(storage, iterator));
            if (result != WRITTEN) {
                return result;
            }
        }
        return close('}');
    }

    private int writeEntries() {
        Object[] entries = (Object[]) source;
        while (index < entries.length) {
            Object key = entries[index++];
            int result = writeEntry(key, entries[index++]);
            if (result != WRITTEN) {
                return result;
            }
        }
        return close('}');
    }

    private int writeItems() {
        SequenceStorage items = ((PList) source).getSequenceStorage();
        while (index < items.length()) {
            Object item = SequenceStorageNodes.GetItemScalarNode.executeUncached(items, index++);
            SequenceStorage pair = PyTupleCheckNode.executeUncached(item) ? TupleNodes.GetTupleStorage.executeUncached(item) : null;
            if (pair == null || pair.length() != 2) {
                throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.ITEMS_MUST_RETURN_2_TUPLES);
            }
            int result = writeEntry(SequenceStorageNodes.GetItemScalarNode.executeUncached(pair, 0), SequenceStorageNodes.GetItemScalarNode.executeUncached(pair, 1));
            if (result != WRITTEN) {
                return result;
            }
        }
        return close('}');
    }

    private int writeEntry(Object key, Object value) {
        if (fast && key instanceof TruffleString string) {
            writeItemSeparator();
            writeKey(string);
        } else {
            int result = writeOtherKey(key);
            if (result == SKIPPED) {
                return WRITTEN;
            }
            if (result != WRITTEN) {
                pendingValue = value;
                return result;
            }
        }
        return writeValue(value);
    }

    private void writeKey(TruffleString key) {
        if (cachedKeys == null) {
            if (keysUntilCache-- > 0) {
                writeQuoted(key);
                writeSeparator(keySeparator);
                return;
            }
            cachedKeys = new TruffleString[KEY_CACHE_SIZE];
            cachedKeyTexts = new long[KEY_CACHE_SIZE];
        }
        int slot = key.hashCode() & (KEY_CACHE_SIZE - 1);
        if (cachedKeys[slot] == key) {
            long cached = cachedKeyTexts[slot];
            copyWithinBuffer((int) (cached >>> 32), (int) cached);
            return;
        }
        int keyStart = end;
        int wideBefore = wideLength;
        writeQuoted(key);
        writeSeparator(keySeparator);
        if (wideLength == wideBefore) {
            cachedKeys[slot] = key;
            cachedKeyTexts[slot] = (long) keyStart << 32 | (end - keyStart);
        }
    }

    private void copyWithinBuffer(int from, int size) {
        reserve(size + Long.BYTES);
        byte[] target = buffer;
        int to = end;
        for (int i = 0; i < size; i += Long.BYTES) {
            LONG_AT.set(target, to + i, (long) LONG_AT.get(target, from + i));
        }
        end = to + size;
    }

    private int writeOtherKey(Object key) {
        TruffleString string = null;
        if (key == PNone.NONE || key instanceof Boolean || key instanceof Integer || key instanceof Long || key instanceof PInt || isFloat(key)) {
            // Has the same text as the value.
            int before = end;
            writeOther(key);
            string = createString(Arrays.copyOfRange(buffer, before, end), 0, end - before, false);
            end = before;
        } else if (!isString(key)) {
            if (encoder.skipKeys) {
                return SKIPPED;
            }
            throw PRaiseNode.raiseStatic(raisingNode, TypeError, ErrorMessages.KEYS_MUST_BE_STR_INT___NOT_P, key);
        }
        writeItemSeparator();
        if (!fast) {
            return ask(CALL_ENCODER, string != null ? string : key, USE_AS_KEY_TEXT);
        }
        writeQuoted(string != null ? string : toTruffleString(key));
        writeSeparator(keySeparator);
        return WRITTEN;
    }

    // -------------------------------------------------------------------------------------------
    // Values

    private int writeValue(Object value) {
        if (value instanceof TruffleString string) {
            if (!fast) {
                return ask(CALL_ENCODER, string, USE_AS_TEXT);
            }
            writeQuoted(string);
            return WRITTEN;
        }
        if (value instanceof Integer number) {
            writeLong(number);
            return WRITTEN;
        }
        if (value instanceof PDict dict) {
            return openDict(dict);
        }
        if (value instanceof PList list) {
            return openList(list);
        }
        if (value instanceof Double number) {
            writeDouble(number);
            return WRITTEN;
        }
        return writeOther(value);
    }

    private int writeOther(Object value) {
        if (value == PNone.NONE) {
            writeWord(NULL, 4);
        } else if (value instanceof Boolean bool) {
            writeWord(bool ? TRUE : FALSE, bool ? 4 : 5);
        } else if (value instanceof Integer number) {
            writeLong(number);
        } else if (value instanceof Long number) {
            writeLong(number);
        } else if (value instanceof PTuple || PyTupleCheckNode.executeUncached(value)) {
            return openTuple(value);
        } else if (value instanceof PInt number) {
            writeBigInteger(number);
        } else if (isFloat(value)) {
            double number = toDouble(value);
            if (Double.isFinite(number)) {
                writeDouble(number);
            } else {
                writeNonFinite(number, value);
            }
        } else if (isString(value)) {
            if (!fast) {
                return ask(CALL_ENCODER, value, USE_AS_TEXT);
            }
            writeQuoted(toTruffleString(value));
        } else {
            checkCircular(value);
            return push(value, REPLACED, null) ? ask(CALL_DEFAULT, value, USE_AS_VALUE) : TOO_DEEP;
        }
        return WRITTEN;
    }

    private static boolean isInstance(Object value, PythonBuiltinClassType type) {
        return value instanceof PythonAbstractNativeObject && IsSubtypeNode.getUncached().execute(GetClassNode.executeUncached(value), type);
    }

    private static boolean isString(Object value) {
        return value instanceof TruffleString || value instanceof PString || isInstance(value, PythonBuiltinClassType.PString);
    }

    private static TruffleString toTruffleString(Object string) {
        try {
            return CastToTruffleStringNode.executeUncached(string);
        } catch (CannotCastException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean isFloat(Object value) {
        return value instanceof Double || value instanceof Float || value instanceof PFloat || isInstance(value, PythonBuiltinClassType.PFloat);
    }

    private static double toDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof PFloat number) {
            return number.asDouble();
        }
        return CStructAccess.readDoubleField(((PythonAbstractNativeObject) value).getPtr(), CFields.PyFloatObject__ob_fval);
    }

    private void writeEncoded(Object value) {
        if (!isString(value)) {
            throw PRaiseNode.raiseStatic(raisingNode, TypeError, ErrorMessages.ENCODER_MUST_RETURN_STR, value);
        }
        writeText(toTruffleString(value));
    }

    private void writeWord(long word, int size) {
        reserve(Long.BYTES);
        LONG_AT.set(buffer, end, word);
        end += size;
    }

    private void writeLong(long value) {
        reserve(JSONNumbers.MAX_NUMBER_LENGTH);
        end = JSONNumbers.write(buffer, end, value);
    }

    private void writeDouble(double value) {
        if (Double.isFinite(value)) {
            reserve(JSONNumbers.MAX_NUMBER_LENGTH);
            end = JSONNumbers.write(buffer, end, value);
        } else {
            writeNonFinite(value, value);
        }
    }

    /** The error message contains the original object, which can be an instance of a subclass. */
    private void writeNonFinite(double value, Object original) {
        if (!encoder.allowNan) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.OUT_OF_RANGE_FLOAT_NOT_JSON_COMPLIANT, PyObjectReprAsTruffleStringNode.executeUncached(original));
        }
        writeAscii(Double.isNaN(value) ? "NaN" : value > 0 ? "Infinity" : "-Infinity");
    }

    private void writeBigInteger(PInt value) {
        PythonContext context = PythonContext.get(raisingNode);
        int maxDigits = context.getIntMaxStrDigits();
        boolean tooLong = maxDigits > 0 && value.abs().bitLength() > context.getMinIntBitLengthOverLimit();
        if (!tooLong) {
            String digits = value.toString();
            tooLong = maxDigits > 0 && digits.length() - (value.isNegative() ? 1 : 0) > maxDigits;
            if (!tooLong) {
                writeAscii(digits);
                return;
            }
        }
        throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.EXCEEDS_THE_LIMIT_FOR_INTEGER_STRING_CONVERSION, maxDigits);
    }

    // -------------------------------------------------------------------------------------------
    // Text

    private void reserve(int size) {
        if (buffer.length - end < size) {
            grow(size);
        }
    }

    private void grow(int size) {
        buffer = Arrays.copyOf(buffer, newCapacity(buffer.length, (long) end + size));
    }

    private static int newCapacity(int current, long needed) {
        if (needed > MAX_CAPACITY) {
            throw new OutOfMemoryError();
        }
        return (int) Math.max(needed, Math.min(current * 2L, MAX_CAPACITY));
    }

    private void writeAscii(String ascii) {
        reserve(ascii.length());
        for (int i = 0; i < ascii.length(); i++) {
            buffer[end++] = (byte) ascii.charAt(i);
        }
    }

    private void writeItemSeparator() {
        if (first) {
            first = false;
        } else {
            writeSeparator(itemSeparator);
        }
        if (encoder.indent != null) {
            writeNewline();
        }
    }

    private void writeSeparator(Separator separator) {
        if (separator.length < 0) {
            writeText(separator.string);
        } else {
            writeWord(separator.word, separator.length);
        }
    }

    private void writeNewline() {
        reserve(1);
        buffer[end++] = '\n';
        for (int i = 0; i < indentLevel; i++) {
            writeText(encoder.indent);
        }
    }

    private void writeText(TruffleString string) {
        setText(string);
        if (stride == 0) {
            reserve(length);
            System.arraycopy(text, offset, buffer, end, length);
            end += length;
        } else {
            flush(stride, length);
            appendWide(0, length);
        }
    }

    /** Moves all text to the wide buffer, and makes space for more characters. */
    private void flush(int newStride, int size) {
        int pending = end - flushed;
        int widerStride = Math.max(wideStride, newStride);
        long needed = (long) wideLength + pending + size << widerStride;
        if (wide == null || widerStride > wideStride || needed > wide.length) {
            byte[] larger = new byte[newCapacity(wide == null ? 0 : wide.length, needed)];
            if (wide != null) {
                copyChars(wide, 0, wideStride, larger, 0, widerStride, wideLength);
            }
            wide = larger;
            wideStride = widerStride;
        }
        copyChars(buffer, flushed, 0, wide, wideLength, wideStride, pending);
        wideLength += pending;
        flushed = end;
    }

    private void appendWide(int from, int to) {
        copyChars(text, offset + (from << stride), stride, wide, wideLength, wideStride, to - from);
        wideLength += to - from;
    }

    private void writeQuoted(TruffleString string) {
        setText(string);
        if (stride == 0) {
            writeQuotedBytes();
            return;
        }
        reserve(1);
        buffer[end++] = '"';
        if (asciiMask != 0) {
            for (int i = 0; i < length; i += WIDE_CHUNK) {
                writeEscapedChunk(i, Math.min(i + WIDE_CHUNK, length));
            }
        } else {
            writeQuotedWide();
        }
        reserve(1);
        buffer[end++] = '"';
    }

    /**
     * Marks the bytes that need an escape sequence by their highest bit. Only the lowest mark is
     * reliable.
     */
    private static long stops(long word, long asciiMask) {
        // Swaps '"' with the space, so that one comparison finds quotes and control characters.
        long quotes = (word ^ (('"' ^ ' ') * ONES)) - (' ' + 1) * ONES;
        long backslashes = (word ^ ('\\' * ONES)) - ONES;
        return (quotes | backslashes) & ~word & HIGH_BITS | (word | (word + ONES)) & asciiMask;
    }

    /** Copies the text eight bytes at a time, until there is something to escape. */
    private void writeQuotedBytes() {
        reserve(length + SLACK);
        byte[] input = text;
        byte[] target = buffer;
        int from = offset;
        int limit = from + length;
        int to = end;
        long mask = asciiMask;
        target[to++] = '"';
        while (from <= limit - 4 * Long.BYTES) {
            long word1 = (long) LONG_AT.get(input, from);
            long word2 = (long) LONG_AT.get(input, from + Long.BYTES);
            long word3 = (long) LONG_AT.get(input, from + 2 * Long.BYTES);
            long word4 = (long) LONG_AT.get(input, from + 3 * Long.BYTES);
            long marks = stops(word1, mask) | stops(word2, mask);
            marks |= stops(word3, mask) | stops(word4, mask);
            if (marks != 0) {
                break;
            }
            LONG_AT.set(target, to, word1);
            LONG_AT.set(target, to + Long.BYTES, word2);
            LONG_AT.set(target, to + 2 * Long.BYTES, word3);
            LONG_AT.set(target, to + 3 * Long.BYTES, word4);
            from += 4 * Long.BYTES;
            to += 4 * Long.BYTES;
        }
        while (from < limit) {
            int size = limit - from;
            long word;
            long marks;
            if (size >= Long.BYTES) {
                size = Long.BYTES;
                word = (long) LONG_AT.get(input, from);
                marks = stops(word, mask);
            } else {
                word = loadLast(input, from, size);
                marks = stops(word, mask) & ((1L << size * 8) - 1);
            }
            LONG_AT.set(target, to, word);
            if (marks == 0) {
                from += size;
                to += size;
                continue;
            }
            int plain = Long.numberOfTrailingZeros(marks) >> 3;
            from += plain;
            to += plain;
            if (target.length - to < limit - from + SLACK) {
                end = to;
                reserve(limit - from + SLACK);
                target = buffer;
            }
            long escape = ESCAPES[input[from++] & 0xFF];
            LONG_AT.set(target, to, escape);
            to += (int) (escape >>> 56);
        }
        target[to++] = '"';
        end = to;
    }

    /** Loads 1 to 7 bytes without reading beyond them. */
    private static long loadLast(byte[] input, int from, int size) {
        if (size >= Integer.BYTES) {
            return (int) INT_AT.get(input, from) & 0xFFFFFFFFL | ((int) INT_AT.get(input, from + size - Integer.BYTES) & 0xFFFFFFFFL) << (size - Integer.BYTES) * 8;
        }
        long word = input[from] & 0xFF;
        if (size > 1) {
            word |= (long) (input[from + (size >> 1)] & 0xFF) << (size >> 1) * 8 | (long) (input[from + size - 1] & 0xFF) << (size - 1) * 8;
        }
        return word;
    }

    /** Escapes everything outside of ASCII. */
    private void writeEscapedChunk(int from, int to) {
        reserve((to - from) * MAX_ESCAPED_LENGTH + SLACK);
        byte[] target = buffer;
        int position = end;
        byte[] input = text;
        int charStride = stride;
        int limit = offset + (to << charStride);
        for (int i = offset + (from << charStride); i < limit; i += 1 << charStride) {
            int c = charStride == 1 ? (char) CHAR_AT.get(input, i) : (int) INT_AT.get(input, i);
            if (c <= 0xFF) {
                long escape = ESCAPES[c];
                LONG_AT.set(target, position, escape);
                position += (int) (escape >>> 56);
                continue;
            }
            if (c > 0xFFFF) {
                int high = Character.highSurrogate(c);
                LONG_AT.set(target, position, UNICODE_ESCAPE | (long) HEX[high >> 8] << 16 | (long) HEX[high & 0xFF] << 32);
                position += MAX_ESCAPE_LENGTH;
                c = Character.lowSurrogate(c);
            }
            LONG_AT.set(target, position, UNICODE_ESCAPE | (long) HEX[c >> 8] << 16 | (long) HEX[c & 0xFF] << 32);
            position += MAX_ESCAPE_LENGTH;
        }
        end = position;
    }

    private static long unicodeEscape(int c) {
        return UNICODE_ESCAPE | (long) HEX[c >> 8] << 16 | (long) HEX[c & 0xFF] << 32;
    }

    /** Only escapes what needs to be escaped in JSON. */
    private void writeQuotedWide() {
        flush(stride, length + SLACK);
        int start = 0;
        for (int i = findWideStop(0, true); i < length; i = findWideStop(start, true)) {
            appendWide(start, i);
            start = i + 1;
            long escape = ESCAPES[wideCharAt(i)];
            reserve(Long.BYTES);
            LONG_AT.set(buffer, end, escape);
            end += (int) (escape >>> 56);
            flush(stride, length - i + SLACK);
        }
        appendWide(start, length);
    }
}
