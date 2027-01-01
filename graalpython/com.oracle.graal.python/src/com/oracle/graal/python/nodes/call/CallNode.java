/*
 * Copyright (c) 2018, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.nodes.call;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;

import com.oracle.graal.python.builtins.objects.function.PBuiltinFunction;
import com.oracle.graal.python.builtins.objects.function.PFunction;
import com.oracle.graal.python.builtins.objects.function.PKeyword;
import com.oracle.graal.python.builtins.objects.method.PBuiltinMethod;
import com.oracle.graal.python.builtins.objects.method.PMethod;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.builtins.objects.type.TpSlots.GetCachedTpSlotsNode;
import com.oracle.graal.python.builtins.objects.type.TypeBuiltins;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotVarargs.CallSlotTpCallNode;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PGuards;
import com.oracle.graal.python.nodes.PNodeWithContext;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.SpecialMethodNames;
import com.oracle.graal.python.nodes.interop.PForeignToPTypeNode;
import com.oracle.graal.python.nodes.object.GetClassNode;
import com.oracle.graal.python.runtime.GilNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.exception.PythonErrorType;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.HostCompilerDirectives.InliningCutoff;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.interop.ArityException;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.UnknownIdentifierException;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.interop.UnsupportedTypeException;
import com.oracle.truffle.api.library.CachedLibrary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;

@ImportStatic({PGuards.class, SpecialMethodNames.class})
@GenerateUncached
@GenerateInline(false)       // footprint reduction 60 -> 44
public abstract class CallNode extends PNodeWithContext {
    @NeverDefault
    public static CallNode create() {
        return CallNodeGen.create();
    }

    public static CallNode getUncached() {
        return CallNodeGen.getUncached();
    }

    protected abstract Object executeInternal(Frame frame, Object callableObject, Object self, Object[] arguments, PKeyword[] keywords);

    /**
     * To be used when this node is called uncached or when no frame is available. Note that the
     * current thread state will be read from the context, so calls through this entry point are
     * potentially slower than if a frame is available.
     */
    public final Object executeWithoutFrame(Object callableObject, Object[] arguments, PKeyword[] keywords) {
        return executeInternal(null, callableObject, null, arguments, keywords);
    }

    @TruffleBoundary
    public static Object executeUncached(Object callableObject, Object[] arguments, PKeyword[] keywords) {
        return getUncached().executeInternal(null, callableObject, null, arguments, keywords);
    }

    /**
     * To be used when this node is called uncached or when no frame is available. Note that the
     * current thread state will be read from the context, so calls through this entry point are
     * potentially slower than if a frame is available.
     */
    public final Object executeWithoutFrame(Object callableObject, Object... arguments) {
        return executeInternal(null, callableObject, null, arguments, PKeyword.EMPTY_KEYWORDS);
    }

    @TruffleBoundary
    public static Object executeUncached(Object callableObject, Object... arguments) {
        return getUncached().executeInternal(null, callableObject, null, arguments, PKeyword.EMPTY_KEYWORDS);
    }

    public final Object execute(Frame frame, Object callableObject, Object[] arguments, PKeyword[] keywords) {
        return executeInternal(frame, callableObject, null, arguments, keywords);
    }

    public final Object executeWithSelf(Frame frame, Object callableObject, Object self, Object[] arguments, PKeyword[] keywords) {
        return executeInternal(frame, callableObject, self, arguments, keywords);
    }

    public final Object execute(Frame frame, Object callableObject, Object... arguments) {
        return executeInternal(frame, callableObject, null, arguments, PKeyword.EMPTY_KEYWORDS);
    }

    @Specialization(guards = "self == null")
    static Object boundDescriptor(VirtualFrame frame, BoundDescriptor descriptor, @SuppressWarnings("unused") Object self, Object[] arguments, PKeyword[] keywords,
                    @Cached CallNode subNode) {
        return subNode.executeInternal(frame, descriptor.descriptor, null, PythonUtils.arrayCopyOfRange(arguments, 1, arguments.length), keywords);
    }

    @Specialization
    static Object functionCall(VirtualFrame frame, PFunction callable, Object self, Object[] arguments, PKeyword[] keywords,
                    @Bind Node inliningTarget,
                    @Cached CallDispatchers.FunctionCachedCallNode callNode) {
        return callNode.executeWithSelf(frame, inliningTarget, callable, self, arguments, keywords);
    }

    @Specialization(guards = {"self == null", "isPFunctionMethod(callable)"})
    static Object methodFunctionCall(VirtualFrame frame, PMethod callable, @SuppressWarnings("unused") Object self, Object[] arguments, PKeyword[] keywords,
                    @Bind Node inliningTarget,
                    @Cached CallDispatchers.FunctionCachedCallNode callNode) {
        return callNode.executeWithSelf(frame, inliningTarget, (PFunction) callable.getFunction(), callable.getSelf(), arguments, keywords);
    }

    @Specialization(guards = {"self == null", "!isPFunctionMethod(callable)"})
    static Object methodGenericCall(VirtualFrame frame, PMethod callable, @SuppressWarnings("unused") Object self, Object[] arguments, PKeyword[] keywords,
                    @Cached CallNode subNode) {
        return subNode.executeInternal(frame, callable.getFunction(), callable.getSelf(), arguments, keywords);
    }

    static boolean isPFunctionMethod(PMethod method) {
        return method.getFunction() instanceof PFunction;
    }

    @Specialization(guards = "self == null")
    static Object builtinFunctionCall(VirtualFrame frame, PBuiltinFunction callable, @SuppressWarnings("unused") Object self, Object[] arguments, PKeyword[] keywords,
                    @Bind Node inliningTarget,
                    @Cached CallDispatchers.BuiltinFunctionCachedCallNode callNode) {
        return callNode.execute(frame, inliningTarget, callable, arguments, keywords);
    }

    @Specialization(guards = "self == null")
    @InliningCutoff
    protected static Object doForeignMethod(ForeignMethod callable, @SuppressWarnings("unused") Object self, Object[] arguments, PKeyword[] keywords,
                    @Bind Node inliningTarget,
                    @Cached PForeignToPTypeNode fromForeign,
                    @Cached InlinedBranchProfile keywordsError,
                    @Cached InlinedBranchProfile typeError,
                    @Cached GilNode.Interop gil,
                    @CachedLibrary(limit = "getCallSiteInlineCacheMaxDepth()") InteropLibrary interop) {
        if (keywords.length != 0) {
            keywordsError.enter(inliningTarget);
            throw PRaiseNode.raiseStatic(inliningTarget, PythonErrorType.TypeError, ErrorMessages.INVALID_INSTANTIATION_OF_FOREIGN_OBJ);
        }
        PythonContext context = PythonContext.get(inliningTarget);
        gil.release(context, true);
        try {
            return fromForeign.executeConvert(interop.invokeMember(callable.receiver, callable.methodName, arguments));
        } catch (ArityException | UnsupportedTypeException | UnsupportedMessageException e) {
            typeError.enter(inliningTarget);
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, e);
        } catch (UnknownIdentifierException e) {
            // PyObjectGetMethod is supposed to have checked isMemberInvocable
            throw CompilerDirectives.shouldNotReachHere("Cannot invoke member");
        } finally {
            gil.acquire(context, inliningTarget);
        }
    }

    @Specialization(guards = "self == null")
    static Object builtinMethodCall(VirtualFrame frame, PBuiltinMethod callable, @SuppressWarnings("unused") Object self, Object[] arguments, PKeyword[] keywords,
                    @Bind Node inliningTarget,
                    @Cached CallDispatchers.BuiltinMethodCachedCallNode callNode) {
        return callNode.execute(frame, inliningTarget, callable, arguments, keywords);
    }

    @Fallback
    @SuppressWarnings("truffle-static-method")
    Object doGeneric(VirtualFrame frame, Object callableObject, Object self, Object[] arguments, PKeyword[] keywords,
                    @Bind Node inliningTarget,
                    @Cached PRaiseNode raise,
                    @Cached GetClassNode getClassNode,
                    @Cached GetCachedTpSlotsNode getSlots,
                    @Cached CallSlotTpCallNode callSlot) {
        Object[] effectiveArgs = self == null ? arguments : PythonUtils.prependArgument(self, arguments);
        if (self != null && !(callableObject instanceof BoundDescriptor)) {
            if (callableObject instanceof PBuiltinFunction || callableObject instanceof PMethod || callableObject instanceof PBuiltinMethod || callableObject instanceof ForeignMethod) {
                return executeInternal(frame, callableObject, null, effectiveArgs, keywords);
            }
        }
        Object type = getClassNode.execute(inliningTarget, callableObject);
        TpSlots slots = getSlots.execute(inliningTarget, type);
        if (slots.tp_call() != null) {
            /*
             * Uncached fast-path for type.__call__. This is not just for performance, but has
             * "side-channel" effects. Without it, type.__call__'s needsCallerFrame assumption tends
             * to get invalidated, which then causes frame sync at every subsequent uncached
             * type.__call__ call. Frame syncs create new strong references to local variables (in
             * CPython as well) and these spurious frame syncs cause failures in weakref-using
             * tests.
             */
            if (CompilerDirectives.inInterpreter() && !isAdoptable() && slots.tp_call() == TypeBuiltins.SLOTS.tp_call()) {
                /*
                 * This node is often called from first-uncached bytecode execution, so it has the
                 * frame despite being uncached. Passing it avoids stack walk when calling
                 * super.__init__
                 */
                return TypeBuiltins.CallNode.executeUncached(frame, callableObject, effectiveArgs, keywords);
            }
            return callSlot.execute(frame, inliningTarget, slots.tp_call(), callableObject, effectiveArgs, keywords);
        }
        throw raise.raise(inliningTarget, TypeError, ErrorMessages.OBJ_ISNT_CALLABLE, callableObject);
    }

    @GenerateInline
    @GenerateUncached
    @GenerateCached(false)
    public abstract static class Lazy extends Node {
        public final CallNode get(Node inliningTarget) {
            return execute(inliningTarget);
        }

        abstract CallNode execute(Node inliningTarget);

        @Specialization
        protected static CallNode doIt(@Cached(inline = false) CallNode callNode) {
            return callNode;
        }
    }
}
