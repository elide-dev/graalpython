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
package com.oracle.graal.python.builtins.objects.deque;

import java.util.Arrays;

import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.objects.object.PythonBuiltinObject;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.object.Shape;

/**
 * A power-of-two circular ring-buffer backing {@code collections.deque} with inlined {@code O(1)}
 * end operations and random-access indexing.
 */
public final class PDeque extends PythonBuiltinObject {
    private static final int INITIAL_CAPACITY = 16;

    private Object[] elements = new Object[INITIAL_CAPACITY];
    private int head;
    private int size;
    private int maxLength = -1;

    /**
     * Modification counter checked during iteration and comparison callbacks to match CPython's
     * mutation detection semantics.
     */
    private int state;

    public PDeque(Object cls, Shape instanceShape) {
        super(cls, instanceShape);
    }

    public int getSize() {
        return size;
    }

    public int getMaxLength() {
        return maxLength;
    }

    void setMaxLength(int maxLength) {
        this.maxLength = maxLength;
    }

    public int getState() {
        return state;
    }

    Object getItemFast(int idx) {
        assert 0 <= idx && idx < size;
        return elements[(head + idx) & (elements.length - 1)];
    }

    void setItemFast(int idx, Object value) {
        assert 0 <= idx && idx < size && value != null;
        elements[(head + idx) & (elements.length - 1)] = value;
    }

    void append(Object value) {
        append(null, value);
    }

    void append(Node inliningTarget, Object value) {
        assert maxLength == -1 || size <= maxLength;
        if (maxLength == 0) {
            state++;
            return;
        }
        if (maxLength > 0 && size == maxLength) {
            int mask = elements.length - 1;
            int tail = (head + size) & mask;
            elements[head] = null;
            elements[tail] = value;
            head = (head + 1) & mask;
            state++;
            return;
        }
        if (size == elements.length) {
            grow(inliningTarget);
        }
        elements[(head + size) & (elements.length - 1)] = value;
        size++;
        state++;
        assert maxLength == -1 || size <= maxLength;
    }

    void appendLeft(Object value) {
        appendLeft(null, value);
    }

    void appendLeft(Node inliningTarget, Object value) {
        assert maxLength == -1 || size <= maxLength;
        if (maxLength == 0) {
            state++;
            return;
        }
        if (maxLength > 0 && size == maxLength) {
            int mask = elements.length - 1;
            int last = (head + size - 1) & mask;
            elements[last] = null;
            head = (head - 1) & mask;
            elements[head] = value;
            state++;
            return;
        }
        if (size == elements.length) {
            grow(inliningTarget);
        }
        head = (head - 1) & (elements.length - 1);
        elements[head] = value;
        size++;
        state++;
        assert maxLength == -1 || size <= maxLength;
    }

    @TruffleBoundary
    private void grow(Node inliningTarget) {
        int oldCap = elements.length;
        int newCap = oldCap << 1;
        if (newCap < 0 || !PythonUtils.canAllocateArrayBytes((long) newCap * Long.BYTES)) {
            throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.MemoryError);
        }
        Object[] newElements;
        try {
            newElements = new Object[newCap];
        } catch (OutOfMemoryError e) {
            throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.MemoryError);
        }
        int right = oldCap - head;
        System.arraycopy(elements, head, newElements, 0, right);
        if (head > 0) {
            System.arraycopy(elements, 0, newElements, right, head);
        }
        elements = newElements;
        head = 0;
    }

    /**
     * Returns {@code null} if empty.
     */
    Object pop() {
        if (size == 0) {
            state++;
            return null;
        }
        int last = (head + size - 1) & (elements.length - 1);
        Object res = elements[last];
        elements[last] = null;
        size--;
        state++;
        return res;
    }

    /**
     * Returns {@code null} if empty.
     */
    Object popLeft() {
        if (size == 0) {
            state++;
            return null;
        }
        Object res = elements[head];
        elements[head] = null;
        head = (head + 1) & (elements.length - 1);
        size--;
        state++;
        return res;
    }

    /**
     * Returns {@code null} if empty.
     */
    Object peekLeft() {
        return size == 0 ? null : elements[head];
    }

    Object[] toArraySnapshot() {
        if (size == 0) {
            return PythonUtils.EMPTY_OBJECT_ARRAY;
        }
        Object[] out = new Object[size];
        int right = Math.min(size, elements.length - head);
        PythonUtils.arraycopy(elements, head, out, 0, right);
        int rem = size - right;
        if (rem > 0) {
            PythonUtils.arraycopy(elements, 0, out, right, rem);
        }
        return out;
    }

    void addAll(Node inliningTarget, Object[] items) {
        for (Object item : items) {
            append(inliningTarget, item);
        }
    }

    void addAll(Node inliningTarget, PDeque other) {
        int otherSize = other.size;
        for (int i = 0; i < otherSize; i++) {
            append(inliningTarget, other.getItemFast(i));
        }
    }

    public void clear() {
        if (size > 0) {
            if (elements.length > INITIAL_CAPACITY) {
                elements = new Object[INITIAL_CAPACITY];
            } else {
                Arrays.fill(elements, null);
            }
            head = 0;
            size = 0;
        }
        state++;
    }

    void reverse() {
        int mask = elements.length - 1;
        int half = size >> 1;
        for (int i = 0; i < half; i++) {
            int left = (head + i) & mask;
            int right = (head + size - 1 - i) & mask;
            Object tmp = elements[left];
            elements[left] = elements[right];
            elements[right] = tmp;
        }
    }

    void delItem(int idx) {
        assert 0 <= idx && idx < size;
        int mask = elements.length - 1;
        int phys = (head + idx) & mask;
        int last = (head + size - 1) & mask;
        if (idx < (size >> 1)) {
            if (phys >= head) {
                if (idx > 0) {
                    PythonUtils.arraycopy(elements, head, elements, head + 1, idx);
                }
            } else {
                if (phys > 0) {
                    PythonUtils.arraycopy(elements, 0, elements, 1, phys);
                }
                elements[0] = elements[mask];
                int rightCount = mask - head;
                if (rightCount > 0) {
                    PythonUtils.arraycopy(elements, head, elements, head + 1, rightCount);
                }
            }
            elements[head] = null;
            head = (head + 1) & mask;
        } else {
            int numMoved = size - 1 - idx;
            if (last >= phys) {
                if (numMoved > 0) {
                    PythonUtils.arraycopy(elements, phys + 1, elements, phys, numMoved);
                }
            } else {
                int rightCount = mask - phys;
                if (rightCount > 0) {
                    PythonUtils.arraycopy(elements, phys + 1, elements, phys, rightCount);
                }
                elements[mask] = elements[0];
                if (last > 0) {
                    PythonUtils.arraycopy(elements, 1, elements, 0, last);
                }
            }
            elements[last] = null;
        }
        size--;
        state++;
    }

    public void setItem(int idx, Object value) {
        if (value != null) {
            setItemFast(idx, value);
        } else {
            delItem(idx);
        }
    }
}
