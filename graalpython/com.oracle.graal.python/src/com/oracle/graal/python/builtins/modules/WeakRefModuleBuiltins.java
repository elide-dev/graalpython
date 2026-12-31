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
package com.oracle.graal.python.builtins.modules;

import static com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.removeNativeWeakRef;
import static com.oracle.graal.python.nodes.BuiltinNames.J__WEAKREF;
import static com.oracle.graal.python.nodes.BuiltinNames.T__WEAKREF;
import static com.oracle.graal.python.nodes.HiddenAttr.WEAK_REF_QUEUE;
import static com.oracle.graal.python.nodes.StringLiterals.T_REF;
import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.util.ArrayList;
import java.util.List;

import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.Python3Core;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.modules.weakref.ProxyTypeBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.PythonAbstractObject;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.function.PFunction;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.builtins.objects.referencetype.PReferenceType;
import com.oracle.graal.python.builtins.objects.referencetype.PReferenceType.WeakRefStorage;
import com.oracle.graal.python.builtins.objects.type.PythonBuiltinClass;
import com.oracle.graal.python.nodes.HiddenAttr;
import com.oracle.graal.python.nodes.WriteUnraisableNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.runtime.AsyncHandler;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.PythonOptions;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(defineModule = J__WEAKREF, isEager = true)
public final class WeakRefModuleBuiltins extends PythonBuiltins {
    private static final TruffleString T_WEAKSET_REMOVE_QUALNAME = PythonUtils.tsLiteral("WeakSet.__init__.<locals>._remove");
    private static final TruffleString T_WEAKVALUEDICT_REMOVE_QUALNAME = PythonUtils.tsLiteral("WeakValueDictionary.__init__.<locals>.remove");

    private final ReferenceQueue<Object> weakRefQueue = new ReferenceQueue<>();

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return WeakRefModuleBuiltinsFactory.getFactories();
    }

    private static boolean isExactBuiltinWeakRef(PReferenceType pRef) {
        if (pRef.isNative()) {
            return false;
        }
        Object cls = pRef.getPythonClass();
        return cls == PythonBuiltinClassType.PReferenceType ||
                        (cls instanceof PythonBuiltinClass builtinCls && builtinCls.getType() == PythonBuiltinClassType.PReferenceType);
    }

    private static boolean isContainerDeadRefCleanupOnly(WeakRefStorage ref) {
        if (ref.getPointer() != 0) {
            return false;
        }
        if (ref.getCallback() instanceof PFunction fn) {
            TruffleString qualname = fn.getQualname();
            if (qualname != null) {
                if (qualname.equalsUncached(T_WEAKSET_REMOVE_QUALNAME, TS_ENCODING)) {
                    return isExactBuiltinWeakRef(ref.getRef());
                }
                if (qualname.equalsUncached(T_WEAKVALUEDICT_REMOVE_QUALNAME, TS_ENCODING)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static class WeakrefCallbackAction extends AsyncHandler.AsyncPythonAction {
        private final WeakRefStorage[] references;
        private final boolean mayReleaseUserObjects;
        private int index;

        public WeakrefCallbackAction(WeakRefStorage[] weakRefStorages) {
            this.references = weakRefStorages;
            this.index = 0;
            boolean releasesObjects = false;
            for (WeakRefStorage ref : weakRefStorages) {
                if (!isContainerDeadRefCleanupOnly(ref)) {
                    releasesObjects = true;
                    break;
                }
            }
            this.mayReleaseUserObjects = releasesObjects;
        }

        @Override
        public boolean mayReleaseUserObjects() {
            return mayReleaseUserObjects;
        }

        @Override
        public Object callable() {
            return references[index].getCallback();
        }

        @Override
        public Object[] arguments() {
            return new Object[]{references[index].getRef()};
        }

        @Override
        public boolean proceed() {
            index++;
            return index < references.length;
        }

        @Override
        protected void handleException(PException e) {
            /*
             * see 'weakrefobject.c:handle_callback'
             */
            PythonContext context = PythonContext.get(null);
            if (context != null) {
                context.getGcState().recordCollectorSideEffect();
            }
            WriteUnraisableNode.getUncached().execute(e.getEscapedException(), null, callable());
        }
    }

    @Override
    public void postInitialize(Python3Core core) {
        super.postInitialize(core);
        PythonModule weakrefModule = core.lookupBuiltinModule(T__WEAKREF);
        HiddenAttr.WriteNode.executeUncached(weakrefModule, WEAK_REF_QUEUE, weakRefQueue);
        PythonBuiltinClass refType = core.lookupType(PythonBuiltinClassType.PReferenceType);
        weakrefModule.setAttribute(T_REF, refType);
        HiddenAttr.WriteNode.executeUncached(refType, WEAK_REF_QUEUE, weakRefQueue);
        registerCallbackAction(core.getContext());
    }

    @Override
    public boolean hasPatchPostInitialize() {
        return true;
    }

    @Override
    public void patchPostInitialize(Python3Core core) {
        // Async actions are skipped during preinitialization. Keep the queue used by existing refs.
        registerCallbackAction(core.getContext());
    }

    private static WeakrefCallbackAction drainWeakRefQueue(PythonContext ctx, ReferenceQueue<?> queue, Reference<?> first) {
        Reference<?> reference = first != null ? first : queue.poll();
        if (reference == null) {
            return null;
        }
        ArrayList<PReferenceType.WeakRefStorage> refs = null;
        do {
            if (reference instanceof PReferenceType.WeakRefStorage ref) {
                long ptr = ref.getPointer();
                boolean canRunCallback = true;
                if (ptr > 0) {
                    if (!ctx.isFinalizing()) {
                        /* avoid race condition of deallocating an object at exit */
                        removeNativeWeakRef(ctx, ptr);
                        ctx.getGcState().recordCollectorSideEffect();
                    } else {
                        canRunCallback = false;
                    }
                }
                if (canRunCallback && ref.getCallback() != null) {
                    if (refs == null) {
                        refs = new ArrayList<>();
                    }
                    refs.add(ref);
                }
            }
            reference = queue.poll();
        } while (reference != null);
        if (refs != null && !refs.isEmpty()) {
            return new WeakrefCallbackAction(refs.toArray(new PReferenceType.WeakRefStorage[0]));
        }
        return null;
    }

    public static void schedulePendingCallbacks(PythonContext ctx, Thread targetThread) {
        if (!ctx.getGcState().isEnabled() || ctx.getOption(PythonOptions.HoldCollectorActions)) {
            return;
        }
        PythonModule weakrefModule = ctx.lookupBuiltinModule(T__WEAKREF);
        if (weakrefModule == null) {
            return;
        }
        Object queueObj = HiddenAttr.ReadNode.executeUncached(weakrefModule, WEAK_REF_QUEUE, null);
        if (queueObj instanceof ReferenceQueue<?> queue) {
            WeakrefCallbackAction action = drainWeakRefQueue(ctx, queue, null);
            if (action != null) {
                ctx.getAsyncHandler().submitAction(action, targetThread);
            }
        }
    }

    private void registerCallbackAction(PythonContext ctx) {
        if (ctx.getOption(PythonOptions.HoldCollectorActions)) {
            // weakref.finalize has its own atexit hook. Ordinary callbacks stay suppressed.
            return;
        }
        ctx.registerAsyncAction(() -> {
            if (!ctx.getGcState().isEnabled()) {
                return null;
            }
            Reference<? extends Object> reference = null;
            if (PythonOptions.AUTOMATIC_ASYNC_ACTIONS) {
                try {
                    reference = weakRefQueue.remove();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            } else {
                reference = weakRefQueue.poll();
            }
            return drainWeakRefQueue(ctx, weakRefQueue, reference);
        });
    }

    // getweakrefcount(obj)
    @Builtin(name = "getweakrefcount", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class GetWeakRefCountNode extends PythonBuiltinNode {
        @Specialization
        public Object getCount(PReferenceType pReferenceType) {
            return pReferenceType.getWeakRefCount();
        }

        @Fallback
        public Object getCount(@SuppressWarnings("unused") Object none) {
            return 0;
        }
    }

    // getweakrefs()
    @Builtin(name = "getweakrefs", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class GetWeakRefsNode extends PythonBuiltinNode {
        @Specialization
        public Object getRefs(@SuppressWarnings("unused") Object object) {
            return PNone.NONE;
        }
    }

    @Builtin(name = "__weakref__", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    public abstract static class GetWeakRefDescriptorNode extends PythonBuiltinNode {
        @Specialization
        static Object get(PythonAbstractObject object,
                        @Bind Node inliningTarget,
                        @Cached HiddenAttr.ReadNode readWeaklistNode) {
            Object ref = readWeaklistNode.execute(inliningTarget, object, HiddenAttr.WEAKLIST, null);
            return ref == null ? PNone.NONE : ref;
        }
    }

    // _remove_dead_weakref()
    @Builtin(name = "_remove_dead_weakref", minNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    public abstract static class RemoveDeadWeakRefsNode extends PythonBuiltinNode {
        @Specialization
        public Object removeDeadRefs(@SuppressWarnings("unused") PDict dict, @SuppressWarnings("unused") Object key) {
            // TODO: do the removal from the dict ... (_weakref.c:60)
            return PNone.NONE;
        }
    }

    @Builtin(name = "proxy", minNumOfPositionalArgs = 1, parameterNames = {"object", "callable"}, numOfPositionalOnlyArgs = 2)
    @GenerateNodeFactory
    public abstract static class ProxyNode extends PythonBuiltinNode {
        @Specialization
        public static Object proxy(VirtualFrame frame, Object object, Object callback,
                        @Bind Node inliningTarget,
                        @Cached ProxyTypeBuiltins.NewProxyTypeNode newNode) {
            return newNode.execute(frame, inliningTarget, object, callback);
        }
    }
}
