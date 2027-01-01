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
public abstract class CallQuaternaryMethodNode extends AbstractCallMethodNode {
    @NeverDefault
    public static CallQuaternaryMethodNode create() {
        return CallQuaternaryMethodNodeGen.create();
    }

    @TruffleBoundary
    public static CallQuaternaryMethodNode getUncached() {
        return CallQuaternaryMethodNodeGen.getUncached();
    }

    public abstract Object execute(Frame frame, Object callable, Object arg1, Object arg2, Object arg3, Object arg4);

    @ForceQuickening
    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "isSameObject(func, cachedFunc)", "builtinNode != null"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callSingle(VirtualFrame frame, @SuppressWarnings("unused") Object func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @SuppressWarnings("unused") @Cached("asPBuiltinFunctionOrNull(func)") PBuiltinFunction cachedFunc,
                    @Cached("getBuiltin(frame, cachedFunc, 4, $node)") PythonBuiltinBaseNode builtinNode) {
        return callQuaternaryBuiltin(frame, builtinNode, arg1, arg2, arg3, arg4);
    }

    @Specialization(guards = {"func.getFunctionRootNode() == rootNode", "builtinNode != null"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callSingle")
    public static Object call(VirtualFrame frame, @SuppressWarnings("unused") PBuiltinFunction func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @SuppressWarnings("unused") @Cached(value = "func.getFunctionRootNode()", adopt = false) BuiltinFunctionRootNode rootNode,
                    @Cached("getBuiltin(frame, func, 4, $node)") PythonBuiltinBaseNode builtinNode) {
        return callQuaternaryBuiltin(frame, builtinNode, arg1, arg2, arg3, arg4);
    }

    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "isSameObject(func, cachedFunc)", "builtinNode != null", "!takesSelfArg"}, limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callMethodSingle(VirtualFrame frame, @SuppressWarnings("unused") Object func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @SuppressWarnings("unused") @Cached("asPBuiltinMethodOrNull(func)") PBuiltinMethod cachedFunc,
                    @SuppressWarnings("unused") @Cached("takesSelfArg(cachedFunc)") boolean takesSelfArg,
                    @Cached("getBuiltin(frame, cachedFunc.getBuiltinFunction(), 4, $node)") PythonBuiltinBaseNode builtinNode) {
        return callQuaternaryBuiltin(frame, builtinNode, arg1, arg2, arg3, arg4);
    }

    @Specialization(guards = {"builtinNode != null", "func.getBuiltinFunction().getFunctionRootNode() == rootNode", "!takesSelfArg"}, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callMethodSingle")
    public static Object callMethod(VirtualFrame frame, @SuppressWarnings("unused") PBuiltinMethod func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @SuppressWarnings("unused") @Cached(value = "func.getBuiltinFunction().getFunctionRootNode()", adopt = false) BuiltinFunctionRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("takesSelfArg(func)") boolean takesSelfArg,
                    @Cached("getBuiltin(frame, func.getBuiltinFunction(), 4, $node)") PythonBuiltinBaseNode builtinNode) {
        return callQuaternaryBuiltin(frame, builtinNode, arg1, arg2, arg3, arg4);
    }

    @ForceQuickening
    @Specialization(guards = {"isSingleContext()", "cachedFunc != null", "hasSimpleSignature(cachedFunc, 4)", "isSameObject(func, cachedFunc)"}, excludeForUncached = true, //
                    assumptions = "cachedFunc.getCodeStableAssumption()", limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callPFunction(VirtualFrame frame, @SuppressWarnings("unused") Object func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @Bind Node inliningTarget,
                    @SuppressWarnings("unused") @Cached(value = "asPFunctionOrNull(func)", weak = true) PFunction cachedFunc,
                    @Cached("createDirectCallNodeFor(cachedFunc)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        Object[] args = PArguments.create(4);
        PArguments.setArgument(args, 0, arg1);
        PArguments.setArgument(args, 1, arg2);
        PArguments.setArgument(args, 2, arg3);
        PArguments.setArgument(args, 3, arg4);
        return invokeNode.execute(frame, inliningTarget, callNode, cachedFunc, args);
    }

    @Specialization(guards = {"func.getCode().getRootNode() == rootNode", "simpleSignature"}, excludeForUncached = true, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callPFunction")
    public static Object callPFunctionCt(VirtualFrame frame, PFunction func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @Bind Node inliningTarget,
                    @SuppressWarnings("unused") @Cached(value = "func.getCode().getRootNode()", adopt = false) PBytecodeDSLRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("hasSimpleSignature(rootNode, 4)") boolean simpleSignature,
                    @Cached("createDirectCallNodeFor(func)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        Object[] args = PArguments.create(4);
        PArguments.setArgument(args, 0, arg1);
        PArguments.setArgument(args, 1, arg2);
        PArguments.setArgument(args, 2, arg3);
        PArguments.setArgument(args, 3, arg4);
        return invokeNode.execute(frame, inliningTarget, callNode, func, args);
    }

    @Specialization(guards = {"cachedFunc != null", "isSingleContext()", "isSameObject(getPFunctionNoCast(func), cachedFunc)", "hasSimpleSignature(cachedFunc, 5)"}, excludeForUncached = true, //
                    assumptions = "cachedFunc.getCodeStableAssumption()", limit = "getCallSiteInlineCacheMaxDepth()")
    public static Object callPMethod(VirtualFrame frame, PMethod func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @Bind Node inliningTarget,
                    @Cached(value = "getPFunction(func)", weak = true) PFunction cachedFunc,
                    @Cached("createDirectCallNodeFor(cachedFunc)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        Object[] args = PArguments.create(5);
        PArguments.setArgument(args, 0, func.getSelf());
        PArguments.setArgument(args, 1, arg1);
        PArguments.setArgument(args, 2, arg2);
        PArguments.setArgument(args, 3, arg3);
        PArguments.setArgument(args, 4, arg4);
        return invokeNode.execute(frame, inliningTarget, callNode, cachedFunc, args);
    }

    @Specialization(guards = {"cachedFunc != null", "cachedFunc.getCode().getRootNode() == rootNode", "simpleSignature"}, excludeForUncached = true, //
                    limit = "getCallSiteInlineCacheMaxDepth()", replaces = "callPMethod")
    public static Object callPMethodCt(VirtualFrame frame, PMethod func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @Bind Node inliningTarget,
                    @Bind("getPFunction(func)") PFunction cachedFunc,
                    @SuppressWarnings("unused") @Cached(value = "cachedFunc.getCode().getRootNode()", adopt = false) PBytecodeDSLRootNode rootNode,
                    @SuppressWarnings("unused") @Cached("hasSimpleSignature(rootNode, 5)") boolean simpleSignature,
                    @Cached("createDirectCallNodeFor(cachedFunc)") DirectCallNode callNode,
                    @Exclusive @Cached FunctionDirectInvokeNode invokeNode) {
        Object[] args = PArguments.create(5);
        PArguments.setArgument(args, 0, func.getSelf());
        PArguments.setArgument(args, 1, arg1);
        PArguments.setArgument(args, 2, arg2);
        PArguments.setArgument(args, 3, arg3);
        PArguments.setArgument(args, 4, arg4);
        return invokeNode.execute(frame, inliningTarget, callNode, cachedFunc, args);
    }

    @Specialization
    public static Object doBoundDescriptor(VirtualFrame frame, BoundDescriptor func, @SuppressWarnings("unused") Object arg1, Object arg2, Object arg3, Object arg4,
                    @Exclusive @Cached CallTernaryMethodNode callTernary) {
        return callTernary.execute(frame, func.descriptor, arg2, arg3, arg4);
    }

    @Specialization(replaces = {"callSingle", "call", "callMethodSingle", "callMethod", //
                    "callPFunction", "callPFunctionCt", "callPMethod", "callPMethodCt", "doBoundDescriptor"})
    @InliningCutoff
    public static Object generic(VirtualFrame frame, Object func, Object arg1, Object arg2, Object arg3, Object arg4,
                    @Bind Node inliningTarget,
                    @Exclusive @Cached CallTernaryMethodNode callTernary,
                    @Exclusive @Cached FunctionIndirectInvokeNode indirectInvoke,
                    @Cached CallNode callNode,
                    @Exclusive @Cached InlinedConditionProfile isBoundProfile) {
        if (isBoundProfile.profile(inliningTarget, func instanceof BoundDescriptor)) {
            return callTernary.execute(frame, ((BoundDescriptor) func).descriptor, arg2, arg3, arg4);
        } else {
            if (func instanceof PFunction fn && hasSimpleSignature(fn, 4)) {
                Object[] pArgs = PArguments.create(4);
                PArguments.setArgument(pArgs, 0, arg1);
                PArguments.setArgument(pArgs, 1, arg2);
                PArguments.setArgument(pArgs, 2, arg3);
                PArguments.setArgument(pArgs, 3, arg4);
                return indirectInvoke.execute(frame, inliningTarget, fn, pArgs);
            } else if (func instanceof PMethod method && method.getFunction() instanceof PFunction fn && hasSimpleSignature(fn, 5)) {
                Object[] pArgs = PArguments.create(5);
                PArguments.setArgument(pArgs, 0, method.getSelf());
                PArguments.setArgument(pArgs, 1, arg1);
                PArguments.setArgument(pArgs, 2, arg2);
                PArguments.setArgument(pArgs, 3, arg3);
                PArguments.setArgument(pArgs, 4, arg4);
                return indirectInvoke.execute(frame, inliningTarget, fn, pArgs);
            }
            return callNode.execute(frame, func, new Object[]{arg1, arg2, arg3, arg4}, PKeyword.EMPTY_KEYWORDS);
        }
    }
}
