/*
 * Copyright (c) 2017, 2026, Oracle and/or its affiliates.
 * Copyright (c) 2014, Regents of the University of California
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
package com.oracle.graal.python.builtins.objects.frame;

import static com.oracle.graal.python.builtins.objects.PythonAbstractObject.objectHashCodeAsHexString;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.Slot;
import com.oracle.graal.python.annotations.Slot.SlotKind;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.modules.WarningsModuleBuiltins.WarnNode;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.code.PCode;
import com.oracle.graal.python.builtins.objects.function.PArguments;
import com.oracle.graal.python.builtins.objects.getsetdescriptor.DescriptorDeleteMarker;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.builtins.objects.object.ObjectBuiltins;
import com.oracle.graal.python.builtins.objects.object.ObjectBuiltins.DictNode;
import com.oracle.graal.python.builtins.objects.object.PythonObject;
import com.oracle.graal.python.builtins.objects.str.StringUtils.SimpleTruffleStringFormatNode;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.lib.PyLongAsLongAndOverflowNode;
import com.oracle.graal.python.lib.PyLongCheckExactNode;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.bytecode_dsl.BytecodeDSLFrameInfo;
import com.oracle.graal.python.nodes.bytecode_dsl.LineJump;
import com.oracle.graal.python.nodes.bytecode_dsl.PBytecodeDSLRootNode;
import com.oracle.graal.python.nodes.frame.ReadFrameNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.nodes.util.CannotCastException;
import com.oracle.graal.python.nodes.util.CastToJavaBooleanNode;
import com.oracle.graal.python.runtime.CallerFlags;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.util.OverflowException;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.bytecode.BytecodeFrame;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.bytecode.ContinuationRootNode;
import com.oracle.truffle.api.bytecode.Instruction;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameInstance;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendClasses = PythonBuiltinClassType.PFrame)
public final class FrameBuiltins extends PythonBuiltins {

    public static final TpSlots SLOTS = FrameBuiltinsSlotsGen.SLOTS;

    private static final TruffleString ERR_CANNOT_CLEAR_EXECUTING_FRAME = tsLiteral("cannot clear an executing frame");
    private static final TruffleString ERR_CANNOT_CLEAR_SUSPENDED_FRAME = tsLiteral("cannot clear a suspended frame");

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return FrameBuiltinsFactory.getFactories();
    }

    @Slot(value = SlotKind.tp_repr, isComplex = true)
    @GenerateNodeFactory
    abstract static class ReprNode extends PythonUnaryBuiltinNode {
        @Specialization
        TruffleString repr(VirtualFrame frame, PFrame self,
                        @Cached GetCodeNode getCodeNode,
                        @Cached ReadFrameNode readFrameNode,
                        @Cached SimpleTruffleStringFormatNode simpleTruffleStringFormatNode) {
            self = readFrameNode.ensureFresh(frame, self, CallerFlags.NEEDS_LASTI);
            PCode code = getCodeNode.executeObject(frame, self);
            int lineno = self.getLine();
            return simpleTruffleStringFormatNode.format("<frame at 0x%s, file '%s', line %d, code %s>",
                            objectHashCodeAsHexString(self), code.getFilename(), lineno, code.getName());
        }
    }

    @Builtin(name = "f_globals", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    public abstract static class GetGlobalsNode extends PythonBuiltinNode {
        @Child private DictNode getDictNode;

        public abstract Object execute(VirtualFrame frame, PFrame self);

        @Specialization
        Object get(VirtualFrame curFrame, PFrame self) {
            PythonObject globals = self.getGlobals();
            if (globals instanceof PythonModule) {
                if (getDictNode == null) {
                    CompilerDirectives.transferToInterpreterAndInvalidate();
                    getDictNode = insert(ObjectBuiltins.DictNode.create());
                }
                return getDictNode.execute(curFrame, globals, PNone.NO_VALUE);
            } else {
                return globals != null ? globals : PFactory.createDict(PythonLanguage.get(this));
            }
        }

        @NeverDefault
        public static GetGlobalsNode create() {
            return FrameBuiltinsFactory.GetGlobalsNodeFactory.create(null);
        }
    }

    @Builtin(name = "f_builtins", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    public abstract static class GetBuiltinsNode extends PythonBuiltinNode {
        public abstract Object execute(VirtualFrame frame, PFrame self);

        @Child private DictNode dictNode = ObjectBuiltins.DictNode.create();

        @Specialization
        Object get(VirtualFrame frame, @SuppressWarnings("unused") PFrame self) {
            // TODO: builtins can be set per frame
            return dictNode.execute(frame, getContext().getBuiltins(), PNone.NO_VALUE);
        }

        @NeverDefault
        public static GetBuiltinsNode create() {
            return FrameBuiltinsFactory.GetBuiltinsNodeFactory.create(null);
        }
    }

    @Builtin(name = "f_lineno", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true, allowsDelete = true)
    @GenerateNodeFactory
    public abstract static class LinenoNode extends PythonBinaryBuiltinNode {

        @Specialization
        Object delete(PFrame self, DescriptorDeleteMarker ignored,
                        @Bind Node inliningTarget,
                        @Cached @Cached.Exclusive PRaiseNode raise) {
            throw raise.raise(inliningTarget, PythonBuiltinClassType.AttributeError, ErrorMessages.CANNOT_DELETE);
        }

        @Specialization(guards = "isNoValue(newLineno)")
        static Object get(VirtualFrame frame, PFrame self, @SuppressWarnings("unused") Object newLineno,
                        @Cached @Cached.Exclusive ReadFrameNode readFrameNode) {
            int line = readFrameNode.ensureFresh(frame, self, CallerFlags.NEEDS_LASTI).getLine();
            return line < 0 ? PNone.NONE : line;
        }

        @Specialization(guards = {"!isNoValue(newLineno)", "!isDeleteMarker(newLineno)"})
        static PNone set(VirtualFrame frame, PFrame self, Object newLineno,
                        @Bind Node inliningTarget,
                        @Cached @Cached.Exclusive ReadFrameNode readFrameNode,
                        @Cached @Cached.Exclusive PRaiseNode raise,
                        @Cached PyLongCheckExactNode isLong,
                        @Cached PyLongAsLongAndOverflowNode toLong,
                        @Cached WarnNode warn) {
            if (!self.isTraceArgument()) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.LINENO_REQUIRES_TRACE);
            }
            if (!isLong.execute(inliningTarget, newLineno)) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.LINENO_MUST_BE_AN_INTEGER);
            }
            int requested;
            try {
                requested = Math.toIntExact(toLong.execute(frame, inliningTarget, newLineno));
            } catch (OverflowException | ArithmeticException e) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.LINENO_OUT_OF_RANGE);
            }
            readFrameNode.ensureFresh(frame, self, CallerFlags.NEEDS_LASTI | CallerFlags.NEEDS_MATERIALIZED_LOCALS);
            PythonContext context = PythonContext.get(inliningTarget);
            LineJump jump = LineJump.plan(self, requested, context.getThreadState(context.getLanguage(inliningTarget)).getTracingWhat(), inliningTarget);
            jump.initializeLocals(frame, self, warn);
            self.requestJump(jump);
            return PNone.NONE;
        }
    }

    @Builtin(name = "f_lasti", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    public abstract static class GetLastiNode extends PythonUnaryBuiltinNode {
        @Specialization
        int get(VirtualFrame frame, PFrame self,
                        @Cached ReadFrameNode readFrameNode) {
            return readFrameNode.ensureFresh(frame, self, CallerFlags.NEEDS_LASTI).getLasti();
        }
    }

    @Builtin(name = "f_trace", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true, allowsDelete = true)
    @GenerateNodeFactory
    public abstract static class GetTraceNode extends PythonBuiltinNode {
        @Specialization(guards = "isNoValue(v)")
        static Object doGet(PFrame self, @SuppressWarnings("unused") PNone v) {
            Object traceFun = self.getLocalTraceFun();
            return traceFun == null ? PNone.NONE : traceFun;
        }

        @Specialization(guards = {"!isNoValue(v)", "!isDeleteMarker(v)"})
        static Object doSet(PFrame self, Object v) {
            self.setLocalTraceFun(v == PNone.NONE ? null : v);
            return PNone.NONE;
        }

        @Specialization(guards = {"!isNoValue(v)", "isDeleteMarker(v)"})
        static Object doDel(PFrame self, @SuppressWarnings("unused") Object v) {
            self.setLocalTraceFun(null);
            return PNone.NONE;
        }
    }

    @Builtin(name = "f_trace_lines", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isSetter = true, isGetter = true, allowsDelete = true)
    @GenerateNodeFactory
    public abstract static class TraceLinesNode extends PythonBuiltinNode {
        @Specialization(guards = "isNoValue(v)")
        static boolean doGet(PFrame self, @SuppressWarnings("unused") PNone v) {
            return self.getTraceLine();
        }

        @Specialization(guards = {"!isNoValue(v)", "!isDeleteMarker(v)"})
        static Object doSet(PFrame self, Object v,
                        @Bind Node inliningTarget,
                        @Cached @Cached.Exclusive PRaiseNode raise,
                        @Cached CastToJavaBooleanNode cast) {
            try {
                self.setTraceLine(cast.execute(inliningTarget, v));
            } catch (CannotCastException e) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.ATTRIBUTE_VALUE_MUST_BE_BOOL);
            }
            return PNone.NONE;
        }

        @Specialization
        static Object doDel(@SuppressWarnings("unused") PFrame self, @SuppressWarnings("unused") DescriptorDeleteMarker ignored,
                        @Bind Node inliningTarget,
                        @Cached @Cached.Exclusive PRaiseNode raise) {
            throw raise.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.CAN_T_DELETE_NUMERIC_CHAR_ATTRIBUTE);
        }
    }

    @Builtin(name = "f_trace_opcodes", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isSetter = true, isGetter = true, allowsDelete = true)
    @GenerateNodeFactory
    public abstract static class TraceOpcodesNode extends PythonBuiltinNode {
        @Specialization(guards = "isNoValue(v)")
        static boolean doGet(PFrame self, @SuppressWarnings("unused") PNone v) {
            return self.getTraceOpcodes();
        }

        @Specialization(guards = {"!isNoValue(v)", "!isDeleteMarker(v)"})
        static Object doSet(PFrame self, Object v,
                        @Bind Node inliningTarget,
                        @Cached @Cached.Exclusive PRaiseNode raise,
                        @Cached CastToJavaBooleanNode cast) {
            try {
                self.setTraceOpcodes(cast.execute(inliningTarget, v));
            } catch (CannotCastException e) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.ATTRIBUTE_VALUE_MUST_BE_BOOL);
            }
            return PNone.NONE;
        }

        @Specialization
        static Object doDel(@SuppressWarnings("unused") PFrame self, @SuppressWarnings("unused") DescriptorDeleteMarker ignored,
                        @Bind Node inliningTarget,
                        @Cached @Cached.Exclusive PRaiseNode raise) {
            throw raise.raise(inliningTarget, PythonBuiltinClassType.AttributeError, ErrorMessages.CANNOT_DELETE);
        }
    }

    @Builtin(name = "f_code", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    public abstract static class GetCodeNode extends PythonBuiltinNode {
        public abstract PCode executeObject(VirtualFrame frame, PFrame self);

        @Specialization
        static Object get(PFrame self) {
            PCode code = self.getCode();
            return code != null ? code : PNone.NONE;
        }

        @NeverDefault
        public static GetCodeNode create() {
            return FrameBuiltinsFactory.GetCodeNodeFactory.create(null);
        }
    }

    @Builtin(name = "f_locals", minNumOfPositionalArgs = 1, isGetter = true, callerFlags = CallerFlags.NEEDS_MATERIALIZED_LOCALS)
    @GenerateNodeFactory
    public abstract static class GetLocalsNode extends PythonUnaryBuiltinNode {
        @Specialization
        Object getLocals(VirtualFrame frame, PFrame self,
                        @Bind Node inliningTarget,
                        @Cached ReadFrameNode readFrameNode) {
            self = readFrameNode.ensureFresh(frame, self, CallerFlags.NEEDS_MATERIALIZED_LOCALS);
            if (self.getCustomLocals() != null) {
                return self.getCustomLocals();
            }
            return PFactory.createFrameLocalsProxy(PythonLanguage.get(inliningTarget), self);
        }
    }

    @Builtin(name = "f_back", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    public abstract static class GetBackrefNode extends PythonBuiltinNode {
        public abstract Object execute(VirtualFrame frame, PFrame self);

        @Specialization
        Object getBackref(VirtualFrame frame, PFrame self,
                        @Cached ReadFrameNode readCallerFrame) {
            PFrame backref = readCallerFrame.getFrameForReference(frame, self.getRef(), ReadFrameNode.AllPythonFramesSelector.INSTANCE, 1, 0,
                            self.getThread());
            if (backref != null) {
                backref.getRef().markAsEscaped();
                return backref;
            } else {
                return PNone.NONE;
            }
        }

        @NeverDefault
        public static GetBackrefNode create() {
            return FrameBuiltinsFactory.GetBackrefNodeFactory.create(null);
        }
    }

    @Builtin(name = "clear", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class FrameClearNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object clear(PFrame self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PRaiseNode raise) {
            PFrame.Reference targetRef = self.getRef();
            if (targetRef != null && targetRef.isExecuting() && isFrameExecuting(self, targetRef)) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.RuntimeError, ERR_CANNOT_CLEAR_EXECUTING_FRAME);
            }
            if (isSuspendedFrame(self)) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.RuntimeError, ERR_CANNOT_CLEAR_SUSPENDED_FRAME);
            }
            clearFrameState(self, language);
            return PNone.NONE;
        }

        @TruffleBoundary
        private static boolean isFrameExecuting(PFrame self, PFrame.Reference targetRef) {
            if (targetRef == PFrame.Reference.EMPTY) {
                return false;
            }
            Thread frameThread = self.getThread();
            if (frameThread != null && frameThread != Thread.currentThread()) {
                return false;
            }
            Boolean found = Truffle.getRuntime().iterateFrames(frameInstance -> {
                Frame f = frameInstance.getFrame(FrameInstance.FrameAccess.READ_ONLY);
                if (frameInstance.getCallTarget() instanceof RootCallTarget rct && rct.getRootNode() instanceof ContinuationRootNode) {
                    Object[] args = f.getArguments();
                    if (args.length > 0 && args[0] instanceof Frame unwrapped) {
                        f = unwrapped;
                    }
                }
                if (PArguments.isPythonFrame(f) && PArguments.getFrameInfo(f) == targetRef) {
                    return Boolean.TRUE;
                }
                return null;
            });
            if (!Boolean.TRUE.equals(found)) {
                targetRef.setExecuting(false);
                return false;
            }
            return true;
        }

        @TruffleBoundary
        private static boolean isSuspendedFrame(PFrame self) {
            BytecodeNode bytecodeNode = self.getBytecodeNode();
            int bci = self.getBci();
            if (bytecodeNode == null || bci < 0) {
                return false;
            }
            Instruction instruction = bytecodeNode.getInstruction(bci);
            if (instruction == null) {
                return false;
            }
            Class<?> op = instruction.getDescriptor().getOperationClass();
            return op == PBytecodeDSLRootNode.YieldValue.class ||
                            op == PBytecodeDSLRootNode.PreResumeYield.class ||
                            op == PBytecodeDSLRootNode.ResumeInstrumentedYield.class ||
                            op == PBytecodeDSLRootNode.ResumeYield.class;
        }

        @TruffleBoundary
        private static void clearFrameState(PFrame self, PythonLanguage language) {
            BytecodeFrame bytecodeFrame = self.getBytecodeFrame();
            if (bytecodeFrame != null) {
                BytecodeDSLFrameInfo info = (BytecodeDSLFrameInfo) bytecodeFrame.getFrameDescriptorInfo();
                int regularVarCount = info == null ? 0 : info.getRegularVariableCount();
                int varCount = info == null ? 0 : info.getVariableCount();
                int localCount = bytecodeFrame.getLocalCount();
                for (int i = 0; i < localCount; i++) {
                    if (i >= regularVarCount && i < varCount) {
                        bytecodeFrame.setLocalValue(i, PFactory.createCell(language, Truffle.getRuntime().createAssumption()));
                    } else {
                        bytecodeFrame.setLocalValue(i, null);
                    }
                }
                int argCount = bytecodeFrame.getArgumentCount();
                if (argCount >= PArguments.USER_ARGUMENTS_OFFSET) {
                    for (int i = PArguments.USER_ARGUMENTS_OFFSET - 1; i < argCount; i++) {
                        bytecodeFrame.setArgument(i, null);
                    }
                }
            }
            self.setExtraLocals(null);
            self.setEvalLocalsCache(null);
        }
    }
}
