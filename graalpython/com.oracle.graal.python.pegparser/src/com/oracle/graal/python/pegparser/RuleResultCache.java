/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.pegparser;

import java.util.Arrays;

/**
 * Flat open-addressed packrat memoization cache used in the generated PEG parser, mapping
 * {@code (int tokenPos, int ruleId) -> (T node, int endPos)} without boxing or per-position nested
 * maps, backed by a 1-slot hot lookup cache for consecutive {@code hasResult}/{@code getResult}
 * pairs.
 */
class RuleResultCache<T> {

    private static final int INITIAL_CAPACITY = 256;
    private static final int MAX_RETAINED_CAPACITY = 65536;
    private static final long EMPTY_KEY = -1L;

    private final AbstractParser parser;

    private long[] keys;
    private int[] endPositions;
    private Object[] nodes;
    private int mask;
    private int size;
    private int maxSize;

    private long lastKey = EMPTY_KEY;
    private int lastEndPos;
    private Object lastNode;

    public RuleResultCache(AbstractParser parser) {
        this.parser = parser;
        initTable(INITIAL_CAPACITY);
    }

    private void initTable(int capacity) {
        this.keys = new long[capacity];
        Arrays.fill(this.keys, EMPTY_KEY);
        this.endPositions = new int[capacity];
        this.nodes = new Object[capacity];
        this.mask = capacity - 1;
        this.maxSize = maxLoad(capacity);
        this.size = 0;
        this.lastKey = EMPTY_KEY;
        this.lastEndPos = 0;
        this.lastNode = null;
    }

    private static int maxLoad(int capacity) {
        // 0.625 (<= 0.65) load factor without integer overflow up to 1 << 30.
        return (capacity >>> 3) * 5;
    }

    private static long packKey(int pos, int ruleId) {
        assert pos >= 0 && ruleId >= 0;
        return (((long) pos) << 32) | (ruleId & 0xFFFFFFFFL);
    }

    private static int firstSlot(long key, int mask) {
        long h = key;
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        return (int) h & mask;
    }

    public boolean hasResult(int pos, int ruleId) {
        long key = packKey(pos, ruleId);
        if (key == lastKey) {
            return true;
        }
        long[] ks = this.keys;
        int m = this.mask;
        int slot = firstSlot(key, m);
        while (true) {
            long k = ks[slot];
            if (k == EMPTY_KEY) {
                return false;
            }
            if (k == key) {
                lastKey = key;
                lastEndPos = endPositions[slot];
                lastNode = nodes[slot];
                return true;
            }
            slot = (slot + 1) & m;
        }
    }

    @SuppressWarnings("unchecked")
    public T getResult(int pos, int ruleId) {
        long key = packKey(pos, ruleId);
        if (key == lastKey) {
            parser.reset(lastEndPos);
            return (T) lastNode;
        }
        long[] ks = this.keys;
        int m = this.mask;
        int slot = firstSlot(key, m);
        while (true) {
            long k = ks[slot];
            if (k == key) {
                int endPos = endPositions[slot];
                Object node = nodes[slot];
                lastKey = key;
                lastEndPos = endPos;
                lastNode = node;
                parser.reset(endPos);
                return (T) node;
            }
            if (k == EMPTY_KEY) {
                throw new IllegalStateException("Missing cached parser result for pos=" + pos + ", ruleId=" + ruleId);
            }
            slot = (slot + 1) & m;
        }
    }

    public T putResult(int pos, int ruleId, T node) {
        long key = packKey(pos, ruleId);
        int endPos = parser.mark();
        long[] ks = this.keys;
        int m = this.mask;
        int slot = firstSlot(key, m);
        while (true) {
            long k = ks[slot];
            if (k == EMPTY_KEY) {
                ks[slot] = key;
                endPositions[slot] = endPos;
                nodes[slot] = node;
                lastKey = key;
                lastEndPos = endPos;
                lastNode = node;
                if (++size > maxSize) {
                    rehash();
                }
                return node;
            }
            if (k == key) {
                endPositions[slot] = endPos;
                nodes[slot] = node;
                lastKey = key;
                lastEndPos = endPos;
                lastNode = node;
                return node;
            }
            slot = (slot + 1) & m;
        }
    }

    private void rehash() {
        long[] oldKeys = this.keys;
        int[] oldEndPositions = this.endPositions;
        Object[] oldNodes = this.nodes;
        int oldCapacity = oldKeys.length;
        if (oldCapacity >= (1 << 30)) {
            throw new OutOfMemoryError("RuleResultCache capacity exceeded");
        }
        int newCapacity = oldCapacity << 1;
        int newMask = newCapacity - 1;
        long[] newKeys = new long[newCapacity];
        Arrays.fill(newKeys, EMPTY_KEY);
        int[] newEndPositions = new int[newCapacity];
        Object[] newNodes = new Object[newCapacity];
        for (int i = 0; i < oldCapacity; i++) {
            long k = oldKeys[i];
            if (k != EMPTY_KEY) {
                int slot = firstSlot(k, newMask);
                while (newKeys[slot] != EMPTY_KEY) {
                    slot = (slot + 1) & newMask;
                }
                newKeys[slot] = k;
                newEndPositions[slot] = oldEndPositions[i];
                newNodes[slot] = oldNodes[i];
            }
        }
        this.keys = newKeys;
        this.endPositions = newEndPositions;
        this.nodes = newNodes;
        this.mask = newMask;
        this.maxSize = maxLoad(newCapacity);
    }

    public void clear() {
        if (keys.length > MAX_RETAINED_CAPACITY) {
            initTable(INITIAL_CAPACITY);
        } else {
            if (size > 0) {
                Arrays.fill(keys, EMPTY_KEY);
                Arrays.fill(nodes, null);
                size = 0;
            }
            lastKey = EMPTY_KEY;
            lastEndPos = 0;
            lastNode = null;
        }
    }
}
