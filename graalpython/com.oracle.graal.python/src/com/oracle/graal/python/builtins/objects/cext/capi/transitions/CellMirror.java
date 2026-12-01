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
package com.oracle.graal.python.builtins.objects.cext.capi.transitions;

import com.oracle.graal.python.builtins.objects.PythonAbstractObject;
import com.oracle.graal.python.builtins.objects.object.PythonObject;
import com.oracle.graal.python.builtins.objects.bytes.PBytes;
import com.oracle.graal.python.builtins.objects.capsule.PyCapsule;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.HandlePointerConverter;
import com.oracle.graal.python.builtins.objects.cext.structs.CFields;
import com.oracle.graal.python.runtime.nativeaccess.NativeMemory;
import com.oracle.graal.python.runtime.sequence.storage.NativeSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.SequenceStorage;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

/**
 * Values that C reads from a handle stub's two kind-specific words (cell + 24 and + 32, the
 * {@code ob_size} and {@code ob_item} words of {@code GraalPyVarObject}) instead of asking Java. Only
 * handle stubs (handle word negative) have these words: a stub of the handle table is allocated with
 * the size of its C struct only, so nothing is ever written to it. A word that was never written is
 * 0, which C treats as "ask Java".
 *
 * <ul>
 * <li>{@code bytes}: + 24 the length, + 32 the address of the bytes' native storage, or
 * {@link #BYTES_NOT_NATIVE} while the storage is managed (then the length is valid, the address
 * not). Written when the stub is created and whenever the storage changes: the storage is replaced
 * ({@code PBytesLike.setSequenceStorage}: C asked for the address, {@code _PyBytes_Resize}) or its
 * native memory moves or shrinks in place (the storage's mirror owner, see
 * {@link NativeSequenceStorage#attachMirror}). The native storage lives as long as the
 * {@code bytes}, so the address stays valid as long as CPython's {@code ob_sval} would.</li>
 * <li>{@code PyCapsule}: + 24 the pointer, + 32 the name. Written when the stub is created and by
 * {@link PyCapsule#setPointer} and {@link PyCapsule#setNamePtr}. A valid capsule has a non-NULL
 * pointer; C asks Java when the pointer word is NULL (which also raises the right error).</li>
 * </ul>
 */
public final class CellMirror {
    /** The first kind-specific word of a cell. */
    static final long WORD_A = 24;
    /** The second kind-specific word of a cell. */
    static final long WORD_B = 32;
    /** Second word of a {@code bytes} cell whose storage is managed: the length is valid. */
    public static final long BYTES_NOT_NATIVE = 1;

    private CellMirror() {
    }

    private static boolean isCell(long realStub) {
        return HandleStubs.isHandleStub(realStub);
    }

    /** The untagged stub of an object that has a native pointer, or 0. */
    private static long stubOf(PythonObject object) {
        long p = object.getNativePointer();
        if (p == PythonAbstractObject.UNINITIALIZED || !HandlePointerConverter.pointsToPyHandleSpace(p)) {
            return 0;
        }
        long stub = HandlePointerConverter.pointerToStub(p);
        return isCell(stub) ? stub : 0;
    }

    /** Writes a bytes stub's words (stub creation). */
    public static void writeBytes(PBytes bytes, long realStub) {
        assert CFields.GraalPyVarObject__ob_size.offset() == WORD_A;
        assert CFields.GraalPyVarObject__ob_item.offset() == WORD_B;
        if (!isCell(realStub)) {
            return;
        }
        SequenceStorage s = bytes.getSequenceStorage();
        long data;
        if (s instanceof NativeSequenceStorage ns) {
            ns.attachMirror(bytes);
            data = ns.getPtr();
        } else {
            data = BYTES_NOT_NATIVE;
        }
        NativeMemory.writeLong(realStub + WORD_A, s.length());
        NativeMemory.writeLong(realStub + WORD_B, data);
    }

    /** The storage of a bytes object that may have a stub changed. */
    @TruffleBoundary
    public static void syncBytes(PBytes bytes) {
        long stub = stubOf(bytes);
        if (stub != 0) {
            writeBytes(bytes, stub);
        }
    }

    /** Writes a capsule stub's words (stub creation). */
    public static void writeCapsule(PyCapsule capsule, long realStub) {
        if (!isCell(realStub)) {
            return;
        }
        NativeMemory.writeLong(realStub + WORD_A, capsule.getPointer());
        NativeMemory.writeLong(realStub + WORD_B, capsule.getNamePtr());
    }

    /** A capsule's pointer or name changed. */
    @TruffleBoundary
    public static void syncCapsule(PyCapsule capsule) {
        long stub = stubOf(capsule);
        if (stub != 0) {
            writeCapsule(capsule, stub);
        }
    }
}
