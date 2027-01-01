/*
 * Copyright (c) 2017, 2026, Oracle and/or its affiliates.
 * Copyright (c) 2013, Regents of the University of California
 *
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without modification, are
 * permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this list of
 * conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice, this list of
 * conditions and the following disclaimer in the documentation and/or other materials provided
 * with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS
 * OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE
 * COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE
 * GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED
 * AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED
 * OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.oracle.graal.python.builtins.modules;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.ArgumentClinic.ClinicConversion;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.Python3Core;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.modules.GcModuleBuiltinsClinicProviders.GcCollectNodeClinicProviderGen;
import com.oracle.graal.python.builtins.modules.GcModuleBuiltinsClinicProviders.SetDebugNodeClinicProviderGen;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.cext.PythonNativeObject;
import com.oracle.graal.python.builtins.objects.cext.capi.CApiContext;
import com.oracle.graal.python.builtins.objects.cext.capi.ExternalFunctionInvoker;
import com.oracle.graal.python.builtins.objects.cext.capi.ExternalFunctionNodes.CheckPrimitiveFunctionResultNode;
import com.oracle.graal.python.builtins.objects.cext.capi.NativeCAPISymbol;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTiming;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions;
import com.oracle.graal.python.builtins.objects.cext.structs.CFields;
import com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess;
import com.oracle.graal.python.builtins.objects.function.PKeyword;
import com.oracle.graal.python.builtins.objects.generator.PGenerator;
import com.oracle.graal.python.builtins.objects.list.PList;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.lib.IteratorExhausted;
import com.oracle.graal.python.lib.PyIterNextNode;
import com.oracle.graal.python.lib.PyObjectGetAttr;
import com.oracle.graal.python.lib.PyObjectGetIter;
import com.oracle.graal.python.nodes.PRootNode;
import com.oracle.graal.python.nodes.bytecode_dsl.PBytecodeDSLRootNode;
import com.oracle.graal.python.nodes.call.special.CallBinaryMethodNode;
import com.oracle.graal.python.nodes.function.BuiltinFunctionRootNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.runtime.GilNode;
import com.oracle.graal.python.runtime.IndirectCallData.BoundaryCallData;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.PythonContext.GetThreadStateNode;
import com.oracle.graal.python.runtime.PythonContext.PythonThreadState;
import com.oracle.graal.python.runtime.PythonOptions;
import com.oracle.graal.python.runtime.nativeaccess.NativeFunctionPointer;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.bytecode.BytecodeLocation;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.bytecode.ContinuationRootNode;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameInstance;
import com.oracle.truffle.api.frame.FrameInstanceVisitor;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.source.SourceSection;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(defineModule = "gc")
public final class GcModuleBuiltins extends PythonBuiltins {

    private static final TruffleString CALLBACKS = PythonUtils.tsLiteral("callbacks");
    private static final TruffleString START = PythonUtils.tsLiteral("start");
    private static final TruffleString STOP = PythonUtils.tsLiteral("stop");
    private static final TruffleString GENERATION = PythonUtils.tsLiteral("generation");
    private static final TruffleString COLLECTED = PythonUtils.tsLiteral("collected");
    private static final TruffleString UNCOLLECTABLE = PythonUtils.tsLiteral("uncollectable");
    private static final int DEBUG_STATS = 1;
    private static final int DEBUG_COLLECTABLE = 1 << 1;
    private static final int DEBUG_UNCOLLECTABLE = 1 << 2;
    private static final int DEBUG_SAVEALL = 1 << 5;
    private static final int DEBUG_LEAK = DEBUG_COLLECTABLE | DEBUG_UNCOLLECTABLE | DEBUG_SAVEALL;

    private static final long BACK_TO_BACK_MAX_NANOS = 50_000_000L;
    private static final long BACK_TO_BACK_MAX_HEAP_DELTA = 2L * 1024 * 1024;

    private record CallerSite(int rootHash, int sourceHash, int charEnd, int endLine, int startColumn, boolean consecutiveWithPrevious) {
        static final CallerSite UNKNOWN = new CallerSite(0, 0, -1, -1, -1, false);
    }

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return GcModuleBuiltinsFactory.getFactories();
    }

    @Override
    public void initialize(Python3Core core) {
        addBuiltinConstant("DEBUG_STATS", DEBUG_STATS);
        addBuiltinConstant("DEBUG_COLLECTABLE", DEBUG_COLLECTABLE);
        addBuiltinConstant("DEBUG_UNCOLLECTABLE", DEBUG_UNCOLLECTABLE);
        addBuiltinConstant("DEBUG_SAVEALL", DEBUG_SAVEALL);
        addBuiltinConstant("DEBUG_LEAK", DEBUG_LEAK);
        addBuiltinConstant(CALLBACKS, PFactory.createList(core.getLanguage()));
        super.initialize(core);
    }

    @TruffleBoundary
    public static long javaCollect(Node inliningTarget, GilNode gil) {
        return javaCollect(inliningTarget, gil, 2, null, -1, true);
    }

    @TruffleBoundary
    public static long javaCollect(Node inliningTarget, GilNode gil, int generation) {
        return javaCollect(inliningTarget, gil, generation, null, -1, false);
    }

    @TruffleBoundary
    static long javaCollect(Node inliningTarget, GilNode gil, int generation, BytecodeNode callerBytecodeNode, int callerBci) {
        return javaCollect(inliningTarget, gil, generation, callerBytecodeNode, callerBci, false);
    }

    private static void drainCollectorQueues(Node inliningTarget, PythonContext context, Thread currentThread) {
        // Drain weakref and finalizer queues synchronously instead of sleeping for the 25ms async poller.
        WeakRefModuleBuiltins.schedulePendingCallbacks(context, currentThread);
        context.getSharedFinalizer().schedulePendingActions(currentThread);
        PythonContext.triggerAsyncActions(inliningTarget);
        context.flushCollectedWriters();
        CApiTransitions.pollReferenceQueueIfPending(context);
    }

    private static boolean shouldCoalesceFullGc(PythonContext.GCState gcState, Runtime runtime, int generation, CallerSite callerSite) {
        // Even a single small cycle created since the last collection must be observable.
        // Only adjacent full collections qualify for the source-site check below.
        if (generation < 2 || !gcState.hasFullGc()) {
            return false;
        }
        long elapsedNanos = System.nanoTime() - gcState.getLastFullGcEndNanos();
        if (elapsedNanos < 0) {
            return false;
        }
        long heapDelta = (runtime.totalMemory() - runtime.freeMemory()) - gcState.getHeapUsedAfterLastFullGc();
        return callerSite != null && callerSite.consecutiveWithPrevious &&
                        !gcState.hasSideEffectsSinceLastFullGc() &&
                        elapsedNanos <= BACK_TO_BACK_MAX_NANOS &&
                        heapDelta <= BACK_TO_BACK_MAX_HEAP_DELTA;
    }

    private static boolean isOnlyTriviaBetween(CharSequence chars, int from, int to) {
        if (from < 0 || to < from || to > chars.length()) {
            return false;
        }
        int i = from;
        while (i < to) {
            char c = chars.charAt(i);
            switch (c) {
                case ' ', '\t', '\r', '\n', '\f', ';' -> i++;
                case '\\' -> {
                    if (i + 1 < to && (chars.charAt(i + 1) == '\n' || chars.charAt(i + 1) == '\r')) {
                        i += 2;
                    } else {
                        return false;
                    }
                }
                case '#' -> {
                    i++;
                    while (i < to && chars.charAt(i) != '\n') {
                        i++;
                    }
                }
                default -> {
                    return false;
                }
            }
        }
        return true;
    }

    private static CallerSite resolveCallerSite(PBytecodeDSLRootNode bytecodeRoot, BytecodeNode bytecodeNode, int bci,
                    PythonContext.GCState gcState, long currentThreadId) {
        if (bytecodeRoot == null || bytecodeNode == null || bci < 0) {
            return CallerSite.UNKNOWN;
        }
        BytecodeLocation location;
        try {
            location = bytecodeNode.getBytecodeLocation(bci).ensureSourceInformation();
        } catch (MarshalModuleBuiltins.ReparseError e) {
            return CallerSite.UNKNOWN;
        }
        SourceSection section = location != null ? location.getSourceLocation() : null;
        if (section == null || !section.isAvailable() || !section.hasCharIndex() || !section.getSource().hasCharacters()) {
            return CallerSite.UNKNOWN;
        }
        int rootHash = System.identityHashCode(bytecodeRoot);
        int sourceHash = System.identityHashCode(section.getSource());
        int charStart = section.getCharIndex();
        int charEnd = section.getCharEndIndex();
        int startLine = section.getStartLine();
        int endLine = section.getEndLine();
        int startColumn = section.getStartColumn();
        boolean consecutive = gcState.hasFullGc() &&
                        gcState.getLastCollectThreadId() == currentThreadId &&
                        gcState.getLastCollectRootHash() == rootHash &&
                        gcState.getLastCollectSourceHash() == sourceHash &&
                        gcState.getLastCollectCharEnd() >= 0 &&
                        charStart > gcState.getLastCollectCharEnd() &&
                        (startLine == gcState.getLastCollectEndLine() || startColumn == gcState.getLastCollectStartColumn()) &&
                        isOnlyTriviaBetween(section.getSource().getCharacters(), gcState.getLastCollectCharEnd(), charStart);
        return new CallerSite(rootHash, sourceHash, charEnd, endLine, startColumn, consecutive);
    }

    private static CallerSite findPythonCallerSite(PythonContext context, PythonContext.GCState gcState, long currentThreadId,
                    BytecodeNode directBytecodeNode, int directBci) {
        if (context.getThreadState(context.getLanguage()).isTracing()) {
            return CallerSite.UNKNOWN;
        }
        if (directBytecodeNode != null && directBytecodeNode.getRootNode() instanceof PBytecodeDSLRootNode directRoot) {
            return resolveCallerSite(directRoot, directBytecodeNode, directBci, gcState, currentThreadId);
        }
        CallerSite walked = Truffle.getRuntime().iterateFrames(new FrameInstanceVisitor<CallerSite>() {
            private boolean first = true;

            @Override
            public CallerSite visitFrame(FrameInstance frameInstance) {
                RootCallTarget target = (RootCallTarget) frameInstance.getCallTarget();
                RootNode root = PGenerator.unwrapContinuationRoot(target.getRootNode());
                if (first) {
                    first = false;
                    if (root instanceof BuiltinFunctionRootNode) {
                        return null;
                    }
                }
                if (!(root instanceof PRootNode pRootNode && pRootNode.setsUpCalleeContext())) {
                    return CallerSite.UNKNOWN;
                }
                if (!(pRootNode instanceof PBytecodeDSLRootNode bytecodeRoot)) {
                    return CallerSite.UNKNOWN;
                }
                Frame frame = frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY);
                if (target.getRootNode() instanceof ContinuationRootNode) {
                    frame = (Frame) frame.getArguments()[0];
                }
                BytecodeNode bytecodeNode = BytecodeNode.get(frameInstance);
                if (bytecodeNode == null) {
                    Node callNode = frameInstance.getCallNode();
                    if (callNode != null) {
                        bytecodeNode = BytecodeNode.get(callNode);
                    }
                }
                if (bytecodeNode == null) {
                    bytecodeNode = bytecodeRoot.getBytecodeNode();
                }
                int bci = bytecodeNode != null ? bytecodeNode.getBytecodeIndex(frame) : -1;
                return resolveCallerSite(bytecodeRoot, bytecodeNode, bci, gcState, currentThreadId);
            }
        });
        return walked != null ? walked : CallerSite.UNKNOWN;
    }

    @TruffleBoundary
    private static long javaCollect(Node inliningTarget, GilNode gil, int generation, BytecodeNode callerBytecodeNode, int callerBci, boolean force) {
        PythonContext context = PythonContext.get(null);
        PythonContext.GCState gcState = context.getGcState();
        Thread currentThread = Thread.currentThread();
        long currentThreadId = currentThread.threadId();
        Runtime runtime = Runtime.getRuntime();
        CallerSite callerSite = force || generation < 2 ? CallerSite.UNKNOWN : findPythonCallerSite(context, gcState, currentThreadId, callerBytecodeNode, callerBci);
        if (!force && shouldCoalesceFullGc(gcState, runtime, generation, callerSite)) {
            drainCollectorQueues(inliningTarget, context, currentThread);
            if (!gcState.hasSideEffectsSinceLastFullGc()) {
                if (callerSite.consecutiveWithPrevious) {
                    gcState.advanceCoalescedCallerSite(callerSite.charEnd, callerSite.endLine, callerSite.startColumn);
                }
                return 0L;
            }
        }

        long epochBefore = gcState.getSideEffectEpoch();
        gil.release(true);
        long freeMemory = runtime.freeMemory();
        try {
            PythonUtils.forceFullGC();
            Thread.yield();
        } finally {
            gil.acquire();
        }
        drainCollectorQueues(inliningTarget, context, currentThread);
        long endNanos = System.nanoTime();
        long heapUsedAfter = runtime.totalMemory() - runtime.freeMemory();
        long epochAfter = gcState.getSideEffectEpoch();
        boolean hadSideEffects = epochAfter != epochBefore;
        gcState.recordFullGc(endNanos, heapUsedAfter, hadSideEffects, epochAfter, currentThreadId,
                        callerSite.rootHash, callerSite.sourceHash, callerSite.charEnd, callerSite.endLine, callerSite.startColumn);
        /*
         * CPython's GC returns the number of collected cycles. This is not something we can
         * determine, but to return some useful info to the Python program, we return the amount
         * of memory gained.
         */
        return Math.max(0, runtime.freeMemory() - freeMemory);
    }

    @Builtin(name = "collect", parameterNames = {"$self", "generation"}, declaresExplicitSelf = true)
    @ArgumentClinic(name = "generation", conversion = ClinicConversion.Int, defaultValue = "2")
    @GenerateNodeFactory
    abstract static class GcCollectNode extends PythonBinaryClinicBuiltinNode {
        private static final NativeCAPISymbol SYMBOL = NativeCAPISymbol.FUN_GRAALPY_GC_COLLECT;
        private static final CApiTiming C_API_TIMING = CApiTiming.create(true, SYMBOL.getName());

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return GcCollectNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static long collect(VirtualFrame frame, PythonModule self, int level,
                        @Bind Node inliningTarget,
                        @Cached PyObjectGetAttr getAttr,
                        @Cached PyObjectGetIter getIter,
                        @Cached(neverDefault = true) PyIterNextNode next,
                        @Bind PythonLanguage language,
                        @Cached CallBinaryMethodNode call,
                        @Cached GilNode gil,
                        @Cached GetThreadStateNode getThreadStateNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached CheckPrimitiveFunctionResultNode checkPrimitiveFunctionResultNode) {
            Object callbacks = getAttr.execute(frame, inliningTarget, self, CALLBACKS);
            Object iter = getIter.execute(frame, inliningTarget, callbacks);
            TruffleString phase = null;
            Object info;
            long res = 0;
            Object cb;
            try {
                cb = next.execute(frame, inliningTarget, iter);
                phase = START;
                info = PFactory.createDict(language, new PKeyword[]{
                                new PKeyword(GENERATION, level),
                                new PKeyword(COLLECTED, 0),
                                new PKeyword(UNCOLLECTABLE, 0),
                });
                int startLoopCount = 0;
                try {
                    while (true) {
                        TruffleSafepoint.poll(inliningTarget);
                        if (CompilerDirectives.hasNextTier() && startLoopCount < Integer.MAX_VALUE) {
                            startLoopCount++;
                        }
                        try {
                            call.executeObject(frame, cb, phase, info);
                            cb = next.execute(frame, inliningTarget, iter);
                        } catch (IteratorExhausted e) {
                            break;
                        }
                    }
                } finally {
                    LoopNode.reportLoopCount(inliningTarget, startLoopCount);
                }
            } catch (IteratorExhausted e) {
                // fallthrough
            }
            BytecodeNode callerBytecodeNode = inliningTarget.isAdoptable() ? BytecodeNode.get(inliningTarget) : null;
            int callerBci = callerBytecodeNode != null ? callerBytecodeNode.getBytecodeIndex(frame) : -1;
            long freedMemory = javaCollect(inliningTarget, gil, level, callerBytecodeNode, callerBci);
            PythonContext pythonContext = PythonContext.get(inliningTarget);
            // call native 'gc_collect' if C API context is already available
            if (pythonContext.getCApiContext() != null && pythonContext.getLanguage(inliningTarget).getEngineOption(PythonOptions.PythonGC)) {
                NativeFunctionPointer executable = CApiContext.getNativeSymbol(inliningTarget, SYMBOL);
                PythonThreadState threadState = getThreadStateNode.execute(inliningTarget);
                long lresult = ExternalFunctionInvoker.invokeGCCOLLECT(frame, C_API_TIMING, pythonContext.ensureNativeContext(), boundaryCallData, threadState, executable,
                                level);
                res = checkPrimitiveFunctionResultNode.executeLong(inliningTarget, threadState, SYMBOL.getTsName(), lresult);
            }
            if (phase != null) {
                phase = STOP;
                info = PFactory.createDict(language, new PKeyword[]{
                                new PKeyword(GENERATION, level),
                                new PKeyword(COLLECTED, freedMemory),
                                new PKeyword(UNCOLLECTABLE, 0),
                });
                iter = getIter.execute(frame, inliningTarget, callbacks);
                int stopLoopCount = 0;
                try {
                    while (true) {
                        TruffleSafepoint.poll(inliningTarget);
                        if (CompilerDirectives.hasNextTier() && stopLoopCount < Integer.MAX_VALUE) {
                            stopLoopCount++;
                        }
                        try {
                            cb = next.execute(frame, inliningTarget, iter);
                            call.executeObject(frame, cb, phase, info);
                        } catch (IteratorExhausted e) {
                            break;
                        }
                    }
                } finally {
                    LoopNode.reportLoopCount(inliningTarget, stopLoopCount);
                }
            }
            if (res > 0 || phase != null) {
                pythonContext.getGcState().recordCollectorSideEffect();
            }
            return res;
        }
    }

    @Builtin(name = "isenabled", minNumOfPositionalArgs = 0)
    @GenerateNodeFactory
    abstract static class GcIsEnabledNode extends PythonBuiltinNode {
        @Specialization
        boolean doGeneric() {
            return getContext().getGcState().isEnabled();
        }
    }

    @Builtin(name = "disable", minNumOfPositionalArgs = 0)
    @GenerateNodeFactory
    abstract static class DisableNode extends PythonBuiltinNode {
        @Specialization
        @TruffleBoundary
        static PNone disable() {
            PythonContext context = PythonContext.get(null);
            context.getGcState().setEnabled(false);
            CApiContext cApiContext = context.getCApiContext();
            if (cApiContext != null) {
                CStructAccess.writeIntField(cApiContext.getGCState(), CFields.GCState__enabled, 0);
            }
            return PNone.NONE;
        }
    }

    @Builtin(name = "enable", minNumOfPositionalArgs = 0)
    @GenerateNodeFactory
    abstract static class EnableNode extends PythonBuiltinNode {
        @Specialization
        @TruffleBoundary
        static PNone enable() {
            PythonContext context = PythonContext.get(null);
            context.getGcState().setEnabled(true);
            CApiContext cApiContext = context.getCApiContext();
            if (cApiContext != null) {
                CStructAccess.writeIntField(cApiContext.getGCState(), CFields.GCState__enabled, 1);
            }
            return PNone.NONE;
        }
    }

    @Builtin(name = "get_debug", minNumOfPositionalArgs = 0)
    @GenerateNodeFactory
    abstract static class GetDebugNode extends PythonBuiltinNode {
        @Specialization
        int getDebug() {
            return getContext().getGcState().getDebug();
        }
    }

    @Builtin(name = "set_debug", minNumOfPositionalArgs = 1, parameterNames = {"flags"})
    @GenerateNodeFactory
    @ArgumentClinic(name = "flags", conversion = ClinicConversion.Int)
    abstract static class SetDebugNode extends PythonUnaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SetDebugNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        @TruffleBoundary
        static PNone doGeneric(int flags) {
            PythonContext context = PythonContext.get(null);
            context.getGcState().setDebug(flags);
            CApiContext cApiContext = context.getCApiContext();
            if (cApiContext != null) {
                CStructAccess.writeIntField(cApiContext.getGCState(), CFields.GCState__debug, flags);
            }
            return PNone.NONE;
        }
    }

    @Builtin(name = "get_count", minNumOfPositionalArgs = 0)
    @GenerateNodeFactory
    abstract static class GcCountNode extends PythonBuiltinNode {
        @Specialization
        @TruffleBoundary
        static PTuple count() {
            List<GarbageCollectorMXBean> garbageCollectorMXBeans = ManagementFactory.getGarbageCollectorMXBeans();
            long count = 0;
            for (GarbageCollectorMXBean gcbean : garbageCollectorMXBeans) {
                long cc = gcbean.getCollectionCount();
                if (cc > 0) {
                    count += cc;
                }
            }
            return PFactory.createTuple(PythonLanguage.get(null), new Object[]{count, 0, 0});
        }
    }

    @Builtin(name = "is_tracked", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class GcIsTrackedNode extends PythonBuiltinNode {
        @Specialization
        static boolean doNative(@SuppressWarnings("unused") PythonNativeObject object) {
            return false;
        }

        @Fallback
        static boolean doManaged(@SuppressWarnings("unused") Object object) {
            return true;
        }
    }

    @Builtin(name = "get_referents", takesVarArgs = true)
    @GenerateNodeFactory
    abstract static class GcGetReferentsNode extends PythonBuiltinNode {
        @Specialization
        @TruffleBoundary
        static PList getReferents(@SuppressWarnings("unused") Object objects) {
            // TODO: this is just a dummy implementation; for native objects, this should actually
            // use 'tp_traverse'
            return PFactory.createList(PythonLanguage.get(null));
        }
    }

    @Builtin(name = "get_referrers", takesVarArgs = true)
    @GenerateNodeFactory
    abstract static class GcGetReferrersNode extends PythonBuiltinNode {
        @Specialization
        @TruffleBoundary
        static PList doGeneric(@SuppressWarnings("unused") Object objects) {
            // dummy implementation
            return PFactory.createList(PythonLanguage.get(null));
        }
    }
}
