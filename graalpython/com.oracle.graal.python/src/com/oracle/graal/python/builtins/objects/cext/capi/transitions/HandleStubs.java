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

import static com.oracle.graal.python.builtins.objects.object.PythonObject.MANAGED_REFCNT;

import java.util.function.LongConsumer;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.HandleStubSupport;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.graal.python.builtins.objects.cext.capi.CApiGCSupport.GCListRemoveNode;
import com.oracle.graal.python.builtins.objects.cext.capi.CApiGCSupport.PyObjectGCTrackNode;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.HandleContext;
import com.oracle.graal.python.builtins.objects.cext.structs.CFields;
import com.oracle.graal.python.builtins.objects.cext.structs.CFields;
import com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess;
import com.oracle.graal.python.builtins.objects.cext.structs.CStructs;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.objects.cext.capi.CApiContext;
import com.oracle.graal.python.builtins.objects.cext.capi.ExternalFunctionInvoker;
import com.oracle.graal.python.builtins.objects.cext.capi.NativeCAPISymbol;
import com.oracle.graal.python.builtins.objects.str.PString;
import com.oracle.graal.python.builtins.objects.str.StringNodes;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.graal.python.runtime.nativeaccess.NativeMemory;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

import sun.misc.Unsafe;

/**
 * Native stubs of managed objects whose reference count the Java collector reads ("handle stubs").
 *
 * <p>
 * A handle stub is a 64-byte cell from a per-context pool:
 *
 * <pre>
 * cell + 0   PyGC_Head (16 bytes; used if the type has Py_TPFLAGS_HAVE_GC, else zero)
 * cell + 16  PyObject* (tagged with bit 63 like every stub)
 *            + 0   ob_refcnt
 *            + 8   ob_type
 *            + 16  handle word: the Java object's address | bit 63 (written by the collector)
 *            + 24  kind-specific fields of GraalPyVarObject / GraalPyFloatObject (16 bytes)
 *            + 40  flags word (FLAG_*), linked into the dead list by the collector once the object died
 * </pre>
 *
 * The handle word occupies today's {@code handle_table_index} field and its padding; a negative word
 * tells C and Java that this is a handle stub, a non-negative one that it is a stub of the handle
 * table. Only {@code GraalPyObject}, {@code GraalPyVarObject} and {@code GraalPyFloatObject} layouts
 * without extra bytes get handle stubs, so every kind-specific field lies inside the cell at the
 * same offset as in a {@code malloc}'d stub.
 *
 * <p>
 * Ownership of the words: the collector writes only the handle word (and, after the object died,
 * the link bits of the flags word). C and Java write {@code ob_refcnt}. Java writes the
 * {@code FLAG_*} bits under the GIL and through {@link HandleStubSupport#setFlags}, which is atomic
 * with respect to the collector. While {@code ob_refcnt > MANAGED_REFCNT} and {@link #FLAG_WEAK} is
 * clear, the object is a root of the Java collector. {@code Py_INCREF} and {@code Py_DECREF} are
 * plain memory operations unless a flag in {@link #SLOW_INCREF_FLAGS} is set; then an increment
 * clears {@link #FLAG_WEAK} itself, in C ({@code object.c}: a collection while this thread runs C
 * code with the GIL writes no flags word, and one after it enters Java must already see the
 * flag clear), and calls {@link #makeStrong}.
 *
 * <p>
 * Native code changes counts only with the GIL. The registry's owner word names the thread that
 * holds the GIL ({@link #gilAcquired}, {@link #gilReleasing}); while that thread runs C code during
 * a collection, the collector treats every stub as a root, since C could move a counted reference
 * from a stub not yet read to one already read.
 *
 * <p>
 * When the object dies, the collector marks the stub dead (handle word {@code = bit 63}) and lists
 * it. {@link #drain} runs only where handle stubs are allocated and where the C cycle collector or
 * {@code gc.collect} starts, under the GIL and never during a C collection: it subtracts
 * {@code MANAGED_REFCNT}, unlinks the stub from the C collector's lists, and returns the cell to
 * the pool if no native reference remains. Otherwise C's last {@code Py_DECREF} returns it through
 * {@link #release}. No extension code runs in either.
 *
 * <p>
 * <b>Native strings</b> (unicodeobject.c, "Native strings") are registered in the same registry:
 * a {@code GraalPyUnicodeObject} has its count, handle word and flags word ({@code handle_flags})
 * at the same offsets as a cell, and its flags word is always 0 while it lives. C creates them
 * without a Java object; the handle word is then {@link #NSTR_UNBOUND} and the string is not
 * registered. The first time Java resolves such a pointer, {@link #bindNativeString} creates its
 * peer (an unmaterialized {@link PString}), adds {@code MANAGED_REFCNT} to the count and binds the
 * string to the peer. When the peer died, {@link #drain} frees the string through C (the memory
 * comes from C's {@code PyObject_Malloc}). They are told apart from cells by their type (a cell is
 * never a str).
 */
public final class HandleStubs {
    private static final Unsafe UNSAFE = PythonUtils.initUnsafe();

    static final long COUNT_OFFSET = 0;
    public static final long HANDLE_OFFSET = 16;
    static final long FLAGS_OFFSET = 40;
    static final long GC_HEAD_SIZE = 16;
    static final long CELL_SIZE = 64;
    private static final long CELLS_PER_SLAB = 1024;

    /** The C cycle collector made this object weak although C still counts references to it. */
    public static final long FLAG_WEAK = 1;
    /** A GC type whose stub is not in the C cycle collector's lists. */
    public static final long FLAG_UNTRACKED = 2;
    /** The type has {@code Py_TPFLAGS_HAVE_GC}: the cell's {@code PyGC_Head} is used. */
    public static final long FLAG_GC = 4;
    /** An increment from C with one of these set goes out of line. */
    public static final long SLOW_INCREF_FLAGS = FLAG_WEAK | FLAG_UNTRACKED;

    private static final long DEAD = HandleStubSupport.MARK_BIT;
    /** Handle word of a native string that has no peer yet (see unicodeobject.c). */
    public static final long NSTR_UNBOUND = HandleStubSupport.MARK_BIT | 1;
    /** Native strings freed by one downcall. */
    private static final int NSTR_FREE_BATCH = 1024;
    /** Names of the C counters (unicodeobject.c, enum NSTR_*). */
    static final String[] NSTR_COUNTER_NAMES = {"new", "utf8", "kind", "ascii", "other", "freedByC", "fallback", "utf8Cache", "resized", "live"};
    /** Index of C's counter of allocated native strings. */
    private static final int NSTR_LIVE = 9;

    private final HandleContext handleContext;
    private long registry;
    private long deadCountAddress;
    /* the registry's owner word (see gilAcquired), 0 without a registry */
    private long nativeOwnerAddress;
    private boolean disabled;
    private long freeList;

    /* Counters, only with CApiGCStats enabled (it prints them). */
    long slabs;
    long cellsAllocated;
    long cellsFreed;
    long drained;
    long drainedKept;
    long releasedByNative;
    long slowIncRefs;
    long gilAcquisitions;

    /* Native strings: the native address of PyUnicode_Type, C's counters (0 until C asked). */
    private long strType;
    private long nstrCounters;
    private int nstrCounterCount;
    private long nstrFreeBuffer;
    private int nstrFreePending;
    /* Counters, only with CApiGCStats enabled. */
    long nstrPeers;
    long nstrFreedInDrain;
    long nstrKept;
    long nstrFromJava;

    /** Strings Python created get a native copy of their characters up to this many code points. */
    static final int NSTR_COPY_LIMIT = 4096;

    HandleStubs(HandleContext handleContext) {
        this.handleContext = handleContext;
    }

    private static HandleStubSupport support() {
        return ImageSingletons.lookup(HandleStubSupport.class);
    }

    /** True if handle stubs can be used at all (a native image whose collector supports them). */
    static boolean isSupported() {
        return ImageInfo.inImageRuntimeCode() && ImageSingletons.contains(HandleStubSupport.class);
    }

    /**
     * Is this untagged stub pointer a handle stub? One load of the handle word. Stubs of the handle
     * table have a small positive index there.
     */
    public static boolean isHandleStub(long stub) {
        return UNSAFE.getLong(stub + HANDLE_OFFSET) < 0;
    }

    /** A handle stub whose object died (the handle word is exactly bit 63). */
    public static boolean isDead(long stub) {
        return UNSAFE.getLong(stub + HANDLE_OFFSET) == DEAD;
    }

    static void writeCount(long stub, long count) {
        UNSAFE.putLong(stub + COUNT_OFFSET, count);
    }

    public static long readFlags(long stub) {
        return UNSAFE.getLong(stub + FLAGS_OFFSET) & HandleStubSupport.EMBEDDER_FLAGS;
    }

    /** The object of a live handle stub, or null if it died. */
    Object get(long stub) {
        long r = registry;
        if (r == 0) {
            // disposed: every stub was marked dead
            return null;
        }
        return support().get(r, stub);
    }

    /** True if this context gives managed objects handle stubs (see {@link #activate}). */
    public boolean isActive() {
        return registry != 0;
    }

    /**
     * Creates the registry, at C API initialization with the GIL held, before any stub is
     * allocated. Handle stubs stay off if the collector does not support them (the JVM) or the
     * registry cannot be created.
     */
    @TruffleBoundary
    public void activate(PythonContext context) {
        assert context.ownsGil();
        if (registry != 0 || disabled) {
            return;
        }
        if (!isSupported()) {
            disabled = true;
            return;
        }
        assert CStructs.PyGC_Head.size() == GC_HEAD_SIZE;
        assert CFields.GraalPyObject__handle_table_index.offset() == HANDLE_OFFSET;
        assert CStructs.GraalPyVarObject.size() + GC_HEAD_SIZE <= FLAGS_OFFSET + GC_HEAD_SIZE;
        assert CStructs.GraalPyFloatObject.size() <= FLAGS_OFFSET;
        // native strings use the same registry: same count, handle and flags words
        assert CFields.GraalPyUnicodeObject__handle_flags.offset() == FLAGS_OFFSET;
        long r = support().createRegistry(COUNT_OFFSET, HANDLE_OFFSET, FLAGS_OFFSET, FLAG_WEAK, MANAGED_REFCNT);
        if (r == 0) {
            disabled = true;
            return;
        }
        deadCountAddress = support().deadCountAddress(r);
        registry = r;
        nativeOwnerAddress = support().nativeOwnerAddress(r);
        gilAcquired();
    }

    /**
     * The current thread got the GIL: it may run C code that changes counts. Called in Java code
     * (the owner word must not change during a collection), after each acquisition.
     */
    public void gilAcquired() {
        long a = nativeOwnerAddress;
        if (a != 0) {
            UNSAFE.putLong(a, CurrentIsolate.getCurrentThread().rawValue());
            if (CApiGCStats.enabled) {
                gilAcquisitions++;
            }
        }
    }

    /** The current thread is about to release the GIL (if it holds it). */
    public void gilReleasing() {
        long a = nativeOwnerAddress;
        if (a != 0 && UNSAFE.getLong(a) == CurrentIsolate.getCurrentThread().rawValue()) {
            UNSAFE.putLong(a, 0);
        }
    }

    /**
     * Pops a cell and binds it to {@code object}. Returns the untagged {@code PyObject*}; the
     * caller writes {@code ob_type} and the kind-specific fields. On failure nothing is acquired:
     * the cell goes back to the pool and the result is 0.
     */
    long allocate(Object object, long initialRefCount, boolean gc, boolean untracked) {
        assert registry != 0;
        long cell = freeList;
        if (cell == 0) {
            cell = refill();
        }
        freeList = UNSAFE.getLong(cell);
        UNSAFE.setMemory(cell, CELL_SIZE, (byte) 0);
        long stub = cell + GC_HEAD_SIZE;
        UNSAFE.putLong(stub + COUNT_OFFSET, initialRefCount);
        UNSAFE.putLong(stub + FLAGS_OFFSET, (gc ? FLAG_GC : 0) | (untracked ? FLAG_UNTRACKED : 0));
        if (!support().bind(registry, stub, object)) {
            pushFree(cell);
            return 0;
        }
        if (CApiGCStats.enabled) {
            cellsAllocated++;
        }
        return stub;
    }

    @TruffleBoundary
    private long refill() {
        /* 64 bytes more so that every cell can start on a 64-byte boundary (one cache line). */
        long slab = NativeMemory.malloc(CELL_SIZE * CELLS_PER_SLAB + CELL_SIZE);
        long first = (slab + CELL_SIZE - 1) & ~(CELL_SIZE - 1);
        if (CApiGCStats.enabled) {
            slabs++;
        }
        long head = 0;
        for (long i = CELLS_PER_SLAB - 1; i >= 0; i--) {
            long c = first + i * CELL_SIZE;
            UNSAFE.putLong(c, head);
            head = c;
        }
        return head;
    }

    private void pushFree(long cell) {
        UNSAFE.putLong(cell, freeList);
        freeList = cell;
    }

    /**
     * Returns a dead stub's cell to the pool. Poisons it first: a use after free reads type NULL and
     * a dead handle word, so Java resolves it to "dead".
     */
    private void freeCell(PythonContext context, long stub, long flags) {
        if ((flags & FLAG_GC) != 0) {
            /* The allocation counted it in generation 0 (as for every GC stub); undo that. */
            long gcState = context.getCApiContext().getGCState();
            long generations = CStructAccess.getFieldPtr(gcState, CFields.GCState__generations);
            int count = CStructAccess.readStructArrayIntField(generations, 0, CFields.GCGeneration__count);
            if (count > 0) {
                CStructAccess.writeStructArrayIntField(generations, 0, CFields.GCGeneration__count, count - 1);
            }
        }
        UNSAFE.putLong(stub + COUNT_OFFSET, 0);
        UNSAFE.putLong(stub + 8, 0);
        UNSAFE.putLong(stub + HANDLE_OFFSET, DEAD);
        UNSAFE.putLong(stub + FLAGS_OFFSET, 0);
        pushFree(stub - GC_HEAD_SIZE);
        if (CApiGCStats.enabled) {
            cellsFreed++;
        }
    }

    /** Unlinks a GC stub from whatever C collector list it is in. */
    private static void untrack(long stub, long flags) {
        if ((flags & FLAG_GC) != 0 && UNSAFE.getLong(stub - GC_HEAD_SIZE) != 0) {
            GCListRemoveNode.executeUncached(stub);
        }
    }

    /** True if dead stubs are waiting: one load. */
    boolean isDrainPending() {
        long a = deadCountAddress;
        return a != 0 && UNSAFE.getLong(a) != 0;
    }

    public void drainIfPending(PythonContext context) {
        if (isDrainPending()) {
            drain(context);
        }
    }

    /**
     * Processes the stubs whose objects died. Not while the C cycle collector runs (its lists are
     * being walked) and not after the C API was finalized. Runs no extension code.
     */
    void drain(PythonContext context) {
        drain(context, null);
    }

    /**
     * {@link #drain}; {@code onKept}, if not null, gets the tagged pointer of every stub kept for C's
     * last {@code Py_DECREF} (for tests).
     */
    @TruffleBoundary
    public void drain(PythonContext context, LongConsumer onKept) {
        CApiTransitions.PollingState state = handleContext.referenceQueuePollingState;
        if (registry == 0 || (state != CApiTransitions.PollingState.RQ_READY && state != CApiTransitions.PollingState.RQ_POLLING)) {
            return;
        }
        assert context.ownsGil();
        HandleStubSupport s = support();
        long stub = s.takeDead(registry);
        while (stub != 0) {
            long next = s.nextDead(registry, stub);
            long flags = readFlags(stub);
            /* the detached stub is the embedder's again: clear the link bits */
            UNSAFE.putLong(stub + FLAGS_OFFSET, flags);
            if (UNSAFE.getLong(stub + 8) == strType && strType != 0) {
                drainNativeString(stub);
                stub = next;
                continue;
            }
            untrack(stub, flags);
            long rc = UNSAFE.getLong(stub + COUNT_OFFSET) - MANAGED_REFCNT;
            if (CApiGCStats.enabled) {
                drained++;
            }
            if (rc <= 0) {
                freeCell(context, stub, flags);
            } else {
                /*
                 * C still counts references (a cycle the C collector made weak). The object is gone;
                 * C's last Py_DECREF returns the cell (release).
                 */
                UNSAFE.putLong(stub + COUNT_OFFSET, rc);
                if (CApiGCStats.enabled) {
                    drainedKept++;
                }
                if (onKept != null) {
                    onKept.accept(CApiTransitions.HandlePointerConverter.stubToPointer(stub));
                }
            }
            stub = next;
        }
        flushNativeStringFrees();
        if (CApiGCStats.enabled) {
            CApiGCStats.report(handleContext, null);
        }
    }

    /** A native string whose peer died: free it now, or leave it to C's last Py_DECREF. */
    private void drainNativeString(long stub) {
        long rc = UNSAFE.getLong(stub + COUNT_OFFSET) - MANAGED_REFCNT;
        if (CApiGCStats.enabled) {
            drained++;
        }
        if (rc <= 0) {
            queueNativeStringFree(stub);
            if (CApiGCStats.enabled) {
                nstrFreedInDrain++;
            }
        } else {
            /* C still holds references (the registry was destroyed meanwhile): C frees it */
            UNSAFE.putLong(stub + COUNT_OFFSET, rc);
            if (CApiGCStats.enabled) {
                nstrKept++;
            }
        }
    }

    /** Frees a native string that nothing references with the next batch (C's free). */
    private void queueNativeStringFree(long stub) {
        UNSAFE.putLong(stub + COUNT_OFFSET, 0);
        if (nstrFreeBuffer == 0) {
            try {
                nstrFreeBuffer = NativeMemory.malloc(NSTR_FREE_BATCH * Long.BYTES);
            } catch (OutOfMemoryError e) {
                /*
                 * No buffer (so nothing is pending): free this string alone, without allocating. Its
                 * count word holds its own address as the one-element array.
                 */
                UNSAFE.putLong(stub + COUNT_OFFSET, stub);
                try {
                    ExternalFunctionInvoker.invokeBULK_DEALLOC(CApiContext.getNativeSymbol(null, NativeCAPISymbol.FUN_NATIVE_STR_BULK_FREE).getAddress(), stub + COUNT_OFFSET, 1);
                } catch (Throwable t) {
                    throw CompilerDirectives.shouldNotReachHere(t);
                }
                return;
            }
        }
        UNSAFE.putLong(nstrFreeBuffer + (long) nstrFreePending * Long.BYTES, stub);
        nstrFreePending++;
        if (nstrFreePending == NSTR_FREE_BATCH) {
            flushNativeStringFrees();
        }
    }

    private void flushNativeStringFrees() {
        if (nstrFreePending > 0) {
            int n = nstrFreePending;
            nstrFreePending = 0;
            try {
                ExternalFunctionInvoker.invokeBULK_DEALLOC(CApiContext.getNativeSymbol(null, NativeCAPISymbol.FUN_NATIVE_STR_BULK_FREE).getAddress(), nstrFreeBuffer, n);
            } catch (Throwable t) {
                throw CompilerDirectives.shouldNotReachHere(t);
            }
        }
    }

    /**
     * C asks once whether it may create native strings ({@code GraalPyPrivate_NativeStr_Init}):
     * 0 no, 1 yes, 2 yes and count (CApiGCStats). Yes if this context has a registry; C's counters
     * are at {@code counters}.
     */
    @TruffleBoundary
    public int initNativeStrings(long counters, int counterCount, long pyUnicodeType) {
        if (!isActive()) {
            return 0;
        }
        nstrCounters = counters;
        nstrCounterCount = counterCount;
        strType = pyUnicodeType;
        return CApiGCStats.enabled ? 2 : 1;
    }

    /**
     * The first time Java resolves a native string without a peer: creates the peer (an
     * unmaterialized str whose characters stay in the native string until Java needs them) and binds
     * the string to it. The caller holds a reference (C passed the pointer), so the count is at
     * least 1. Nothing is registered before {@code bind}, so a collection in between does not see
     * the string. As for cells, the string is bound with the count {@code MANAGED_REFCNT} and gets
     * its real count (C's references plus {@code MANAGED_REFCNT}) last; the peer is in a local until
     * then, and from then on the string is a root of the collector while C holds references.
     */
    @TruffleBoundary
    public PString bindNativeString(PythonContext context, long stub, long pointer) {
        assert UNSAFE.getLong(stub + HANDLE_OFFSET) == NSTR_UNBOUND && UNSAFE.getLong(stub + COUNT_OFFSET) > 0;
        drainIfPending(context);
        PString peer = PFactory.createString(context.getLanguage(), null);
        peer.setNativePointer(pointer);
        long nativeRefs = UNSAFE.getLong(stub + COUNT_OFFSET);
        UNSAFE.putLong(stub + COUNT_OFFSET, MANAGED_REFCNT);
        long r = registry;
        if (r == 0 || !support().bind(r, stub, peer)) {
            UNSAFE.putLong(stub + COUNT_OFFSET, nativeRefs);
            peer.clearNativePointer();
            throw PRaiseNode.raiseStatic(null, PythonBuiltinClassType.MemoryError);
        }
        writeCount(stub, nativeRefs + MANAGED_REFCNT);
        if (CApiGCStats.enabled) {
            nstrPeers++;
        }
        return peer;
    }

    /**
     * A native string for an exact str that Python created and passes to C for the first time,
     * bound to it at once: the characters are copied (they are immutable), so C reads them without
     * entering Java, and the native string lives exactly as long as the str (or longer while C holds
     * references, which keep the str alive). Returns the tagged pointer, or 0 to use the stub of the
     * handle table instead (no registry, long or unusual strings, out of memory).
     */
    @TruffleBoundary
    public long nativeStringForPythonString(PythonContext context, PString s, long initialRefCount) {
        if (strType == 0 || registry == 0) {
            return 0;
        }
        TruffleString ts = s.getMaterialized();
        int len = ts.codePointLengthUncached(PythonUtils.TS_ENCODING);
        if (len == 0 || len > NSTR_COPY_LIMIT) {
            return 0;
        }
        TruffleString.CodeRange range = ts.getCodeRangeUncached(PythonUtils.TS_ENCODING);
        int kind;
        boolean ascii = false;
        TruffleString.Encoding enc;
        if (range == TruffleString.CodeRange.ASCII) {
            kind = 1;
            ascii = true;
            enc = TruffleString.Encoding.US_ASCII;
        } else if (range == TruffleString.CodeRange.LATIN_1) {
            kind = 1;
            enc = TruffleString.Encoding.ISO_8859_1;
        } else if (range == TruffleString.CodeRange.BMP) {
            kind = 2;
            enc = TruffleString.Encoding.UTF_16;
        } else if (range == TruffleString.CodeRange.VALID) {
            kind = 4;
            enc = TruffleString.Encoding.UTF_32;
        } else {
            // lone surrogates: keep the previous path, which picks the kind lazily
            return 0;
        }
        drainIfPending(context);
        long stub;
        try {
            stub = ExternalFunctionInvoker.invokePYMEM_ALLOC(CApiContext.getNativeSymbol(null, NativeCAPISymbol.FUN_NATIVE_STR_NEW_FOR_JAVA).getAddress(), len, kind | (ascii ? 0x100 : 0));
        } catch (Throwable t) {
            throw CompilerDirectives.shouldNotReachHere(t);
        }
        if (s.isNative()) {
            /*
             * The allocation can run Python code (PyObject_Malloc's collection under memory
             * pressure polls the reference queue, which runs native tp_dealloc), and that code
             * gave this str a native object meanwhile. Use that one, with the ownership asked for.
             */
            if (stub != 0) {
                queueNativeStringFree(stub);
                flushNativeStringFrees();
            }
            if (initialRefCount > MANAGED_REFCNT) {
                CApiTransitionsFactory.UpdateStrongRefNodeGen.getUncached().execute(null, s, s.incRef());
            }
            return s.getNativePointer();
        }
        if (stub == 0) {
            return 0;
        }
        TruffleString t = ts.switchEncodingUncached(enc);
        CStructAccess.WriteTruffleStringNode.executeUncached(stub + CStructs.GraalPyUnicodeObject.size(), 0, t, 0, len * kind, enc);
        // bound with the count MANAGED_REFCNT, the real count is written last (as for cells)
        UNSAFE.putLong(stub + COUNT_OFFSET, MANAGED_REFCNT);
        /* only bind changes the count here (takeDead needs the GIL, which this thread holds) */
        long registered = support().stubCount(registry);
        if (!support().bind(registry, stub, s) || support().stubCount(registry) == registered) {
            /*
             * Out of memory, or the str is in the image heap: the collector keeps no entry for it,
             * so dispose would not see it. Such a str takes the stub of the handle table, which
             * finalization frees and detaches.
             */
            queueNativeStringFree(stub);
            flushNativeStringFrees();
            return 0;
        }
        if (initialRefCount != MANAGED_REFCNT) {
            writeCount(stub, initialRefCount);
        }
        if (CApiGCStats.enabled) {
            nstrFromJava++;
        }
        return CApiTransitions.HandlePointerConverter.stubToPointer(stub);
    }

    /**
     * An unmaterialized str is the peer of a native string (handle word negative), not a string of
     * the handle table made by {@code PyUnicode_New} (the JVM, or before native strings are on).
     */
    public static boolean isNativeStringPeer(PString s) {
        assert !s.isMaterialized() && s.isNative();
        return UNSAFE.getLong(CApiTransitions.HandlePointerConverter.pointerToStub(s.getNativePointer()) + HANDLE_OFFSET) < 0;
    }

    /**
     * The hash of the peer of a native string whose characters Java has not copied yet: the same
     * value as Java's hash of the same characters ({@code 31 * h + c} over the code points, 0 masked
     * to -1, then -1 avoided), cached in the native {@code hash} field as C does.
     */
    @TruffleBoundary
    public static long nativeStringHash(PString s) {
        long stub = CApiTransitions.HandlePointerConverter.pointerToStub(s.getNativePointer());
        long cached = UNSAFE.getLong(stub + CFields.GraalPyUnicodeObject__hash.offset());
        if (cached != -1) {
            return cached;
        }
        long data = UNSAFE.getLong(stub + CFields.GraalPyUnicodeObject__data.offset());
        long n = UNSAFE.getLong(stub + CFields.GraalPyUnicodeObject__length.offset());
        int kind = GraalPyUnicodeObjectUtil.getKind(stub);
        int h = 0;
        for (long i = 0; i < n; i++) {
            int c = kind == 1 ? (UNSAFE.getByte(data + i) & 0xff) : kind == 2 ? (UNSAFE.getShort(data + 2 * i) & 0xffff) : UNSAFE.getInt(data + 4 * i);
            h = 31 * h + c;
        }
        long r = h == 0 ? -1 : h;
        if (r == -1) {
            r = -2;
        }
        UNSAFE.putLong(stub + CFields.GraalPyUnicodeObject__hash.offset(), r);
        return r;
    }

    /**
     * C's native string counters followed by peers, freed in drain, kept, made for Python strings,
     * materialized.
     */
    public long[] nativeStringStatistics() {
        long[] r = new long[NSTR_COUNTER_NAMES.length + 5];
        for (int i = 0; i < NSTR_COUNTER_NAMES.length && i < nstrCounterCount; i++) {
            r[i] = UNSAFE.getLong(nstrCounters + (long) i * Long.BYTES);
        }
        r[NSTR_COUNTER_NAMES.length] = nstrPeers;
        r[NSTR_COUNTER_NAMES.length + 1] = nstrFreedInDrain;
        r[NSTR_COUNTER_NAMES.length + 2] = nstrKept;
        r[NSTR_COUNTER_NAMES.length + 3] = nstrFromJava;
        r[NSTR_COUNTER_NAMES.length + 4] = CApiGCStats.nativeStringsMaterialized;
        return r;
    }

    /**
     * {@code _Py_Dealloc} of a handle stub: C dropped the last reference. Frees the cell if the
     * object died (and the stub was drained); for a live object this is an over-decrement by C,
     * which is ignored since the collector still owns the object. After {@link #dispose} the cell
     * stays allocated (the C collector's state may be gone).
     */
    @TruffleBoundary
    public void release(PythonContext context, long stub) {
        if (strType != 0 && UNSAFE.getLong(stub + 8) == strType) {
            // a native string is freed in C (GraalPyPrivate_NativeStr_Dealloc), never pooled
            return;
        }
        if (registry == 0 || !isDead(stub) || UNSAFE.getLong(stub + COUNT_OFFSET) != 0) {
            return;
        }
        long flags = readFlags(stub);
        /* drained already, so not tracked any more */
        assert (flags & FLAG_GC) == 0 || UNSAFE.getLong(stub - GC_HEAD_SIZE) == 0;
        if (CApiGCStats.enabled) {
            releasedByNative++;
        }
        freeCell(context, stub, flags);
    }

    /**
     * Native code took a counted reference while a slow flag was set, or Java hands out a new
     * reference: clears {@link #FLAG_WEAK} (the collector treats the count as a root again) and puts
     * a GC stub (back) into the C collector's lists. Conservative: a cycle stays uncollected until
     * the C collector decides again.
     */
    @TruffleBoundary
    public void makeStrong(PythonContext context, long stub) {
        long flags = readFlags(stub);
        if ((flags & SLOW_INCREF_FLAGS) == 0 || isDead(stub)) {
            return;
        }
        if (!support().setFlags(registry, stub, SLOW_INCREF_FLAGS, 0)) {
            /* died meanwhile */
            return;
        }
        if ((flags & FLAG_GC) != 0 && UNSAFE.getLong(stub - GC_HEAD_SIZE) == 0) {
            PyObjectGCTrackNode.executeGcUncached(CApiTransitions.HandlePointerConverter.stubToPointer(stub - GC_HEAD_SIZE));
        }
    }

    /** {@link #makeStrong} on behalf of C's {@code Py_INCREF} (counted). */
    @TruffleBoundary
    public void makeStrongFromNative(PythonContext context, long stub) {
        if (CApiGCStats.enabled) {
            slowIncRefs++;
        }
        if (collectOnIncRef != 0 && collectOnIncRef == stub) {
            collectOnIncRef = 0;
            /* the owner thread collects, so the collection reads the counts precisely */
            System.gc();
        }
        makeStrong(context, stub);
    }

    /*
     * Test support (debugging builtin handle_stubs_collect_on_incref): the next out-of-line
     * increment of this stub runs a complete collection on entering Java, before the flags change.
     */
    private long collectOnIncRef;

    /** Arms the test hook above for {@code stub} (0 disarms); returns the stub still armed, or 0. */
    public long collectOnIncRef(long stub) {
        long pending = collectOnIncRef;
        collectOnIncRef = stub;
        return pending;
    }

    /**
     * The C cycle collector's {@code commit_weak_candidate}: the object may be collected although C
     * still counts references to it. The caller has already unlinked it from the C lists.
     */
    @TruffleBoundary
    public void makeWeak(long stub) {
        long flags = readFlags(stub);
        long set = FLAG_WEAK | ((flags & FLAG_GC) != 0 ? FLAG_UNTRACKED : 0);
        support().setFlags(registry, stub, set, set);
    }

    /** The collector treats this stub's object as a root (test introspection and assertions). */
    public boolean isRoot(long stub) {
        return !isDead(stub) && (readFlags(stub) & FLAG_WEAK) == 0 && UNSAFE.getLong(stub + COUNT_OFFSET) > MANAGED_REFCNT;
    }

    /**
     * C API finalization: the collector stops reading and updating this context's stubs and hands
     * all of them back in the same step, so no peer dies unseen in between. Cells are not freed: C
     * code (for example C++ static destructors) may still decrement counts after this. Native
     * strings are dealt with now, while C's allocator is still there: a live peer first copies the
     * characters into Java and forgets the native string (it must not read it any more), then every
     * native string loses the peer's {@code MANAGED_REFCNT} and is freed if C holds no reference,
     * else C's last {@code Py_DECREF} frees it. Counts change only under the GIL, which this holds,
     * and no extension code runs, so this is also safe while cancelling.
     */
    @TruffleBoundary
    public void dispose() {
        if (registry != 0) {
            /* the owner word is in the registry's memory: no more writes to it */
            nativeOwnerAddress = 0;
            HandleStubSupport s = support();
            long r = registry;
            long[] stubs = null;
            Object[] referents = null;
            int n;
            try {
                do {
                    /* only bind and takeDead change the count, and both need the GIL */
                    int count = Math.toIntExact(s.stubCount(r));
                    stubs = new long[count];
                    referents = new Object[count];
                    n = s.destroyRegistry(r, stubs, referents);
                } while (n < 0);
            } catch (Throwable t) {
                /*
                 * No memory for the arrays: the collector still lets go of every stub, and nothing
                 * is freed (a peer may still read its native string, so that string stays).
                 */
                s.destroyRegistry(r);
                n = 0;
            }
            /* the registry is gone only now */
            registry = 0;
            deadCountAddress = 0;
            long detached = 0;
            long dead = 0;
            long failed = 0;
            for (int i = 0; i < n; i++) {
                long stub = stubs[i];
                if (strType != 0 && UNSAFE.getLong(stub + 8) == strType) {
                    if (referents[i] instanceof PString peer && peer.isNative()) {
                        try {
                            /* the handle word reads dead now, so this copies the characters */
                            StringNodes.StringMaterializeNode.executeUncached(peer);
                        } catch (Throwable t) {
                            /* for example longer than a Java string can be: the peer keeps it */
                            referents[i] = null;
                            failed++;
                            continue;
                        }
                        peer.clearNativePointer();
                        detached++;
                    } else if (referents[i] == null) {
                        dead++;
                    }
                    drainNativeString(stub);
                }
                referents[i] = null;
            }
            flushNativeStringFrees();
            if (CApiGCStats.enabled && strType != 0) {
                long live = nstrCounterCount > NSTR_LIVE ? UNSAFE.getLong(nstrCounters + NSTR_LIVE * Long.BYTES) : -1;
                System.err.println("[capi-gc] finalization: nstrDetached=" + detached + " nstrDead=" + dead + " nstrNotCopied=" + failed + " nstrLive=" + live);
            }
        }
        if (nstrFreeBuffer != 0) {
            NativeMemory.free(nstrFreeBuffer);
            nstrFreeBuffer = 0;
        }
        disabled = true;
    }

    /**
     * C API finalization, before the stubs of the handle table are freed: a native array that Java
     * owns and is about to free without dropping its references drops those to native strings
     * (freeing them runs no code). Its other items keep their references.
     */
    @TruffleBoundary
    public void releaseNativeStrings(long items, int size) {
        if (strType == 0 || registry == 0) {
            return;
        }
        for (int i = 0; i < size; i++) {
            long p = UNSAFE.getLong(items + (long) i * Long.BYTES);
            /* only stubs: not native objects (may be freed), not tagged ints and floats */
            if (!CApiTransitions.HandlePointerConverter.pointsToPyHandleSpace(p) || CApiTransitions.HandlePointerConverter.pointsToPyIntHandle(p) ||
                            CApiTransitions.HandlePointerConverter.pointsToPyFloatHandle(p)) {
                continue;
            }
            long stub = CApiTransitions.HandlePointerConverter.pointerToStub(p);
            if (UNSAFE.getLong(stub + HANDLE_OFFSET) >= 0 || UNSAFE.getLong(stub + 8) != strType) {
                continue;
            }
            UNSAFE.putLong(items + (long) i * Long.BYTES, 0);
            long rc = UNSAFE.getLong(stub + COUNT_OFFSET) - 1;
            if (rc == 0) {
                /* no peer's count in it: neither registered nor pending */
                queueNativeStringFree(stub);
            } else {
                UNSAFE.putLong(stub + COUNT_OFFSET, rc);
            }
        }
        flushNativeStringFrees();
    }

    /** The counters (only with CApiGCStats enabled), as printed by CApiGCStats. */
    String statistics() {
        return "slabs=" + slabs + " cells=" + cellsAllocated + '/' + cellsFreed + '/' + (cellsAllocated - cellsFreed) + " drained=" + drained + " kept=" + drainedKept + " releasedByC=" +
                        releasedByNative + " slowIncRef=" + slowIncRefs + " gilAcquired=" + gilAcquisitions;
    }

}
