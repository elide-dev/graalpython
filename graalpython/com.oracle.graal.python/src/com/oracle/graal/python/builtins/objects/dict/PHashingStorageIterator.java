/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.builtins.objects.dict;

import static com.oracle.truffle.api.CompilerDirectives.SLOWPATH_PROBABILITY;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.Nullable;
import com.oracle.graal.python.builtins.objects.common.DynamicObjectStorage;
import com.oracle.graal.python.builtins.objects.common.HashingStorage;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageLen;
import com.oracle.graal.python.builtins.objects.common.PHashingCollection;
import com.oracle.graal.python.builtins.objects.iterator.PBuiltinIterator;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.object.Shape;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;

public abstract class PHashingStorageIterator extends PBuiltinIterator {

    private int size;
    private HashingStorageNodes.@Nullable HashingStorageIterator iterator;
    /*
     * Only dynamic-object cursors need their previous storage to translate a property index.
     * Holding an old economic map here would keep cleared entries alive until the next advance.
     * Foreign iterators have no owner and always need the actual storage.
     */
    private @Nullable PHashingCollection owner;
    private @Nullable HashingStorage storage;

    public PHashingStorageIterator(Object clazz, Shape instanceShape, HashingStorage storage, HashingStorageNodes.HashingStorageIterator iterator, int size, @Nullable Object owner) {
        super(clazz, instanceShape);
        this.iterator = iterator;
        this.size = size;
        this.owner = owner instanceof PHashingCollection collectionOwner ? collectionOwner : null;
        this.storage = cursorStorage(storage);
    }

    private @Nullable HashingStorage cursorStorage(HashingStorage current) {
        return owner == null || current instanceof DynamicObjectStorage ? current : null;
    }

    protected PHashingStorageIterator(PHashingStorageIterator original, PythonLanguage language) {
        super(original, language);
        this.iterator = original.iterator != null ? original.iterator.copy() : null;
        this.size = original.size;
        this.owner = original.owner;
        this.storage = original.storage;
    }

    public final HashingStorageNodes.@Nullable HashingStorageIterator getIterator() {
        return iterator;
    }

    public final @Nullable HashingStorage getCurrentStorage() {
        if (owner != null) {
            return owner.getDictStorage();
        }
        return storage;
    }

    public final void refreshStorage(Node inliningTarget, HashingStorage current, InlinedBranchProfile storageChanged) {
        HashingStorage next = cursorStorage(current);
        if (CompilerDirectives.injectBranchProbability(SLOWPATH_PROBABILITY, next != storage)) {
            storageChanged.enter(inliningTarget);
            if (iterator == null) {
                throw CompilerDirectives.shouldNotReachHere();
            }
            iterator.checkStorageTransition(storage, current);
            storage = next;
        }
    }

    public final int lengthHint(Node inliningTarget, HashingStorageLen lenNode) {
        if (size < 0 || isExhausted()) {
            return 0;
        }
        HashingStorage currentStorage = getCurrentStorage();
        if (currentStorage == null || lenNode.execute(inliningTarget, currentStorage) != size) {
            return 0;
        }
        return Math.max(0, size - getIndex());
    }

    public final void markSizeChanged() {
        // A size-change error stays in effect even if the collection returns to its original size.
        size = -1;
        storage = null;
        iterator = null;
    }

    public final void exhaust() {
        owner = null;
        storage = null;
        iterator = null;
        setExhausted();
    }

    public final int getSize() {
        return size;
    }
}
