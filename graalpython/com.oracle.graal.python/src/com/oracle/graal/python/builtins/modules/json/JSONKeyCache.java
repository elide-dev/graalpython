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

import java.util.Arrays;

import com.oracle.graal.python.builtins.objects.common.EconomicMapStorage;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.strings.TruffleString;

/**
 * Remembers the object keys that a scanner has seen, so that documents with many similar objects
 * need only one string per key. Keys are identified by their undecoded text.
 */
final class JSONKeyCache {

    private static final int INITIAL_TABLE_SIZE = 32;
    private static final int MAX_KEYS = 1024;
    /** Longer keys are not worth keeping alive. */
    private static final int MAX_KEY_BYTES = 128;
    private static final int MAX_LAYOUT_KEYS = 64;
    /** Objects that end with the same key but differ otherwise should not replace each other forever. */
    private static final int MAX_LAYOUTS = 4;

    /** The keys of an object and their hash index, which is the same for all objects with these keys. */
    static final class Layout {
        final byte[] hashIndex;
        private final Object[] keys;

        private Layout(Object[] entries, byte[] hashIndex) {
            this.hashIndex = hashIndex;
            this.keys = new Object[entries.length / 2];
            for (int i = 0; i < keys.length; i++) {
                keys[i] = entries[i * 2];
            }
        }

        /** Keys in the cache are unique, so comparing references is enough. */
        boolean matches(Object[] entries) {
            if (entries.length != keys.length * 2) {
                return false;
            }
            for (int i = 0; i < keys.length; i++) {
                if (entries[i * 2] != keys[i]) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class Key {
        final TruffleString string;
        /** Number of characters in the document, without the quotes. */
        final int length;
        /**
         * Whether {@link #find} finds this key. Only those may be stored in {@link #next} and
         * {@link #firstInside}, otherwise documents with many different keys would never be freed.
         */
        final boolean isKept;
        private final int stride;
        private final int hash;
        /** The text up to and including the closing quote. */
        private final byte[] raw;
        /** The first and the last eight bytes of the text. They may overlap. */
        private final long firstWord;
        private final long lastWord;

        /** The key that was found after this one, and the first one in an object below it. */
        Key next;
        Key firstInside;

        /** The last objects that ended with this key, if several of them had the same keys. */
        Layout layout;
        private int closedCount;
        private int layoutsLeft = MAX_LAYOUTS;

        private Key(TruffleString string, byte[] raw, int length, int stride, int hash, boolean isKept) {
            this.string = string;
            this.raw = raw;
            this.length = length;
            this.stride = stride;
            this.hash = hash;
            this.isKept = isKept;
            boolean hasWords = raw.length >= Long.BYTES;
            this.firstWord = hasWords ? (long) JSONText.LONG_AT.get(raw, 0) : 0;
            this.lastWord = hasWords ? (long) JSONText.LONG_AT.get(raw, raw.length - Long.BYTES) : 0;
        }

        /** Remembers the layout of an object without duplicate keys when it is likely to come again. */
        void closedWith(Object[] entries, EconomicMapStorage storage) {
            if (!isKept || entries.length > 2 * MAX_LAYOUT_KEYS) {
                return;
            }
            if (closedCount != entries.length) {
                closedCount = entries.length;
            } else if (layoutsLeft > 0) {
                layoutsLeft--;
                layout = new Layout(entries, storage.copyHashIndex());
            }
        }

        /** Whether this key and its closing quote are at the given position. */
        boolean isAt(byte[] text, int index, int limit, int textStride) {
            int size = raw.length;
            if (limit - index < size || textStride != stride) {
                return false;
            }
            if (size < Long.BYTES) {
                for (int i = 0; i < size; i++) {
                    if (text[index + i] != raw[i]) {
                        return false;
                    }
                }
                return true;
            }
            return (long) JSONText.LONG_AT.get(text, index) == firstWord && (long) JSONText.LONG_AT.get(text, index + size - Long.BYTES) == lastWord &&
                            (size <= 2 * Long.BYTES || Arrays.equals(text, index, index + size, raw, 0, size));
        }
    }

    private Key root = new Key(null, PythonUtils.EMPTY_BYTE_ARRAY, 0, 0, 0, true);
    private Key[] table = new Key[INITIAL_TABLE_SIZE];
    private int size;

    /**
     * Starts over if there was no space left for all keys of the previous documents. Returns what
     * stands for the position before the first key.
     */
    Key startDocument() {
        if (size == MAX_KEYS) {
            table = new Key[INITIAL_TABLE_SIZE];
            size = 0;
            root = new Key(null, PythonUtils.EMPTY_BYTE_ARRAY, 0, 0, 0, true);
        }
        return root;
    }

    /** Finds the key with the given text, which must be followed by its closing quote. */
    Key find(byte[] text, int index, int length, int stride) {
        int bytes = length << stride;
        if (bytes > MAX_KEY_BYTES) {
            return null;
        }
        int hash = hash(text, index, bytes);
        int mask = table.length - 1;
        int slot = hash & mask;
        Key key;
        while ((key = table[slot]) != null) {
            if (key.hash == hash && key.length == length && key.isAt(text, index, text.length, stride)) {
                return key;
            }
            slot = (slot + 1) & mask;
        }
        return null;
    }

    /** Adds a key that {@link #find} did not find. */
    Key add(byte[] text, int index, int length, int stride, TruffleString string) {
        int bytes = length << stride;
        boolean keep = bytes <= MAX_KEY_BYTES && size < MAX_KEYS;
        int hash = keep ? hash(text, index, bytes) : 0;
        Key key = new Key(string, Arrays.copyOfRange(text, index, index + bytes + (1 << stride)), length, stride, hash, keep);
        if (keep) {
            if (++size > table.length / 2) {
                grow();
            }
            insert(table, key);
        }
        return key;
    }

    private void grow() {
        Key[] larger = new Key[table.length * 2];
        for (Key key : table) {
            if (key != null) {
                insert(larger, key);
            }
        }
        table = larger;
    }

    private static void insert(Key[] table, Key key) {
        int mask = table.length - 1;
        int slot = key.hash & mask;
        while (table[slot] != null) {
            slot = (slot + 1) & mask;
        }
        table[slot] = key;
    }

    private static int hash(byte[] text, int index, int size) {
        long hash = size;
        int i = 0;
        for (; i <= size - Long.BYTES; i += Long.BYTES) {
            hash = mix(hash, (long) JSONText.LONG_AT.get(text, index + i));
        }
        long rest = 0;
        for (; i < size; i++) {
            rest = rest << 8 | (text[index + i] & 0xFF);
        }
        hash = mix(hash, rest);
        return (int) (hash >>> 32);
    }

    private static long mix(long hash, long word) {
        long mixed = (hash ^ word) * 0x9E3779B97F4A7C15L;
        return mixed ^ (mixed >>> 32);
    }
}
