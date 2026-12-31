/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.builtins.objects.asyncio;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.DeprecationWarning;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.J___NAME__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.J___QUALNAME__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___NAME__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___QUALNAME__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J___CLASS_GETITEM__;
import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.Slot;
import com.oracle.graal.python.annotations.Slot.SlotKind;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.modules.WarningsModuleBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.PythonAbstractObject;
import com.oracle.graal.python.builtins.objects.generator.GeneratorBuiltins;
import com.oracle.graal.python.builtins.objects.str.StringNodes;
import com.oracle.graal.python.builtins.objects.str.StringUtils.SimpleTruffleStringFormatNode;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.WriteUnraisableNode;
import com.oracle.graal.python.nodes.call.special.CallUnaryMethodNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendClasses = PythonBuiltinClassType.PAsyncGenerator)
public final class AsyncGeneratorBuiltins extends PythonBuiltins {

    public static final TpSlots SLOTS = AsyncGeneratorBuiltinsSlotsGen.SLOTS;

    private static final TruffleString T_TYPE_EXC_TB_OF_ATHROW_IS_DEPRECATED = tsLiteral("the (type, exc, tb) signature of athrow() is deprecated, use the single-arg signature instead.");
    private static final TruffleString T_CORO_METHOD_NEVER_AWAITED = tsLiteral("coroutine method '%s' of '%s' was never awaited");

    @TruffleBoundary
    static void warnUnawaitedAsyncGenMethod(TruffleString methodName, TruffleString agenQualname, int agenReprHash) {
        try {
            WarningsModuleBuiltins.WarnNode.getUncached().warnFormat(null, null, PythonBuiltinClassType.RuntimeWarning, 1, T_CORO_METHOD_NEVER_AWAITED, methodName, agenQualname);
        } catch (PException e) {
            TruffleString errMsg = toTruffleStringUncached(
                            "Exception ignored while finalizing async generator <async_generator object " + agenQualname.toJavaStringUncached() + " at 0x" + agenReprHash + ">");
            WriteUnraisableNode.getUncached().execute(e.getEscapedException(), errMsg, PNone.NONE);
        }
    }

    private static void callHooks(VirtualFrame frame, PAsyncGen self, PythonContext.PythonThreadState state, CallUnaryMethodNode invokeFirstIter) {
        Object firstIter = state.getAsyncgenFirstIter();
        if (firstIter == null) {
            return;
        }
        if (self.isHookCalled()) {
            return;
        }
        self.setHookCalled(true);
        invokeFirstIter.executeObject(frame, firstIter, self);
    }

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return AsyncGeneratorBuiltinsFactory.getFactories();
    }

    @Builtin(name = J___NAME__, minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true, allowsDelete = true)
    @GenerateNodeFactory
    abstract static class NameNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(noValue)")
        static Object getName(PAsyncGen self, @SuppressWarnings("unused") PNone noValue) {
            return self.getName();
        }

        @Specialization
        static Object setName(PAsyncGen self, TruffleString value) {
            self.setName(value);
            return PNone.NONE;
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object setName(PAsyncGen self, Object value,
                        @Bind Node inliningTarget,
                        @Cached StringNodes.CastToTruffleStringChecked2Node cast) {
            return setName(self, cast.cast(inliningTarget, value, ErrorMessages.MUST_BE_SET_TO_S_OBJ, T___NAME__, "string"));
        }
    }

    @Builtin(name = J___QUALNAME__, minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true, allowsDelete = true)
    @GenerateNodeFactory
    abstract static class QualnameNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(noValue)")
        static Object getQualname(PAsyncGen self, @SuppressWarnings("unused") PNone noValue) {
            return self.getQualname();
        }

        @Specialization
        static Object setQualname(PAsyncGen self, TruffleString value) {
            self.setQualname(value);
            return PNone.NONE;
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object setQualname(PAsyncGen self, Object value,
                        @Bind Node inliningTarget,
                        @Cached StringNodes.CastToTruffleStringChecked2Node cast) {
            return setQualname(self, cast.cast(inliningTarget, value, ErrorMessages.MUST_BE_SET_TO_S_OBJ, T___QUALNAME__, "string"));
        }
    }

    @Builtin(name = "ag_code", isGetter = true, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class GetCode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object getCode(PAsyncGen self) {
            return self.getGeneratorFunction().getCode();
        }
    }

    @Builtin(name = "ag_await", isGetter = true, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class GetAwait extends PythonUnaryBuiltinNode {
        @Specialization
        static Object getAwait(PAsyncGen self) {
            Object yieldFrom = self.getYieldFrom();
            return yieldFrom != null ? yieldFrom : PNone.NONE;
        }
    }

    @Builtin(name = "ag_frame", isGetter = true, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class GetFrame extends PythonUnaryBuiltinNode {
        @Specialization
        static Object getFrame(VirtualFrame frame, PAsyncGen self,
                        @Cached GeneratorBuiltins.GetFrameNode getFrame) {
            return getFrame.execute(frame, self);
        }
    }

    @Builtin(name = "ag_running", isGetter = true, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class IsRunning extends PythonUnaryBuiltinNode {
        @Specialization
        static boolean isRunning(PAsyncGen self) {
            return self.isRunning();
        }
    }

    @Builtin(name = "ag_suspended", isGetter = true, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class GetSuspendedNode extends PythonUnaryBuiltinNode {
        @Specialization
        static boolean suspended(PAsyncGen self) {
            return self.isStarted() && !self.isRunning() && !self.isFinished();
        }
    }

    @Slot(value = SlotKind.tp_repr, isComplex = true)
    @GenerateNodeFactory
    abstract static class ReprNode extends PythonUnaryBuiltinNode {
        @Specialization
        static TruffleString repr(PAsyncGen self,
                        @Cached SimpleTruffleStringFormatNode simpleTruffleStringFormatNode) {
            return simpleTruffleStringFormatNode.format("<async_generator object %s at 0x%d>", self.getQualname(), PythonAbstractObject.objectHashCode(self));
        }
    }

    @Builtin(name = "asend", declaresExplicitSelf = true, minNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    public abstract static class ASend extends PythonBinaryBuiltinNode {
        @Specialization
        static Object aSend(VirtualFrame frame, PAsyncGen self, Object sent,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached CallUnaryMethodNode callFirstIter,
                        @Bind PythonLanguage language) {
            callHooks(frame, self, context.getThreadState(context.getLanguage(inliningTarget)), callFirstIter);
            return PFactory.createAsyncGeneratorASend(language, self, sent);
        }
    }

    @Builtin(name = "athrow", declaresExplicitSelf = true, minNumOfPositionalArgs = 2, maxNumOfPositionalArgs = 4)
    @GenerateNodeFactory
    public abstract static class AThrow extends PythonBuiltinNode {
        public abstract Object execute(VirtualFrame frame, PAsyncGen self, Object arg1, Object arg2, Object arg3);

        @Specialization
        static Object athrow(VirtualFrame frame, PAsyncGen self, Object arg1, Object arg2, Object arg3,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached InlinedConditionProfile deprecatedSignatureProfile,
                        @Cached WarningsModuleBuiltins.WarnNode warnNode,
                        @Cached CallUnaryMethodNode callFirstIter,
                        @Bind PythonLanguage language) {
            if (deprecatedSignatureProfile.profile(inliningTarget, arg2 != PNone.NO_VALUE || arg3 != PNone.NO_VALUE)) {
                warnNode.warnEx(frame, DeprecationWarning, T_TYPE_EXC_TB_OF_ATHROW_IS_DEPRECATED, 1);
            }
            callHooks(frame, self, context.getThreadState(context.getLanguage(inliningTarget)), callFirstIter);
            return PFactory.createAsyncGeneratorAThrow(language, self, arg1, arg2, arg3);
        }
    }

    @Slot(value = SlotKind.am_aiter, isComplex = true)
    @GenerateNodeFactory
    public abstract static class AIter extends PythonUnaryBuiltinNode {
        @Specialization
        static Object aIter(PAsyncGen self) {
            return self;
        }
    }

    @Slot(value = SlotKind.am_anext, isComplex = true)
    @GenerateNodeFactory
    public abstract static class ANext extends PythonUnaryBuiltinNode {
        @Specialization
        static Object aNext(VirtualFrame frame, PAsyncGen self,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached CallUnaryMethodNode callFirstIter,
                        @Bind PythonLanguage language) {
            callHooks(frame, self, context.getThreadState(context.getLanguage(inliningTarget)), callFirstIter);
            return PFactory.createAsyncGeneratorASend(language, self, PNone.NONE);
        }
    }

    @Builtin(name = "aclose", declaresExplicitSelf = true, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class AClose extends PythonUnaryBuiltinNode {
        @Specialization
        Object aClose(VirtualFrame frame, PAsyncGen self,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached CallUnaryMethodNode callFirstIter,
                        @Bind PythonLanguage language) {
            callHooks(frame, self, context.getThreadState(context.getLanguage(inliningTarget)), callFirstIter);
            return PFactory.createAsyncGeneratorAThrow(language, self, null, PNone.NO_VALUE, PNone.NO_VALUE);
        }
    }

    @Builtin(name = J___CLASS_GETITEM__, minNumOfPositionalArgs = 2, isClassmethod = true)
    @GenerateNodeFactory
    public abstract static class ClassGetItemNode extends PythonBinaryBuiltinNode {
        @Specialization
        static Object classGetItem(Object cls, Object key,
                        @Bind PythonLanguage language) {
            return PFactory.createGenericAlias(language, cls, key);
        }
    }
}
