/*
 * Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.nodes.call.special;

import com.oracle.graal.python.builtins.objects.function.PArguments;
import com.oracle.graal.python.builtins.objects.function.PBuiltinFunction;
import com.oracle.graal.python.builtins.objects.function.PFunction;
import com.oracle.graal.python.builtins.objects.function.PKeyword;
import com.oracle.graal.python.builtins.objects.method.PBuiltinMethod;
import com.oracle.graal.python.builtins.objects.method.PMethod;
import com.oracle.graal.python.nodes.bytecode_dsl.PBytecodeDSLRootNode;
import com.oracle.graal.python.nodes.call.BoundDescriptor;
import com.oracle.graal.python.nodes.call.CallDispatchers;
import com.oracle.graal.python.nodes.call.CallDispatchers.FunctionDirectInvokeNode;
import com.oracle.graal.python.nodes.call.CallDispatchers.FunctionIndirectInvokeNode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.function.BuiltinFunctionRootNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.HostCompilerDirectives.InliningCutoff;
import com.oracle.truffle.api.bytecode.ForceQuickening;
import com.oracle.truffle.api.bytecode.OperationProxy.Proxyable;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.ReportPolymorphism.Megamorphic;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.DirectCallNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

@GenerateUncached
@GenerateInline(false)
@ImportStatic(CallDispatchers.class)
@Proxyable(allowUncached = true, storeBytecodeIndex = true)
public abstract class CallUnaryMethodNode extends AbstractCallMethodNode {

    @NeverDefault
    public static CallUnaryMethodNode create() {
        return CallUnaryMethodNodeGen.create();
    }

    @TruffleBoundary
    public static CallUnaryMethodNode getUncached() {
        return CallUnaryMethodNodeGen.getUncached();
    }

    public abstract Object executeObject(Frame frame, Object callable, Object receiver);

    public final Object executeObject(Object callable, Object receiver) {
        return executeObject(null, callable, receiver);
    }

    @ForceQuickening
    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "isSameObject(func, cachedFunc)", "builtinNode != null"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callObjectSingle(VirtualFrame frame, @SuppressWarnings("unused") Object func, Object receiver,
                    @SuppressWarnings("unused") @Cached("asPBuiltinFunctionOrNull(func)") PBuiltinFunction cachedFunc,
                    @Cached("getBuiltin(frame, cachedFunc, 1, $node)") PythonBuiltinBaseNode builtinNode) {
        return callUnaryBuiltin(frame, builtinNode, receiver);
    }

    @Specialization(guards = {"func.getFunctionRootNode() == rootNode", "builtinNode != null"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callObjectSingle")
    public static Object callObject(VirtualFrame frame, @SuppressWarnings("unused") PBuiltinFunction func, Object receiver,
                    @SuppressWarnings("unused") @Cached(value = "func.getFunctionRootNode()", adopt = false) BuiltinFunctionRootNode rootNode,
                    @Cached("getBuiltin(frame, func, 1, $node)") PythonBuiltinBaseNode builtinNode) {
        return callUnaryBuiltin(frame, builtinNode, receiver);
    }

    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "isSameObject(func, cachedFunc)", "builtinNode != null", "!takesSelfArg"}, limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callMethodSingleContext(VirtualFrame frame, @SuppressWarnings("unused") Object func, Object receiver,
                    @SuppressWarnings("unused") @Cached("asPBuiltinMethodOrNull(func)") PBuiltinMethod cachedFunc,
                    @SuppressWarnings("unused") @Cached("takesSelfArg(cachedFunc)") boolean takesSelfArg,
                    @Cached("getBuiltin(frame, cachedFunc.getBuiltinFunction(), 1, $node)") PythonBuiltinBaseNode builtinNode) {
        return callUnaryBuiltin(frame, builtinNode, receiver);
    }

    @Specialization(guards = {"builtinNode != null", "func.getBuiltinFunction().getFunctionRootNode() == rootNode", "!takesSelfArg"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callMethodSingleContext")
    public static Object callMethod(VirtualFrame frame, @SuppressWarnings("unused") PBuiltinMethod func, Object receiver,
                    @SuppressWarnings("unused") @Cached(value = "func.getBuiltinFunction().getFunctionRootNode()", adopt = false) BuiltinFunctionRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("takesSelfArg(func)") boolean takesSelfArg,
                    @Cached("getBuiltin(frame, func.getBuiltinFunction(), 1, $node)") PythonBuiltinBaseNode builtinNode) {
        return callUnaryBuiltin(frame, builtinNode, receiver);
    }

    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "isSameObject(func, cachedFunc)", "builtinNode != null", "takesSelfArg"}, limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callSelfMethodSingleContext(VirtualFrame frame, @SuppressWarnings("unused") Object func, Object arg,
                    @SuppressWarnings("unused") @Cached(value = "asPBuiltinMethodOrNull(func)", weak = true) PBuiltinMethod cachedFunc,
                    @SuppressWarnings("unused") @Cached("takesSelfArg(cachedFunc)") boolean takesSelfArg,
                    @Cached("getBuiltin(frame, cachedFunc.getBuiltinFunction(), 2, $node)") PythonBuiltinBaseNode builtinNode) {
        return callBinaryBuiltin(frame, builtinNode, cachedFunc.getSelf(), arg);
    }

    @Specialization(guards = {"builtinNode != null", "func.getBuiltinFunction().getFunctionRootNode() == rootNode", "takesSelfArg"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callSelfMethodSingleContext")
    public static Object callSelfMethod(VirtualFrame frame, @SuppressWarnings("unused") PBuiltinMethod func, Object arg,
                    @SuppressWarnings("unused") @Cached(value = "func.getBuiltinFunction().getFunctionRootNode()", adopt = false) BuiltinFunctionRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("takesSelfArg(func)") boolean takesSelfArg,
                    @Cached("getBuiltin(frame, func.getBuiltinFunction(), 2, $node)") PythonBuiltinBaseNode builtinNode) {
        return callBinaryBuiltin(frame, builtinNode, func.getSelf(), arg);
    }

    @ForceQuickening
    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "hasSimpleSignature(cachedFunc, 1)", "isSameObject(func, cachedFunc)"}, excludeForUncached = true, //
                    assumptions = "cachedFunc.getCodeStableAssumption()", limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callPFunction(VirtualFrame frame, @SuppressWarnings("unused") Object func, Object arg,
                    @Bind Node inliningTarget,
                    @SuppressWarnings("unused") @Cached(value = "asPFunctionOrNull(func)", weak = true) PFunction cachedFunc,
                    @Cached("createDirectCallNodeFor(cachedFunc)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        Object[] args = PArguments.create(1);
        PArguments.setArgument(args, 0, arg);
        return invokeNode.execute(frame, inliningTarget, callNode, cachedFunc, args);
    }

    @Specialization(guards = {"func.getCode().getRootNode() == rootNode", "simpleSignature"}, excludeForUncached = true, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callPFunction")
    public static Object callPFunctionCt(VirtualFrame frame, PFunction func, Object arg,
                    @Bind Node inliningTarget,
                    @SuppressWarnings("unused") @Cached(value = "func.getCode().getRootNode()", adopt = false) PBytecodeDSLRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("hasSimpleSignature(rootNode, 1)") boolean simpleSignature,
                    @Cached("createDirectCallNodeFor(func)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        Object[] args = PArguments.create(1);
        PArguments.setArgument(args, 0, arg);
        return invokeNode.execute(frame, inliningTarget, callNode, func, args);
    }

    @Specialization(guards = {"cachedFunc != null", "isSingleContext()", "isSameObject(getPFunctionNoCast(func), cachedFunc)", "hasSimpleSignature(cachedFunc, 2)"}, excludeForUncached = true, //
                    assumptions = "cachedFunc.getCodeStableAssumption()", limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callPMethod(VirtualFrame frame, PMethod func, Object arg,
                    @Bind Node inliningTarget,
                    @Cached(value = "getPFunction(func)", weak = true) PFunction cachedFunc,
                    @Cached("createDirectCallNodeFor(cachedFunc)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        Object[] args = PArguments.create(2);
        PArguments.setArgument(args, 0, func.getSelf());
        PArguments.setArgument(args, 1, arg);
        return invokeNode.execute(frame, inliningTarget, callNode, cachedFunc, args);
    }

    @Specialization(guards = {"cachedFunc != null", "cachedFunc.getCode().getRootNode() == rootNode", "simpleSignature"}, excludeForUncached = true, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callPMethod")
    public static Object callPMethodCt(VirtualFrame frame, PMethod func, Object arg,
                    @Bind Node inliningTarget,
                    @Bind("getPFunction(func)") PFunction cachedFunc,
                    @SuppressWarnings("unused") @Cached(value = "cachedFunc.getCode().getRootNode()", adopt = false) PBytecodeDSLRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("hasSimpleSignature(rootNode, 2)") boolean simpleSignature,
                    @Cached("createDirectCallNodeFor(cachedFunc)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        Object[] args = PArguments.create(2);
        PArguments.setArgument(args, 0, func.getSelf());
        PArguments.setArgument(args, 1, arg);
        return invokeNode.execute(frame, inliningTarget, callNode, cachedFunc, args);
    }

    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "isSameObject(func.descriptor, cachedFunc)", "builtinNode != null", "takesSelfArg"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callBoundSelfMethodSingleContext(VirtualFrame frame, @SuppressWarnings("unused") BoundDescriptor func, @SuppressWarnings("unused") Object receiver,
                    @SuppressWarnings("unused") @Cached(value = "asPBuiltinMethodOrNull(func.descriptor)", weak = true) PBuiltinMethod cachedFunc,
                    @SuppressWarnings("unused") @Cached("takesSelfArg(cachedFunc)") boolean takesSelfArg,
                    @Cached("getBuiltin(frame, cachedFunc.getBuiltinFunction(), 1, $node)") PythonBuiltinBaseNode builtinNode) {
        return callUnaryBuiltin(frame, builtinNode, cachedFunc.getSelf());
    }

    @Specialization(guards = {"cachedMethod != null", "builtinNode != null", "cachedMethod.getBuiltinFunction().getFunctionRootNode() == rootNode", "takesSelfArg"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callBoundSelfMethodSingleContext")
    public static Object callBoundSelfMethod(VirtualFrame frame, BoundDescriptor func, @SuppressWarnings("unused") Object receiver,
                    @Bind("asPBuiltinMethodOrNull(func.descriptor)") PBuiltinMethod cachedMethod,
                    @SuppressWarnings("unused") @Cached(value = "cachedMethod.getBuiltinFunction().getFunctionRootNode()", adopt = false) BuiltinFunctionRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("takesSelfArg(cachedMethod)") boolean takesSelfArg,
                    @Cached("getBuiltin(frame, cachedMethod.getBuiltinFunction(), 1, $node)") PythonBuiltinBaseNode builtinNode) {
        return callUnaryBuiltin(frame, builtinNode, cachedMethod.getSelf());
    }

    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "hasSimpleSignature(cachedFunc, 0)", "isSameObject(func.descriptor, cachedFunc)"}, excludeForUncached = true, //
                    assumptions = "cachedFunc.getCodeStableAssumption()", limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callBoundPFunction(VirtualFrame frame, @SuppressWarnings("unused") BoundDescriptor func, @SuppressWarnings("unused") Object receiver,
                    @Bind Node inliningTarget,
                    @Cached(value = "asPFunctionOrNull(func.descriptor)", weak = true) PFunction cachedFunc,
                    @Cached("createDirectCallNodeFor(cachedFunc)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        return invokeNode.execute(frame, inliningTarget, callNode, cachedFunc, PArguments.create(0));
    }

    @Specialization(guards = {"cachedFunc != null", "cachedFunc.getCode().getRootNode() == rootNode", "simpleSignature"}, excludeForUncached = true, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callBoundPFunction")
    public static Object callBoundPFunctionCt(VirtualFrame frame, BoundDescriptor func, @SuppressWarnings("unused") Object receiver,
                    @Bind Node inliningTarget,
                    @Bind("asPFunctionOrNull(func.descriptor)") PFunction cachedFunc,
                    @SuppressWarnings("unused") @Cached(value = "cachedFunc.getCode().getRootNode()", adopt = false) PBytecodeDSLRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("hasSimpleSignature(rootNode, 0)") boolean simpleSignature,
                    @Cached("createDirectCallNodeFor(cachedFunc)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        return invokeNode.execute(frame, inliningTarget, callNode, cachedFunc, PArguments.create(0));
    }

    @Specialization(replaces = {"callObjectSingle", "callObject", "callMethodSingleContext", "callSelfMethodSingleContext", "callMethod", "callSelfMethod", //
                    "callPFunction", "callPFunctionCt", "callPMethod", "callPMethodCt", //
                    "callBoundSelfMethodSingleContext", "callBoundSelfMethod", "callBoundPFunction", "callBoundPFunctionCt"})
    @Megamorphic
    @InliningCutoff
    public static Object call(VirtualFrame frame, Object func, Object receiver,
                    @Bind Node inliningTarget,
                    @Exclusive @Cached FunctionIndirectInvokeNode indirectInvoke,
                    @Cached CallNode callNode,
                    @Exclusive @Cached InlinedConditionProfile isBoundProfile) {
        if (isBoundProfile.profile(inliningTarget, func instanceof BoundDescriptor)) {
            Object target = ((BoundDescriptor) func).descriptor;
            if (target instanceof PFunction fn && hasSimpleSignature(fn, 0)) {
                return indirectInvoke.execute(frame, inliningTarget, fn, PArguments.create(0));
            } else if (target instanceof PMethod method && method.getFunction() instanceof PFunction fn && hasSimpleSignature(fn, 1)) {
                Object[] pArgs = PArguments.create(1);
                PArguments.setArgument(pArgs, 0, method.getSelf());
                return indirectInvoke.execute(frame, inliningTarget, fn, pArgs);
            }
            return callNode.execute(frame, target, PythonUtils.EMPTY_OBJECT_ARRAY, PKeyword.EMPTY_KEYWORDS);
        } else {
            if (func instanceof PFunction fn && hasSimpleSignature(fn, 1)) {
                Object[] pArgs = PArguments.create(1);
                PArguments.setArgument(pArgs, 0, receiver);
                return indirectInvoke.execute(frame, inliningTarget, fn, pArgs);
            } else if (func instanceof PMethod method && method.getFunction() instanceof PFunction fn && hasSimpleSignature(fn, 2)) {
                Object[] pArgs = PArguments.create(2);
                PArguments.setArgument(pArgs, 0, method.getSelf());
                PArguments.setArgument(pArgs, 1, receiver);
                return indirectInvoke.execute(frame, inliningTarget, fn, pArgs);
            }
            return callNode.execute(frame, func, new Object[]{receiver}, PKeyword.EMPTY_KEYWORDS);
        }
    }
}
