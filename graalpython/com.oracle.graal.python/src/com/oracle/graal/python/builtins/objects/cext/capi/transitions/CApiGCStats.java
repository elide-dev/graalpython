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

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.BitSet;
import java.util.List;

import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.CApiNativeStub;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.HandleContext;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.PythonObjectReference;
import com.oracle.graal.python.builtins.objects.object.PythonObject;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

/**
 * Counters of how the C API tracks managed objects, for diagnosing Java GC cost
 * ({@code --python.CApiGCStats}). Off by default; when off, every hook is a constant-false branch
 * in compiled code. Counts are deterministic for a given program and do not depend on time.
 *
 * One line is printed to stderr for each reference-queue drain that follows at least one Java
 * collection, and after each collection that GraalPy forces itself. Counters marked "delta" are
 * reset after each line.
 */
public final class CApiGCStats {

    /** Entries of the handle table covered by one card, assuming 4-byte references. */
    private static final int CARD_SHIFT = 7;

    @CompilationFinal static boolean enabled;

    // deltas
    static long stubsStrong;
    static long stubsWeak;
    static long strongToWeak;
    static long strongToWeakInDrain;
    static long weakToStrong;
    static long weakToStrongInDrain;
    static long releasedDirect;
    static long tableWrites;
    static final BitSet dirtyCards = new BitSet();
    static long drainedPOR;
    static long drainedNOR;
    static long drainedNSR;
    static long drainedOther;
    static long stubsFreed;
    static long storagesToNative;
    static long storagesToNativeEmpty;
    static long storageItems;
    static long tuplesToNative;
    static long listsToNative;
    static long listTraverseConversions;
    static long nativeDeallocs;
    static long handleStubsStrong;
    static long handleStubsWeak;
    /** Upcalls GraalPyPrivate_NotifyRefCount and elements of GraalPyPrivate_BulkNotifyRefCount. */
    static long notifyUpcalls;
    // totals
    static long forcedNativeMemory;
    static long nativeMemoryDrainOnly;
    static long forcedBackground;
    static long forcedPython;
    static int drainDepth;
    private static long lastGcCount = -1;
    private static long lines;

    private CApiGCStats() {
    }

    public static void setEnabled(boolean value) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        enabled = value;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    static void tableWrite(int idx) {
        if (enabled) {
            tableWriteBoundary(idx);
        }
    }

    @TruffleBoundary
    private static void tableWriteBoundary(int idx) {
        tableWrites++;
        dirtyCards.set(idx >>> CARD_SHIFT);
    }

    static void stubCreated(boolean strong) {
        if (enabled) {
            if (strong) {
                stubsStrong++;
            } else {
                stubsWeak++;
            }
        }
    }

    static void handleStubCreated(boolean strong) {
        if (enabled) {
            if (strong) {
                handleStubsStrong++;
            } else {
                handleStubsWeak++;
            }
        }
    }

    /** Java copied the characters of a native string (materialization). */
    static long nativeStringsMaterialized;

    public static void nativeStringMaterialized() {
        if (enabled) {
            nativeStringsMaterialized++;
        }
    }

    public static void notifyUpcall() {
        if (enabled) {
            notifyUpcalls++;
        }
    }

    static void strongToWeak() {
        if (enabled) {
            if (drainDepth > 0) {
                strongToWeakInDrain++;
            } else {
                strongToWeak++;
            }
        }
    }

    static void weakToStrong() {
        if (enabled) {
            if (drainDepth > 0) {
                weakToStrongInDrain++;
            } else {
                weakToStrong++;
            }
        }
    }

    static void releasedDirect() {
        if (enabled) {
            releasedDirect++;
        }
    }

    /**
     * A managed object storage was copied to native memory. "Empty" means it had no item other
     * than null or the NO_VALUE placeholders of PyList_New (a list that C created and fills
     * itself, e.g. with PyList_SET_ITEM); otherwise C reads or writes a filled sequence.
     */
    @TruffleBoundary
    public static void storageToNative(Object[] items, int length) {
        storagesToNative++;
        int nonNull = 0;
        for (int i = 0; i < length; i++) {
            // PyList_New(n) fills a new list with NO_VALUE until C stores the items
            if (items[i] != null && items[i] != com.oracle.graal.python.builtins.objects.PNone.NO_VALUE) {
                nonNull++;
            }
        }
        if (nonNull == 0) {
            storagesToNativeEmpty++;
        }
        storageItems += nonNull;
    }

    /** C asked for the item array of a tuple or list; counts those whose storage is not native yet. */
    public static void sequenceItemsRequested(boolean tuple, Object storage) {
        if (enabled && !(storage instanceof com.oracle.graal.python.runtime.sequence.storage.NativeSequenceStorage)) {
            if (tuple) {
                tuplesToNative++;
            } else {
                listsToNative++;
            }
        }
    }

    /** list_traverse (tp_traverse) converted a managed list storage to native. */
    public static void listTraverseConversion() {
        if (enabled) {
            listTraverseConversions++;
        }
    }

    public static void forcedNativeMemory(boolean drainOnly) {
        if (enabled) {
            if (drainOnly) {
                nativeMemoryDrainOnly++;
            } else {
                forcedNativeMemory++;
            }
        }
    }

    public static void forcedBackground() {
        if (enabled) {
            forcedBackground++;
        }
    }

    public static void forcedPython() {
        if (enabled) {
            forcedPython++;
        }
    }

    /** Objects in the C cycle collector's generation lists, "g0/g1/g2" (walks the lists). */
    private static String cycleCollectorListSizes() {
        com.oracle.graal.python.runtime.PythonContext context = com.oracle.graal.python.runtime.PythonContext.get(null);
        if (context == null || !context.ownsGil() || context.getCApiContext() == null || context.getCApiContext().getGCState() == 0) {
            return "-";
        }
        long generations = com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.getFieldPtr(context.getCApiContext().getGCState(),
                        com.oracle.graal.python.builtins.objects.cext.structs.CFields.GCState__generations);
        long genSize = com.oracle.graal.python.builtins.objects.cext.structs.CStructs.GCGeneration.size();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            long head = generations + i * genSize;
            long n = 0;
            long gc = com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.readLongField(head, com.oracle.graal.python.builtins.objects.cext.structs.CFields.PyGC_Head___gc_next);
            while (gc != head && gc != 0 && n < 100_000_000L) {
                n++;
                gc = com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.readLongField(CApiTransitions.HandlePointerConverter.pointerToStub(gc),
                                com.oracle.graal.python.builtins.objects.cext.structs.CFields.PyGC_Head___gc_next) & ~1L;
            }
            sb.append(i == 0 ? "" : "/").append(n);
        }
        return sb.toString();
    }

    /**
     * Prints a line if at least one Java collection happened since the last line (or always, if
     * {@code reason} is not {@code null}).
     */
    @TruffleBoundary
    public static void report(HandleContext handleContext, String reason) {
        if (!enabled) {
            return;
        }
        long young = 0;
        long full = 0;
        List<GarbageCollectorMXBean> beans = ManagementFactory.getGarbageCollectorMXBeans();
        for (int i = 0; i < beans.size(); i++) {
            GarbageCollectorMXBean bean = beans.get(i);
            String name = bean.getName();
            long c = bean.getCollectionCount();
            if (name.contains("omplete") || name.contains("ld") || name.contains("ull")) {
                full += c;
            } else {
                young += c;
            }
        }
        long gcCount = young + full;
        if (reason == null && gcCount == lastGcCount) {
            return;
        }
        long dGc = lastGcCount < 0 ? gcCount : gcCount - lastGcCount;
        lastGcCount = gcCount;

        CApiNativeStub[] table = handleContext.nativeStubLookup;
        long nonNull = 0;
        long strongDirect = 0;
        long strongRef = 0;
        long weakRef = 0;
        long weakDead = 0;
        for (int i = 0; i < table.length; i++) {
            Object e = table[i];
            if (e == null) {
                continue;
            }
            nonNull++;
            if (e instanceof PythonObjectReference ref) {
                if (ref.isStrongReference()) {
                    strongRef++;
                } else if (ref.get() == null) {
                    weakDead++;
                } else {
                    weakRef++;
                }
            } else if (e instanceof PythonObject) {
                strongDirect++;
            }
        }
        StringBuilder sb = new StringBuilder(400);
        sb.append("[capi-gc] line=").append(lines++);
        sb.append(" reason=").append(reason == null ? "drain" : reason);
        sb.append(" gc=").append(young).append('/').append(full).append(" dgc=").append(dGc);
        sb.append(" table: len=").append(table.length).append(" used=").append(nonNull);
        sb.append(" strong=").append(strongDirect).append(" strongref=").append(strongRef);
        sb.append(" weak=").append(weakRef).append(" weakdead=").append(weakDead);
        sb.append(" nativeLookup=").append(handleContext.nativeLookup.size());
        sb.append(" nativeStorageRefs=").append(handleContext.nativeStorageReferences.size());
        sb.append(" | delta: stubs=").append(stubsStrong).append('/').append(stubsWeak);
        sb.append(" s2w=").append(strongToWeak).append(" s2wDrain=").append(strongToWeakInDrain);
        sb.append(" w2s=").append(weakToStrong).append(" w2sDrain=").append(weakToStrongInDrain);
        sb.append(" released=").append(releasedDirect);
        sb.append(" writes=").append(tableWrites).append(" cards=").append(dirtyCards.cardinality());
        sb.append(" drained=").append(drainedPOR).append('/').append(drainedNOR).append('/').append(drainedNSR).append('/').append(drainedOther);
        sb.append(" stubsFreed=").append(stubsFreed).append(" nativeDeallocs=").append(nativeDeallocs);
        sb.append(" tuples/lists=").append(tuplesToNative).append('/').append(listsToNative);
        sb.append(" traverseToNative=").append(listTraverseConversions);
        sb.append(" toNative=").append(storagesToNative).append('/').append(storagesToNativeEmpty).append('/').append(storageItems);
        if (reason != null) {
            sb.append(" cgcLists=").append(cycleCollectorListSizes());
        }
        sb.append(" notify=").append(notifyUpcalls);
        sb.append(" handles=").append(handleStubsStrong).append('/').append(handleStubsWeak);
        sb.append(" | handle totals: ").append(handleContext.handleStubs.statistics());
        long[] ns = handleContext.handleStubs.nativeStringStatistics();
        sb.append(" | nstr:");
        for (int i = 0; i < HandleStubs.NSTR_COUNTER_NAMES.length; i++) {
            sb.append(' ').append(HandleStubs.NSTR_COUNTER_NAMES[i]).append('=').append(ns[i]);
        }
        int k = HandleStubs.NSTR_COUNTER_NAMES.length;
        sb.append(" materialized=").append(nativeStringsMaterialized);
        sb.append(" peers=").append(ns[k]).append(" freedInDrain=").append(ns[k + 1]).append(" kept=").append(ns[k + 2]).append(" fromPython=").append(ns[k + 3]);
        sb.append(" | forced: nativeMem=").append(forcedNativeMemory).append(" nativeMemDrain=").append(nativeMemoryDrainOnly);
        sb.append(" background=").append(forcedBackground).append(" python=").append(forcedPython);
        System.err.println(sb);
        stubsStrong = stubsWeak = strongToWeak = strongToWeakInDrain = weakToStrong = weakToStrongInDrain = 0;
        releasedDirect = tableWrites = 0;
        dirtyCards.clear();
        drainedPOR = drainedNOR = drainedNSR = drainedOther = stubsFreed = nativeDeallocs = 0;
        handleStubsStrong = handleStubsWeak = notifyUpcalls = 0;
        storagesToNative = storagesToNativeEmpty = storageItems = tuplesToNative = listsToNative = listTraverseConversions = 0;
    }
}
