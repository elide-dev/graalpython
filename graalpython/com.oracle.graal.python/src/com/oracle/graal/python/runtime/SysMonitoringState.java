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
package com.oracle.graal.python.runtime;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;
import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.code.PCode;
import com.oracle.graal.python.builtins.objects.common.EconomicMapStorage;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.nodes.bytecode_dsl.BytecodeDSLCodeUnit;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.bytecode_dsl.PBytecodeDSLRootNode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.runtime.PythonContext.PythonThreadState;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

/**
 * Per-context state and event dispatch for PEP 669 ({@code sys.monitoring}).
 */
public final class SysMonitoringState {
    public static final int NUM_TOOLS = 6;
    public static final int DEBUGGER_ID = 0;
    public static final int COVERAGE_ID = 1;
    public static final int PROFILER_ID = 2;
    public static final int OPTIMIZER_ID = 5;

    public static final int EV_PY_START = 0;
    public static final int EV_PY_RESUME = 1;
    public static final int EV_PY_RETURN = 2;
    public static final int EV_PY_YIELD = 3;
    public static final int EV_CALL = 4;
    public static final int EV_LINE = 5;
    public static final int EV_INSTRUCTION = 6;
    public static final int EV_JUMP = 7;
    public static final int EV_BRANCH = 8;
    public static final int EV_STOP_ITERATION = 9;
    public static final int EV_RAISE = 10;
    public static final int EV_EXCEPTION_HANDLED = 11;
    public static final int EV_PY_UNWIND = 12;
    public static final int EV_PY_THROW = 13;
    public static final int EV_RERAISE = 14;
    public static final int EV_C_RETURN = 15;
    public static final int EV_C_RAISE = 16;
    public static final int NUM_EVENTS = 17;

    public static final int MASK_PY_START = 1 << EV_PY_START;
    public static final int MASK_PY_RESUME = 1 << EV_PY_RESUME;
    public static final int MASK_PY_RETURN = 1 << EV_PY_RETURN;
    public static final int MASK_PY_YIELD = 1 << EV_PY_YIELD;
    public static final int MASK_CALL = 1 << EV_CALL;
    public static final int MASK_LINE = 1 << EV_LINE;
    public static final int MASK_INSTRUCTION = 1 << EV_INSTRUCTION;
    public static final int MASK_JUMP = 1 << EV_JUMP;
    public static final int MASK_BRANCH = 1 << EV_BRANCH;
    public static final int MASK_STOP_ITERATION = 1 << EV_STOP_ITERATION;
    public static final int MASK_RAISE = 1 << EV_RAISE;
    public static final int MASK_EXCEPTION_HANDLED = 1 << EV_EXCEPTION_HANDLED;
    public static final int MASK_PY_UNWIND = 1 << EV_PY_UNWIND;
    public static final int MASK_PY_THROW = 1 << EV_PY_THROW;
    public static final int MASK_RERAISE = 1 << EV_RERAISE;
    public static final int MASK_C_RETURN = 1 << EV_C_RETURN;
    public static final int MASK_C_RAISE = 1 << EV_C_RAISE;

    public static final int LOCAL_EVENTS_MASK = (1 << 10) - 1;
    public static final int ANCILLARY_EVENTS_MASK = MASK_C_RETURN | MASK_C_RAISE;
    public static final int ALL_EVENTS_MASK = (1 << NUM_EVENTS) - 1;
    public static final int OPCODE_TRACER_EVENTS_MASK = MASK_INSTRUCTION | MASK_JUMP | MASK_BRANCH;

    public static final String[] EVENT_NAMES = {
                    "PY_START", "PY_RESUME", "PY_RETURN", "PY_YIELD", "CALL",
                    "LINE", "INSTRUCTION", "JUMP", "BRANCH", "STOP_ITERATION",
                    "RAISE", "EXCEPTION_HANDLED", "PY_UNWIND", "PY_THROW", "RERAISE",
                    "C_RETURN", "C_RAISE"
    };

    private static final TruffleString T_CPROFILE = tsLiteral("cProfile");

    private final TruffleString[] toolNames = new TruffleString[NUM_TOOLS];
    private final int[] globalEvents = new int[NUM_TOOLS];
    private final Object[][] callbacks = new Object[NUM_TOOLS][NUM_EVENTS];
    private final WeakHashMap<BytecodeDSLCodeUnit, int[]> localEventsByCode = new WeakHashMap<>();
    private final WeakHashMap<BytecodeDSLCodeUnit, Map<Long, Integer>> disabledSitesByCode = new WeakHashMap<>();

    private Object disableSentinel;
    private Object missingSentinel;
    private volatile int activeEventsMask;
    private volatile boolean hasLocalEvents;
    private boolean instructionTracerInstalled;

    public void setSentinels(Object disableSentinel, Object missingSentinel) {
        this.disableSentinel = disableSentinel;
        this.missingSentinel = missingSentinel;
    }

    public Object getDisableSentinel() {
        return disableSentinel;
    }

    public Object getMissingSentinel() {
        return missingSentinel;
    }

    public int getActiveEventsMask() {
        return activeEventsMask;
    }

    public boolean isEventActive(int eventMask) {
        return (activeEventsMask & eventMask) != 0;
    }

    private static void validateToolId(Node node, int toolId) {
        if (toolId < 0 || toolId >= NUM_TOOLS) {
            throw PRaiseNode.raiseStatic(node, ValueError, toTruffleStringUncached("invalid tool " + toolId + " (must be between 0 and 5)"));
        }
    }

    private synchronized void requireToolInUse(Node node, int toolId) {
        validateToolId(node, toolId);
        if (toolNames[toolId] == null) {
            throw PRaiseNode.raiseStatic(node, ValueError, toTruffleStringUncached("tool " + toolId + " is not in use"));
        }
    }

    @TruffleBoundary
    public synchronized void useToolId(Node node, int toolId, TruffleString name) {
        validateToolId(node, toolId);
        if (toolNames[toolId] != null) {
            throw PRaiseNode.raiseStatic(node, ValueError, toTruffleStringUncached("tool " + toolId + " is already in use"));
        }
        toolNames[toolId] = name;
    }

    @TruffleBoundary
    public synchronized void claimProfilerTool(Node node) {
        useToolId(node, PROFILER_ID, T_CPROFILE);
    }

    @TruffleBoundary
    public synchronized void releaseProfilerTool(PythonContext context) {
        if (T_CPROFILE.equals(toolNames[PROFILER_ID])) {
            freeToolId(null, context, PROFILER_ID);
        }
    }

    @TruffleBoundary
    public synchronized void clearToolId(Node node, PythonContext context, int toolId) {
        validateToolId(node, toolId);
        if (toolNames[toolId] == null) {
            return;
        }
        globalEvents[toolId] = 0;
        clearToolLocalAndDisabled(toolId);
        recomputeActiveMask(node, context);
    }

    @TruffleBoundary
    public synchronized void freeToolId(Node node, PythonContext context, int toolId) {
        validateToolId(node, toolId);
        if (toolNames[toolId] == null) {
            return;
        }
        globalEvents[toolId] = 0;
        for (int e = 0; e < NUM_EVENTS; e++) {
            callbacks[toolId][e] = null;
        }
        clearToolLocalAndDisabled(toolId);
        toolNames[toolId] = null;
        recomputeActiveMask(node, context);
    }

    private void clearToolLocalAndDisabled(int toolId) {
        int clearBit = ~(1 << toolId);
        var localIt = localEventsByCode.values().iterator();
        while (localIt.hasNext()) {
            int[] arr = localIt.next();
            arr[toolId] = 0;
            boolean any = false;
            for (int v : arr) {
                if (v != 0) {
                    any = true;
                    break;
                }
            }
            if (!any) {
                localIt.remove();
            }
        }
        for (Map<Long, Integer> siteMap : disabledSitesByCode.values()) {
            siteMap.replaceAll((k, v) -> v & clearBit);
            siteMap.values().removeIf(v -> v == 0);
        }
    }

    @TruffleBoundary
    public synchronized Object getTool(Node node, int toolId) {
        validateToolId(node, toolId);
        TruffleString name = toolNames[toolId];
        return name != null ? name : PNone.NONE;
    }

    @TruffleBoundary
    public synchronized Object registerCallback(Node node, PythonContext context, int toolId, int eventMask, Object func) {
        validateToolId(node, toolId);
        if (eventMask <= 0 || (eventMask & ~ALL_EVENTS_MASK) != 0 || Integer.bitCount(eventMask) != 1) {
            throw PRaiseNode.raiseStatic(node, ValueError, toTruffleStringUncached("The callback can only be set for one event at a time"));
        }
        int eventId = Integer.numberOfTrailingZeros(eventMask);
        Object prev = callbacks[toolId][eventId];
        callbacks[toolId][eventId] = func == PNone.NONE ? null : func;
        recomputeActiveMask(node, context);
        return prev != null ? prev : PNone.NONE;
    }

    @TruffleBoundary
    public synchronized int getEvents(Node node, int toolId) {
        validateToolId(node, toolId);
        return globalEvents[toolId];
    }

    private static void validateGlobalEventSet(Node node, long eventSetLong) {
        if (eventSetLong < 0 || (eventSetLong & ~((long) ALL_EVENTS_MASK)) != 0) {
            throw PRaiseNode.raiseStatic(node, ValueError, toTruffleStringUncached(String.format("invalid event set 0x%x", eventSetLong)));
        }
        int callBits = (int) (eventSetLong & (MASK_CALL | ANCILLARY_EVENTS_MASK));
        if (callBits != 0 && callBits != MASK_CALL && callBits != (MASK_CALL | ANCILLARY_EVENTS_MASK)) {
            throw PRaiseNode.raiseStatic(node, ValueError, toTruffleStringUncached("cannot set C_RETURN or C_RAISE events independently"));
        }
    }

    @TruffleBoundary
    public synchronized void setEvents(Node node, PythonContext context, int toolId, long eventSetLong) {
        requireToolInUse(node, toolId);
        validateGlobalEventSet(node, eventSetLong);
        int eventSet = (int) eventSetLong;
        globalEvents[toolId] = eventSet;
        int clearBit = ~(1 << toolId);
        for (Map<Long, Integer> siteMap : disabledSitesByCode.values()) {
            siteMap.replaceAll((k, v) -> v & clearBit);
            siteMap.values().removeIf(v -> v == 0);
        }
        recomputeActiveMask(node, context);
    }

    @TruffleBoundary
    public synchronized int getLocalEvents(Node node, int toolId, Object codeObj) {
        validateToolId(node, toolId);
        if (!(codeObj instanceof PCode pCode)) {
            throw PRaiseNode.raiseStatic(node, TypeError, toTruffleStringUncached("code must be a code object"));
        }
        BytecodeDSLCodeUnit co = pCode.getCodeUnit();
        if (co == null) {
            return 0;
        }
        int[] arr = localEventsByCode.get(co);
        return arr != null ? arr[toolId] : 0;
    }

    @TruffleBoundary
    public synchronized void setLocalEvents(Node node, PythonContext context, int toolId, Object codeObj, long eventSetLong) {
        requireToolInUse(node, toolId);
        if (!(codeObj instanceof PCode pCode)) {
            throw PRaiseNode.raiseStatic(node, TypeError, toTruffleStringUncached("code must be a code object"));
        }
        validateGlobalEventSet(node, eventSetLong);
        if ((eventSetLong & ~((long) LOCAL_EVENTS_MASK)) != 0) {
            throw PRaiseNode.raiseStatic(node, ValueError, toTruffleStringUncached(String.format("invalid local event set 0x%x", eventSetLong)));
        }
        int eventSet = (int) eventSetLong;
        BytecodeDSLCodeUnit co = pCode.getCodeUnit();
        if (co != null) {
            int[] arr = localEventsByCode.get(co);
            if (eventSet == 0) {
                if (arr != null) {
                    arr[toolId] = 0;
                    boolean any = false;
                    for (int v : arr) {
                        if (v != 0) {
                            any = true;
                            break;
                        }
                    }
                    if (!any) {
                        localEventsByCode.remove(co);
                    }
                }
            } else {
                if (arr == null) {
                    arr = new int[NUM_TOOLS];
                    localEventsByCode.put(co, arr);
                }
                arr[toolId] = eventSet;
            }
            Map<Long, Integer> siteMap = disabledSitesByCode.get(co);
            if (siteMap != null) {
                int clearBit = ~(1 << toolId);
                siteMap.replaceAll((k, v) -> v & clearBit);
                siteMap.values().removeIf(v -> v == 0);
            }
        }
        recomputeActiveMask(node, context);
    }

    @TruffleBoundary
    public synchronized void restartEvents() {
        disabledSitesByCode.clear();
    }

    @TruffleBoundary
    public synchronized PDict allEvents(PythonLanguage language) {
        EconomicMapStorage storage = EconomicMapStorage.create();
        for (int e = 0; e < NUM_EVENTS; e++) {
            int bit = 1 << e;
            int toolBits = 0;
            for (int t = 0; t < NUM_TOOLS; t++) {
                if ((globalEvents[t] & bit) != 0) {
                    toolBits |= (1 << t);
                }
            }
            if (toolBits != 0) {
                storage = storage.putUncachedAssumingStableStorage(toTruffleStringUncached(EVENT_NAMES[e]), toolBits);
            }
        }
        return PFactory.createDict(language, storage);
    }

    private void recomputeActiveMask(Node node, PythonContext context) {
        int mask = 0;
        for (int t = 0; t < NUM_TOOLS; t++) {
            mask |= globalEvents[t];
        }
        boolean anyLocal = !localEventsByCode.isEmpty();
        if (anyLocal) {
            for (int[] localArr : localEventsByCode.values()) {
                for (int t = 0; t < NUM_TOOLS; t++) {
                    mask |= localArr[t];
                }
            }
        }
        if ((mask & MASK_CALL) != 0) {
            for (int t = 0; t < NUM_TOOLS; t++) {
                boolean hasCall = (globalEvents[t] & MASK_CALL) != 0;
                if (!hasCall && anyLocal) {
                    for (int[] localArr : localEventsByCode.values()) {
                        if ((localArr[t] & MASK_CALL) != 0) {
                            hasCall = true;
                            break;
                        }
                    }
                }
                if (hasCall) {
                    if (callbacks[t][EV_C_RETURN] != null) {
                        mask |= MASK_C_RETURN;
                    }
                    if (callbacks[t][EV_C_RAISE] != null) {
                        mask |= MASK_C_RAISE;
                    }
                }
            }
        }
        this.hasLocalEvents = anyLocal;
        this.activeEventsMask = mask;
        PythonLanguage language = context.getLanguage();
        if (mask != 0) {
            context.getThreadState(language).enableTracingOrProfiling(node, language);
        }
        boolean needOpcodeTracer = (mask & OPCODE_TRACER_EVENTS_MASK) != 0;
        if (needOpcodeTracer && !instructionTracerInstalled) {
            instructionTracerInstalled = true;
            PBytecodeDSLRootNode.enableMonitoringInstructionTracer(language);
        } else if (!needOpcodeTracer && instructionTracerInstalled) {
            instructionTracerInstalled = false;
            PBytecodeDSLRootNode.disableMonitoringInstructionTracer(language);
        }
    }

    @TruffleBoundary
    public synchronized int getToolsForEvent(BytecodeDSLCodeUnit co, int eventId, int siteKey) {
        int eventBit = 1 << eventId;
        int checkBit = (eventId == EV_C_RETURN || eventId == EV_C_RAISE) ? MASK_CALL : eventBit;
        int[] localArr = hasLocalEvents && co != null ? localEventsByCode.get(co) : null;
        int disabledMask = 0;
        if (co != null && eventId < 10) {
            Map<Long, Integer> siteMap = disabledSitesByCode.get(co);
            if (siteMap != null) {
                Integer d = siteMap.get((((long) eventId) << 32) | (siteKey & 0xFFFFFFFFL));
                if (d != null) {
                    disabledMask = d;
                }
            }
        }
        int activeTools = 0;
        for (int t = 0; t < NUM_TOOLS; t++) {
            int toolEvents = globalEvents[t] | (localArr != null ? localArr[t] : 0);
            if ((toolEvents & checkBit) != 0 && (disabledMask & (1 << t)) == 0 && callbacks[t][eventId] != null) {
                activeTools |= (1 << t);
            }
        }
        return activeTools;
    }

    @TruffleBoundary
    private synchronized Object getCallback(int toolId, int eventId) {
        return callbacks[toolId][eventId];
    }

    @TruffleBoundary
    private synchronized void disableSite(Node node, BytecodeDSLCodeUnit co, int toolId, int eventId, int siteKey) {
        if (eventId >= 10) {
            callbacks[toolId][eventId] = null;
            throw PRaiseNode.raiseStatic(node, ValueError, toTruffleStringUncached("Cannot disable " + EVENT_NAMES[eventId] + " events. Callback removed."));
        }
        if (co != null) {
            Map<Long, Integer> siteMap = disabledSitesByCode.computeIfAbsent(co, k -> new HashMap<>());
            long key = (((long) eventId) << 32) | (siteKey & 0xFFFFFFFFL);
            siteMap.put(key, siteMap.getOrDefault(key, 0) | (1 << toolId));
        }
    }

    @TruffleBoundary
    public void fire2(Node location, PythonThreadState threadState, PBytecodeDSLRootNode root, int eventId, int siteKey, Object arg1, Object arg2) {
        if (threadState.isInMonitoring()) {
            return;
        }
        BytecodeDSLCodeUnit co = root.getCodeUnit();
        int tools = getToolsForEvent(co, eventId, siteKey);
        if (tools == 0) {
            return;
        }
        threadState.enterMonitoring();
        try {
            for (int t = 0; t < NUM_TOOLS; t++) {
                if ((tools & (1 << t)) != 0) {
                    Object cb = getCallback(t, eventId);
                    if (cb != null) {
                        Object res = CallNode.executeUncached(cb, arg1, arg2);
                        if (res == disableSentinel) {
                            disableSite(location, co, t, eventId, siteKey);
                        }
                    }
                }
            }
        } finally {
            threadState.exitMonitoring();
        }
    }

    @TruffleBoundary
    public void fire3(Node location, PythonThreadState threadState, PBytecodeDSLRootNode root, int eventId, int siteKey, Object arg1, Object arg2, Object arg3) {
        if (threadState.isInMonitoring()) {
            return;
        }
        BytecodeDSLCodeUnit co = root.getCodeUnit();
        int tools = getToolsForEvent(co, eventId, siteKey);
        if (tools == 0) {
            return;
        }
        threadState.enterMonitoring();
        try {
            for (int t = 0; t < NUM_TOOLS; t++) {
                if ((tools & (1 << t)) != 0) {
                    Object cb = getCallback(t, eventId);
                    if (cb != null) {
                        Object res = CallNode.executeUncached(cb, arg1, arg2, arg3);
                        if (res == disableSentinel) {
                            disableSite(location, co, t, eventId, siteKey);
                        }
                    }
                }
            }
        } finally {
            threadState.exitMonitoring();
        }
    }

    @TruffleBoundary
    public void fire4(Node location, PythonThreadState threadState, PBytecodeDSLRootNode root, int eventId, int siteKey, Object arg1, Object arg2, Object arg3, Object arg4) {
        if (threadState.isInMonitoring()) {
            return;
        }
        BytecodeDSLCodeUnit co = root.getCodeUnit();
        int tools = getToolsForEvent(co, eventId, siteKey);
        if (tools == 0) {
            return;
        }
        threadState.enterMonitoring();
        try {
            for (int t = 0; t < NUM_TOOLS; t++) {
                if ((tools & (1 << t)) != 0) {
                    Object cb = getCallback(t, eventId);
                    if (cb != null) {
                        Object res = CallNode.executeUncached(cb, arg1, arg2, arg3, arg4);
                        if (res == disableSentinel) {
                            disableSite(location, co, t, eventId, siteKey);
                        }
                    }
                }
            }
        } finally {
            threadState.exitMonitoring();
        }
    }
}
