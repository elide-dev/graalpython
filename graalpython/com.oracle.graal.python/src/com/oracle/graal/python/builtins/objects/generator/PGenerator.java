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
// skip GIL
package com.oracle.graal.python.builtins.objects.generator;

import java.util.ArrayList;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.PythonAbstractObject;
import com.oracle.graal.python.builtins.objects.code.PCode;
import com.oracle.graal.python.builtins.objects.frame.PFrame;
import com.oracle.graal.python.builtins.objects.function.PArguments;
import com.oracle.graal.python.builtins.objects.function.PFunction;
import com.oracle.graal.python.builtins.objects.object.PythonBuiltinObject;
import com.oracle.graal.python.builtins.objects.object.PythonObject;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.nodes.PRootNode;
import com.oracle.graal.python.nodes.bytecode_dsl.BytecodeDSLCodeUnit;
import com.oracle.graal.python.nodes.bytecode_dsl.BytecodeDSLFrameInfo;
import com.oracle.graal.python.nodes.bytecode_dsl.PBytecodeDSLRootNode;
import com.oracle.graal.python.nodes.frame.ReadFrameNode;
import com.oracle.graal.python.runtime.AsyncHandler;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.TruffleStackTraceElement;
import com.oracle.truffle.api.bytecode.BytecodeLocation;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.bytecode.ContinuationResult;
import com.oracle.truffle.api.bytecode.ContinuationRootNode;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameInstance;
import com.oracle.truffle.api.frame.FrameInstanceVisitor;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.strings.TruffleString;

public class PGenerator extends PythonBuiltinObject {

    private TruffleString name;
    private TruffleString qualname;

    private boolean finished;
    // running means it is currently on the stack, not just started
    private boolean running;

    private MaterializedFrame frame;
    private final PythonObject globals;
    private final PFunction generatorFunction;
    private final PCode code;
    private final PBytecodeDSLRootNode rootNode;
    private ContinuationRootNode prevContinuationRootNode;
    private ContinuationRootNode continuationRootNode;
    private boolean isStarted;
    private final Object crOrigin;
    private final CoroutineFinalizerRef finalizerRef;
    private final int customReprHash;
    private final boolean isFinalizerStub;

    static final class CoroutineFinalizerRef extends AsyncHandler.SharedFinalizer.FinalizableReference {
        volatile TruffleString name;
        volatile TruffleString qualname;
        final Object crOrigin;
        final PCode code;
        final PBytecodeDSLRootNode rootNode;
        final int reprHash;
        private volatile boolean awaitedOrClosed;

        CoroutineFinalizerRef(PGenerator referent, TruffleString name, TruffleString qualname, Object crOrigin, PCode code, PBytecodeDSLRootNode rootNode, int reprHash,
                        AsyncHandler.SharedFinalizer sharedFinalizer) {
            super(referent, sharedFinalizer);
            this.name = name;
            this.qualname = qualname;
            this.crOrigin = crOrigin;
            this.code = code;
            this.rootNode = rootNode;
            this.reprHash = reprHash;
        }

        void markAwaitedOrClosed() {
            this.awaitedOrClosed = true;
        }

        boolean isAwaitedOrClosed() {
            return awaitedOrClosed;
        }

        @Override
        protected boolean releaseOnShutdown() {
            return false;
        }

        @Override
        public AsyncHandler.AsyncAction release() {
            if (awaitedOrClosed) {
                return null;
            }
            return new CoroutineBuiltins.UnawaitedCoroutineWarningAction(this);
        }
    }

    public static PGenerator create(PythonLanguage lang, PFunction function, PBytecodeDSLRootNode rootNode,
                    PythonBuiltinClassType cls, ContinuationRootNode continuationRootNode, MaterializedFrame continuationFrame) {
        return new PGenerator(lang, function, continuationFrame, cls, rootNode, continuationRootNode);
    }

    static PGenerator createFinalizedCoroutineStub(PythonLanguage lang, CoroutineFinalizerRef ref) {
        return new PGenerator(lang, ref.name, ref.qualname, ref.crOrigin, ref.code, ref.rootNode, ref.reprHash);
    }

    protected PGenerator(PythonLanguage lang, PFunction function, MaterializedFrame frame, PythonBuiltinClassType cls,
                    PBytecodeDSLRootNode rootNode, ContinuationRootNode continuationRootNode) {
        super(cls, cls.getInstanceShape(lang));
        this.name = function.getName();
        this.qualname = function.getQualname();
        this.globals = function.getGlobals();
        this.generatorFunction = function;
        this.code = function.getCode();
        this.frame = frame;
        this.finished = false;
        this.rootNode = rootNode;
        this.continuationRootNode = continuationRootNode;
        this.customReprHash = 0;
        this.isFinalizerStub = false;
        if (cls == PythonBuiltinClassType.PCoroutine) {
            this.finalizerRef = initCoroutine(lang, this, this.name, this.qualname, this.code, rootNode, frame);
            this.crOrigin = this.finalizerRef.crOrigin;
        } else {
            this.finalizerRef = null;
            this.crOrigin = PNone.NONE;
        }
    }

    private PGenerator(PythonLanguage lang, TruffleString name, TruffleString qualname, Object crOrigin, PCode code, PBytecodeDSLRootNode rootNode, int reprHash) {
        super(PythonBuiltinClassType.PCoroutine, PythonBuiltinClassType.PCoroutine.getInstanceShape(lang));
        this.name = name;
        this.qualname = qualname;
        this.globals = null;
        this.generatorFunction = null;
        this.code = code;
        this.frame = null;
        this.finished = true;
        this.rootNode = rootNode;
        this.continuationRootNode = null;
        this.crOrigin = crOrigin;
        this.finalizerRef = null;
        this.customReprHash = reprHash;
        this.isFinalizerStub = true;
    }

    @TruffleBoundary
    private static CoroutineFinalizerRef initCoroutine(PythonLanguage lang, PGenerator coro, TruffleString name, TruffleString qualname, PCode code,
                    PBytecodeDSLRootNode rootNode, MaterializedFrame coroFrame) {
        PythonContext context = PythonContext.get(null);
        int depth = context.getThreadState(lang).getCoroutineOriginTrackingDepth();
        Object origin = depth > 0 ? computeCoroutineOrigin(lang, depth, PArguments.getFrameInfo(coroFrame)) : PNone.NONE;
        int reprHash = PythonAbstractObject.objectHashCode(coro);
        return new CoroutineFinalizerRef(coro, name, qualname, origin, code, rootNode, reprHash, context.getSharedFinalizer());
    }

    @TruffleBoundary
    private static Object computeCoroutineOrigin(PythonLanguage lang, int depth, PFrame.Reference coroFrameRef) {
        ArrayList<PTuple> frames = new ArrayList<>(Math.min(depth, 16));
        Truffle.getRuntime().iterateFrames(new FrameInstanceVisitor<Boolean>() {
            boolean first = true;
            PFrame.Reference lastRef = coroFrameRef;

            @Override
            public Boolean visitFrame(FrameInstance frameInstance) {
                RootCallTarget target = (RootCallTarget) frameInstance.getCallTarget();
                RootNode root = unwrapContinuationRoot(target.getRootNode());
                if (!(root instanceof PRootNode pRootNode && pRootNode.setsUpCalleeContext())) {
                    first = false;
                    return null;
                }
                Frame f = frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY);
                if (target.getRootNode() instanceof ContinuationRootNode) {
                    f = (Frame) f.getArguments()[0];
                }
                PFrame.Reference ref = PArguments.getFrameInfo(f);
                if (first && (ref == coroFrameRef || frameInstance.getCallNode() == null)) {
                    first = false;
                    return null;
                }
                first = false;
                if (ref != null) {
                    if (ref == lastRef) {
                        return null;
                    }
                    lastRef = ref;
                }
                if (ReadFrameNode.VisiblePythonFramesSelector.INSTANCE.skip(pRootNode)) {
                    return null;
                }
                TruffleString filename = null;
                TruffleString funcname = null;
                Object fnOrCode = PArguments.getFunctionOrCodeObject(f);
                if (fnOrCode instanceof PFunction pfn) {
                    PCode c = pfn.getCode();
                    filename = c.getFilename();
                    funcname = c.getName();
                } else if (fnOrCode instanceof PCode c) {
                    filename = c.getFilename();
                    funcname = c.getName();
                } else if (pRootNode instanceof PBytecodeDSLRootNode bRoot) {
                    filename = PCode.extractFileName(bRoot);
                    funcname = bRoot.getCodeUnit().name;
                }
                int lineno = -1;
                if (pRootNode instanceof PBytecodeDSLRootNode bRoot) {
                    Node callNode = frameInstance.getCallNode();
                    BytecodeNode bytecodeNode = BytecodeNode.get(callNode);
                    if (bytecodeNode != null) {
                        int bci = bytecodeNode.getBytecodeIndex(f);
                        lineno = bRoot.bciToLine(bci, bytecodeNode);
                    } else if (ref != null && ref.getPyFrame() != null) {
                        lineno = ref.getPyFrame().getLine();
                    } else {
                        lineno = bRoot.getFirstLineno();
                    }
                } else if (ref != null && ref.getPyFrame() != null) {
                    lineno = ref.getPyFrame().getLine();
                }
                if (filename != null && funcname != null) {
                    frames.add(PFactory.createTuple(lang, new Object[]{filename, lineno, funcname}));
                    if (frames.size() >= depth) {
                        return Boolean.TRUE;
                    }
                }
                return null;
            }
        });
        return PFactory.createTuple(lang, frames.toArray());
    }

    public final void markAwaitedOrClosed() {
        if (finalizerRef != null) {
            finalizerRef.markAwaitedOrClosed();
        }
    }

    public Object[] prepareResume() {
        markAwaitedOrClosed();
        Object[] arguments = getGeneratorFrame().getArguments();
        PArguments.setException(arguments, null);
        return arguments;
    }

    public ContinuationRootNode getBytecodeDSLContinuationRootNode() {
        return continuationRootNode;
    }

    /**
     * Test whether given traceback element represents a frame used by Bytecode DSL for execution of
     * a generator.
     */
    public static boolean isDSLGeneratorTracebackElement(TruffleStackTraceElement element) {
        // We need to check the source root node type, because this could be another Truffle
        // language that uses Bytecode DSL
        return isDSLGeneratorTarget(element.getTarget());
    }

    public static boolean isDSLGeneratorTarget(RootCallTarget callTarget) {
        return callTarget.getRootNode() instanceof ContinuationRootNode cr &&
                        cr.getSourceRootNode() instanceof PBytecodeDSLRootNode;
    }

    public static Frame unwrapDSLGeneratorFrame(TruffleStackTraceElement element) {
        if (isDSLGeneratorTracebackElement(element)) {
            return (Frame) element.getFrame().getArguments()[0];
        }
        return element.getFrame();
    }

    public static RootNode unwrapContinuationRoot(RootNode rootNode) {
        if (rootNode instanceof ContinuationRootNode continuationRoot) {
            return unwrapContinuationRoot(continuationRoot);
        }
        return rootNode;
    }

    public static PBytecodeDSLRootNode unwrapContinuationRoot(ContinuationRootNode continuationRoot) {
        return PBytecodeDSLRootNode.cast(continuationRoot);
    }

    public static boolean isGeneratorFrame(Frame frame) {
        Object frameInfo = frame.getFrameDescriptor().getInfo();
        // just to avoid interface dispatch we must cast the info object
        return frameInfo instanceof BytecodeDSLFrameInfo info && info.getCodeUnit().isGeneratorOrCoroutine() && frame.getArguments()[0] instanceof MaterializedFrame;
    }

    public static MaterializedFrame getGeneratorFrame(Frame frame) {
        assert isGeneratorFrame(frame);
        return (MaterializedFrame) frame;
    }

    public MaterializedFrame getGeneratorFrame() {
        return frame;
    }

    public PythonObject getGlobals() {
        return globals;
    }

    public PFunction getGeneratorFunction() {
        return generatorFunction;
    }

    public PCode getCode() {
        return code;
    }

    public Object getCrOrigin() {
        return crOrigin;
    }

    public int getCoroReprHash() {
        return isFinalizerStub ? customReprHash : PythonAbstractObject.objectHashCode(this);
    }

    public static Object getSendValue(Object[] arguments) {
        return PArguments.getArgument(arguments, 1);
    }

    public RootNode getRootNode() {
        return rootNode;
    }

    /**
     * Returns the call target that should be used the next time the generator is called.
     */
    public RootCallTarget getCurrentCallTarget() {
        return continuationRootNode.getCallTarget();
    }

    public BytecodeNode getBytecodeNode() {
        assert !running; // When it is running, we must use stack walking to get the location
        if (isStarted) {
            return prevContinuationRootNode.getLocation().getBytecodeNode();
        } else {
            return rootNode.getBytecodeNode();
        }
    }

    /**
     * Return the BytecodeNode that should be used for accessing the frame of a continuation root
     * node.
     */
    public BytecodeNode getContinuationBytecodeNode() {
        assert isStarted;
        return continuationRootNode.getLocation().getBytecodeNode();
    }

    public BytecodeLocation getCurrentLocation() {
        return continuationRootNode.getLocation();
    }

    public Object getYieldFrom() {
        if (isRunning() || isFinished()) {
            return null;
        }

        if (!rootNode.hasYieldFromGenerator() || !isStarted) {
            return null;
        }
        return rootNode.readYieldFromGenerator(getContinuationBytecodeNode(), getGeneratorFrame());
    }

    public boolean isStarted() {
        return isStarted && !isRunning();
    }

    public Object handleResult(Object result) {
        ContinuationResult continuationResult = (ContinuationResult) result;
        assert PBytecodeDSLRootNode.cast(continuationResult.getContinuationRootNode()).getFrameDescriptor() == frame.getFrameDescriptor();
        isStarted = true;
        // We must keep the previous root so that we can load its BytecodeNode to resolve BCI to
        // location, the next continuation node may have different BytecodeNode.
        prevContinuationRootNode = continuationRootNode;
        continuationRootNode = continuationResult.getContinuationRootNode();
        return continuationResult.getResult();
    }

    public final boolean isFinished() {
        return finished;
    }

    public final void markAsFinished() {
        finished = true;
        frame = null;
        markAwaitedOrClosed();
    }

    @Override
    public final String toString() {
        return "<generator object " + name + " at " + hashCode() + ">";
    }

    public final boolean isRunning() {
        return running;
    }

    public final void setRunning(boolean running) {
        assert !running || !this.running : "Attempted to set an already running generator as running";
        this.running = running;
    }

    public final TruffleString getName() {
        return name;
    }

    public final void setName(TruffleString name) {
        this.name = name;
        if (finalizerRef != null) {
            finalizerRef.name = name;
        }
    }

    public final TruffleString getQualname() {
        return qualname;
    }

    public final void setQualname(TruffleString qualname) {
        this.qualname = qualname;
        if (finalizerRef != null) {
            finalizerRef.qualname = qualname;
        }
    }

    private BytecodeDSLCodeUnit getCodeUnit() {
        return rootNode.getCodeUnit();
    }

    public final boolean isCoroutine() {
        BytecodeDSLCodeUnit codeUnit = getCodeUnit();
        return codeUnit.isCoroutine() || codeUnit.isIterableCoroutine();
    }

    public final boolean isAsyncGen() {
        return getCodeUnit().isAsyncGenerator();
    }

}
