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
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    /** Read by the generated upcall wrappers, which are not partially evaluated. */
    public static boolean countUpcalls;
    private static long[] upcallCounts = new long[0];
    private static String[] upcallNames = new String[0];
    /** Per releasing holder (native type name or storage kind): {releases, strong-to-weak flips}. */
    private static final HashMap<String, long[]> holders = new HashMap<>();
    private static final HashMap<Long, String> typeNames = new HashMap<>();
    static long nativeListStores;
    static long listsAdopted;
    static long itemsAdopted;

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
        countUpcalls = value;
    }

    private static final String[] upcallStack = new String[64];
    private static int upcallDepth;
    /** Wrappers created for native objects, by "type <- upcall in progress": {count}. */
    private static final HashMap<String, long[]> wrapperOrigins = new HashMap<>();

    @TruffleBoundary
    public static void upcallExit() {
        if (upcallDepth > 0) {
            upcallDepth--;
        }
    }

    /** A Java wrapper is created for the native object at {@code pointer}. */
    @TruffleBoundary
    static void wrapperCreated(long pointer) {
        String upcall = upcallDepth == 0 ? "<no upcall>" : upcallDepth > upcallStack.length ? "<deep>" : upcallStack[upcallDepth - 1];
        wrapperOrigins.computeIfAbsent(typeName(pointer) + "<-" + upcall, k -> new long[1])[0]++;
    }

    @TruffleBoundary
    public static void upcall(int id, String name) {
        if (upcallDepth < upcallStack.length) {
            upcallStack[upcallDepth] = name;
        }
        upcallDepth++;
        if (id >= upcallCounts.length) {
            int n = Math.max(id + 1, upcallCounts.length * 2);
            upcallCounts = java.util.Arrays.copyOf(upcallCounts, n);
            upcallNames = java.util.Arrays.copyOf(upcallNames, n);
        }
        upcallCounts[id]++;
        upcallNames[id] = name;
    }

    static void listAdopted(int n) {
        if (enabled) {
            listsAdopted++;
            itemsAdopted += n;
        }
    }

    /** A C API call stored into a list whose storage is native (the store takes a native reference). */
    public static void listStore(Object list) {
        if (enabled) {
            listStoreBoundary(list);
        }
    }

    @TruffleBoundary
    private static void listStoreBoundary(Object list) {
        if (list instanceof com.oracle.graal.python.builtins.objects.list.PList l &&
                        l.getSequenceStorage() instanceof com.oracle.graal.python.runtime.sequence.storage.NativeSequenceStorage) {
            nativeListStores++;
        }
    }

    /** Name of the type of a native object (tp_name), cached per type pointer. */
    @TruffleBoundary
    static String typeName(long obj) {
        long type = com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.readPtrField(obj, com.oracle.graal.python.builtins.objects.cext.structs.CFields.PyObject__ob_type);
        String name = typeNames.get(type);
        if (name == null) {
            long tpName = type == 0 ? 0 : com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.readPtrField(type, com.oracle.graal.python.builtins.objects.cext.structs.CFields.PyTypeObject__tp_name);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; tpName != 0 && i < 80; i++) {
                byte b = com.oracle.graal.python.runtime.nativeaccess.NativeMemory.readByte(tpName + i);
                if (b == 0) {
                    break;
                }
                sb.append((char) b);
            }
            name = sb.length() == 0 ? "?" : sb.toString();
            typeNames.put(type, name);
        }
        return name;
    }

    /** {@code holder} was released in a reference-queue drain and caused {@code flips} strong-to-weak flips. */
    @TruffleBoundary
    static void holderReleased(String holder, long flips) {
        long[] c = holders.computeIfAbsent(holder, k -> new long[2]);
        c[0]++;
        c[1] += flips;
    }

    static long flipsInDrain() {
        return strongToWeakInDrain;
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
        sb.append(" | forced: nativeMem=").append(forcedNativeMemory).append(" nativeMemDrain=").append(nativeMemoryDrainOnly);
        sb.append(" background=").append(forcedBackground).append(" python=").append(forcedPython);
        sb.append(" nativeListStores=").append(nativeListStores);
        sb.append(" adopted=").append(listsAdopted).append('/').append(itemsAdopted);
        if (!holders.isEmpty()) {
            ArrayList<Map.Entry<String, long[]>> hs = new ArrayList<>(holders.entrySet());
            hs.sort((a, b) -> Long.compare(b.getValue()[1] * 1000000L + b.getValue()[0], a.getValue()[1] * 1000000L + a.getValue()[0]));
            sb.append(" | holders:");
            for (int i = 0; i < Math.min(8, hs.size()); i++) {
                sb.append(' ').append(hs.get(i).getKey().replace(' ', '_')).append('=').append(hs.get(i).getValue()[0]).append('/').append(hs.get(i).getValue()[1]);
            }
        }
        System.err.println(sb);
        StringBuilder up = new StringBuilder("[capi-up] line=").append(lines - 1);
        long total = 0;
        ArrayList<Integer> ids = new ArrayList<>();
        for (int i = 0; i < upcallCounts.length; i++) {
            if (upcallCounts[i] != 0) {
                total += upcallCounts[i];
                ids.add(i);
            }
        }
        ids.sort((a, b) -> Long.compare(upcallCounts[b], upcallCounts[a]));
        up.append(" total=").append(total);
        for (int i = 0; i < Math.min(30, ids.size()); i++) {
            up.append(' ').append(upcallNames[ids.get(i)]).append('=').append(upcallCounts[ids.get(i)]);
        }
        System.err.println(up);
        if (!wrapperOrigins.isEmpty()) {
            ArrayList<Map.Entry<String, long[]>> ws = new ArrayList<>(wrapperOrigins.entrySet());
            ws.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
            StringBuilder w = new StringBuilder("[capi-wrap] line=").append(lines - 1);
            for (int i = 0; i < Math.min(12, ws.size()); i++) {
                w.append(' ').append(ws.get(i).getKey().replace(' ', '_')).append('=').append(ws.get(i).getValue()[0]);
            }
            System.err.println(w);
            wrapperOrigins.clear();
        }
        java.util.Arrays.fill(upcallCounts, 0);
        holders.clear();
        nativeListStores = 0;
        listsAdopted = itemsAdopted = 0;
        stubsStrong = stubsWeak = strongToWeak = strongToWeakInDrain = weakToStrong = weakToStrongInDrain = 0;
        releasedDirect = tableWrites = 0;
        dirtyCards.clear();
        drainedPOR = drainedNOR = drainedNSR = drainedOther = stubsFreed = nativeDeallocs = 0;
        storagesToNative = storagesToNativeEmpty = storageItems = tuplesToNative = listsToNative = listTraverseConversions = 0;
    }
}
