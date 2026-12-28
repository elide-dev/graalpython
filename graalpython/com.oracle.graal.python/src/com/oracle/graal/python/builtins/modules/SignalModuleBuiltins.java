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

import static com.oracle.graal.python.nodes.BuiltinNames.T__SIGNAL;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;
import static com.oracle.graal.python.util.TimeUtils.SEC_TO_US;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.PythonOS;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.Python3Core;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.exception.OSErrorEnum;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.lib.PyCallableCheckNode;
import com.oracle.graal.python.lib.PyNumberAsSizeNode;
import com.oracle.graal.python.lib.PyTimeFromObjectNode;
import com.oracle.graal.python.lib.PyTimeFromObjectNode.RoundType;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PConstructAndRaiseNode;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.WriteUnraisableNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.util.CannotCastException;
import com.oracle.graal.python.nodes.util.CastToJavaIntExactNode;
import com.oracle.graal.python.runtime.AsyncHandler;
import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.graal.python.runtime.ElidePosixSupport.SignalDelivery;
import com.oracle.graal.python.runtime.GilNode;
import com.oracle.graal.python.runtime.PosixSupport.PosixErrnoException;
import com.oracle.graal.python.runtime.PosixSupport.PosixException;
import com.oracle.graal.python.runtime.PosixSupport.Timeval;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.PythonOptions;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.exception.PythonErrorType;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.ThreadLocalAction;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.TruffleLogger;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

import sun.misc.Signal;
import sun.misc.SignalHandler;

@CoreFunctions(defineModule = "_signal", isEager = true)
public final class SignalModuleBuiltins extends PythonBuiltins {

    private static final TruffleLogger LOGGER = PythonLanguage.getLogger(SignalModuleBuiltins.class);
    private static final int ITIMER_REAL = 0;
    private static final int ITIMER_VIRTUAL = 1;
    private static final int ITIMER_PROF = 2;
    private static final TruffleString T_ITIMER_ERROR = tsLiteral("ItimerError");
    static final TruffleString T_SIGNAL_NUMBER_OUT_OF_RANGE = tsLiteral("signal number out of range");

    public static final String J_DEFAULT_INT_HANDLER = "default_int_handler";
    public static final TruffleString T_DEFAULT_INT_HANDLER = tsLiteral(J_DEFAULT_INT_HANDLER);

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return SignalModuleBuiltinsFactory.getFactories();
    }

    @Override
    public void initialize(Python3Core core) {
        super.initialize(core);
        addBuiltinConstant("SIG_DFL", Signals.SIG_DFL);
        addBuiltinConstant("SIG_IGN", Signals.SIG_IGN);
        addBuiltinConstant("ITIMER_REAL", ITIMER_REAL);
        addBuiltinConstant("ITIMER_VIRTUAL", ITIMER_VIRTUAL);
        addBuiltinConstant("ITIMER_PROF", ITIMER_PROF);
        addBuiltinConstant("NSIG", Signals.SIGMAX + 1);
        if (PythonLanguage.getPythonOS() == PythonOS.PLATFORM_WIN32) {
            addBuiltinConstant("CTRL_C_EVENT", 0);
            addBuiltinConstant("CTRL_BREAK_EVENT", 1);
        }
    }

    /*
     * When using emulated posix mode (where we esentially emulate Linux), we rely on some signals
     * being present even if they don't exist on the underlying platform, i.e. SIGKILL doesn't exist
     * on Windows, but we still need to pass it to emulated kill.
     */
    private enum EmulatedSignal {
        TERM(15),
        KILL(9);

        public final TruffleString name;
        public final int number;

        EmulatedSignal(int number) {
            this.name = tsLiteral("SIG" + name());
            this.number = number;
        }
    }

    @Override
    public void postInitialize(Python3Core core) {
        super.postInitialize(core);

        PythonModule signalModule = core.lookupBuiltinModule(T__SIGNAL);
        ModuleData moduleData = new ModuleData();
        signalModule.setModuleState(moduleData);
        signalModule.setAttribute(T_ITIMER_ERROR, core.lookupType(PythonBuiltinClassType.SignalItimerError));

        for (int i = 0; i < Signals.PYTHON_SIGNAL_NAMES.length; i++) {
            TruffleString name = Signals.PYTHON_SIGNAL_NAMES[i];
            if (name != null) {
                moduleData.signals.put(Signals.SIGNAL_NAMES[i], i);
                signalModule.setAttribute(name, i);
            }
        }

        var context = core.getContext();
        if (!context.getEnv().isPreInitialization()) {
            patchPostInitialize(core);
            if (context.getHostPosixSupport() == null) {
                registerSignalActions(context, moduleData);
                if (context.getOption(PythonOptions.InstallSignalHandlers) && context.getOption(PythonOptions.AllowSignalHandlers)) {
                    Object defaultSigintHandler = signalModule.getAttribute(T_DEFAULT_INT_HANDLER);
                    assert defaultSigintHandler != PNone.NO_VALUE;
                    SignalNode.signal(null, new Signal("INT").getNumber(), defaultSigintHandler, moduleData);
                }
            }
        }
    }

    private static void registerSignalActions(PythonContext context, ModuleData moduleData) {
        context.registerAsyncAction(() -> {
            AsyncHandler.AsyncAction poll = moduleData.signalQueue.poll();
            if (PythonOptions.AUTOMATIC_ASYNC_ACTIONS) {
                try {
                    while (poll == null) {
                        moduleData.signalSema.acquire();
                        poll = moduleData.signalQueue.poll();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return poll;
        });
    }

    @Override
    public boolean hasPatchPostInitialize() {
        return true;
    }

    @Override
    public void patchPostInitialize(Python3Core core) {
        PythonContext context = core.getContext();
        PythonModule signalModule = core.lookupBuiltinModule(T__SIGNAL);
        ModuleData moduleData = signalModule.getModuleState(ModuleData.class);
        if (context.getPosixSupport().getCapabilities().emulatedSignals()) {
            for (EmulatedSignal signal : EmulatedSignal.values()) {
                if (signalModule.getAttribute(signal.name) == PNone.NO_VALUE) {
                    moduleData.signals.put(signal.name(), signal.number);
                    signalModule.setAttribute(signal.name, signal.number);
                }
            }
        }
        ElidePosixSupport host = context.getHostPosixSupport();
        if (host != null) {
            // A preinitialized context has no signal dispatcher or host binding yet.
            registerSignalActions(context, moduleData);
            if (context.getOption(PythonOptions.InstallSignalHandlers) && context.getOption(PythonOptions.AllowSignalHandlers) && !context.getOption(PythonOptions.NoAsyncActions)) {
                Integer interrupt = moduleData.signals.get("INT");
                if (interrupt != null) {
                    moduleData.signalHandlers.put(interrupt, signalModule.getAttribute(T_DEFAULT_INT_HANDLER));
                }
            }
            moduleData.hostSignals = new HostSignals(context, moduleData);
            host.attachSignals(moduleData.hostSignals);
            moduleData.reportHostHandlers(host, true);
        }
    }

    /** Also called on cancellation, when the usual exit notification is skipped. */
    @TruffleBoundary
    public static void detachHostSignals(PythonContext context) {
        PythonModule module = context.lookupBuiltinModule(T__SIGNAL);
        ModuleData data = module == null ? null : module.getModuleState(ModuleData.class);
        if (data != null && data.hostSignals != null && data.hostSignals.close()) {
            ElidePosixSupport host = context.getHostPosixSupport();
            data.reportHostHandlers(host, false);
            host.detachSignals(data.hostSignals);
        }
    }

    /**
     * Runs Python signal handlers whose signal has already been received but whose handler has not
     * run yet on the main thread. CPython runs pending handlers when a blocking call such as
     * {@code select()} returns, so that a handler's exception interrupts the call; here the handler
     * is submitted to the main thread by another thread, so this waits (bounded) for that to happen.
     * Cheap when no signal is pending, which is the common case.
     */
    @TruffleBoundary
    public static void runPendingSignalHandlers(Node node, PythonContext context) {
        if (Thread.currentThread() != context.getMainThread()) {
            return;
        }
        PythonModule mod = context.lookupBuiltinModule(T__SIGNAL);
        ModuleData data = mod == null ? null : mod.getModuleState(ModuleData.class);
        if (data == null || data.pendingHandlers.get() == 0) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(100);
        while (data.pendingHandlers.get() > 0 && System.nanoTime() < deadline) {
            TruffleSafepoint.poll(node);
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        TruffleSafepoint.poll(node);
    }

    @TruffleBoundary
    public static int signalFromName(PythonContext context, String name) {
        PythonModule mod = context.lookupBuiltinModule(T__SIGNAL);
        return mod.getModuleState(ModuleData.class).signals.getOrDefault(name, -1);
    }

    @TruffleBoundary
    public static void triggerEmulatedSignal(PythonContext context, String name) {
        PythonModule mod = context.lookupBuiltinModule(T__SIGNAL);
        ModuleData data = mod.getModuleState(ModuleData.class);
        if (data == null) {
            return;
        }
        triggerSignal(context, data, data.signals.getOrDefault(name, -1));
    }

    @TruffleBoundary
    static void interruptMain(Node node, PythonContext context, int signum) {
        PythonModule module = context.lookupBuiltinModule(T__SIGNAL);
        ModuleData data = module == null ? null : module.getModuleState(ModuleData.class);
        if (data == null || data.callableHandler(signum) == null) {
            return;
        }
        if (data.hostSignals != null) {
            context.getHostPosixSupport().raiseLocalSignal(data.hostSignals, signum);
        } else {
            triggerSignal(context, data, signum);
        }
        runPendingSignalHandlers(node, context);
    }

    private static void triggerSignal(PythonContext context, ModuleData data, int signum) {
        Object handler = data.callableHandler(signum);
        if (handler != null) {
            data.trip(context, new SignalTriggerAction(handler, signum, data));
        }
    }

    public static void resetSignalHandlers(PythonModule mod) {
        ModuleData data = mod.getModuleState(ModuleData.class);
        if (data != null && data.hostSignals == null) {
            for (Map.Entry<Integer, SignalHandler> entry : data.defaultSignalHandlers.entrySet()) {
                try {
                    Signals.setSignalHandler(entry.getKey(), entry.getValue());
                } catch (IllegalArgumentException e) {
                    // Resetting the signal handlers to their original values is best-effort and
                    // may not work, so we ignore errors here.
                }
            }
            data.signalHandlers.clear();
            data.defaultSignalHandlers.clear();
        }
    }

    private static class SignalTriggerAction extends AsyncHandler.AsyncPythonAction {
        private final Object callableObject;
        private final int signum;
        private final ModuleData data;

        SignalTriggerAction(Object callable, int signum, ModuleData data) {
            this.callableObject = callable;
            this.signum = signum;
            this.data = data;
        }

        @Override
        public Object callable() {
            // called once, on the main thread, when the handler is about to run
            data.tripped.set(signum, 0);
            data.pendingHandlers.decrementAndGet();
            return callableObject;
        }

        @Override
        public Object[] arguments() {
            return new Object[]{signum, null};
        }

        @Override
        public int frameIndex() {
            return 1;
        }
    }

    @Builtin(name = "valid_signals")
    @GenerateNodeFactory
    abstract static class ValidSignalsNode extends PythonBuiltinNode {
        @Specialization
        static Object validSignals(
                        @Bind PythonLanguage language) {
            int signalCount = 0;
            for (int i = 0; i < Signals.SIGNAL_NAMES.length; i++) {
                if (Signals.SIGNAL_NAMES[i] != null) {
                    signalCount++;
                }
            }
            int[] validSignals = new int[signalCount];
            int j = 0;
            for (int i = 0; i < Signals.SIGNAL_NAMES.length; i++) {
                if (Signals.SIGNAL_NAMES[i] != null) {
                    validSignals[j++] = i;
                }
            }

            return PFactory.createTuple(language, validSignals);
        }
    }

    @Builtin(name = "alarm", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"seconds"})
    @ArgumentClinic(name = "seconds", conversion = ArgumentClinic.ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class AlarmNode extends PythonUnaryClinicBuiltinNode {
        @Specialization
        static int alarm(VirtualFrame frame, int seconds,
                        @Bind PythonContext context,
                        @Bind Node inliningTarget,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            try {
                return context.getPosixSupport().alarm(seconds);
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SignalModuleBuiltinsClinicProviders.AlarmNodeClinicProviderGen.INSTANCE;
        }
    }

    @TruffleBoundary
    private static Object handlerToPython(SignalHandler handler, int signum, ModuleData data) {
        if (!(handler instanceof Signals.PythonSignalHandler)) {
            // Save default JVM handlers to be restored later
            data.defaultSignalHandlers.putIfAbsent(signum, handler);
        }
        if (handler == sun.misc.SignalHandler.SIG_DFL) {
            return Signals.SIG_DFL;
        } else if (handler == sun.misc.SignalHandler.SIG_IGN) {
            return Signals.SIG_IGN;
        } else if (handler instanceof Signals.PythonSignalHandler) {
            return data.signalHandlers.getOrDefault(signum, PNone.NONE);
        } else {
            // Most likely JVM's handler, pretend it's the default
            return Signals.SIG_DFL;
        }
    }

    @Builtin(name = "getsignal", declaresExplicitSelf = true, minNumOfPositionalArgs = 2, parameterNames = {"$mod", "signalnum"})
    @ArgumentClinic(name = "signalnum", conversion = ArgumentClinic.ClinicConversion.Index)
    @GenerateNodeFactory
    abstract static class GetSignalNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        @TruffleBoundary
        static Object getsignal(PythonModule mod, int signum,
                        @Bind Node inliningTarget) {
            if (!Signals.isValidSignal(signum)) {
                throw PRaiseNode.raiseStatic(inliningTarget, PythonErrorType.ValueError, T_SIGNAL_NUMBER_OUT_OF_RANGE);
            }
            ModuleData data = mod.getModuleState(ModuleData.class);
            if (data.hostSignals != null) {
                // Probing a JVM handler temporarily swaps it, even for a read-only getsignal().
                return data.signalHandlers.getOrDefault(signum, Signals.SIG_DFL);
            }
            return handlerToPython(Signals.getCurrentSignalHandler(signum), signum, data);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SignalModuleBuiltinsClinicProviders.GetSignalNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = J_DEFAULT_INT_HANDLER, minNumOfPositionalArgs = 0, takesVarArgs = true, takesVarKeywordArgs = false)
    @GenerateNodeFactory
    abstract static class DefaultIntHandlerNode extends PythonBuiltinNode {
        @Specialization
        static Object defaultIntHandler(@SuppressWarnings("unused") Object[] args,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, PythonErrorType.KeyboardInterrupt);
        }
    }

    @Builtin(name = "signal", minNumOfPositionalArgs = 3, declaresExplicitSelf = true)
    @GenerateNodeFactory
    abstract static class SignalNode extends PythonTernaryBuiltinNode {

        @Specialization
        static Object signalHandler(VirtualFrame frame, PythonModule self, Object signal, Object handler,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyNumberAsSizeNode asSizeNode,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            if (!context.getOption(PythonOptions.AllowSignalHandlers)) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSError(frame, OSErrorEnum.EPERM);
            }
            int signum = asSizeNode.executeExact(frame, inliningTarget, signal);
            if (context.getHostPosixSupport() != null) {
                if (context.getOption(PythonOptions.NoAsyncActions)) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSError(frame, OSErrorEnum.EPERM);
                }
                if (Thread.currentThread() != context.getMainThread()) {
                    throw PRaiseNode.raiseStatic(inliningTarget, PythonErrorType.ValueError, ErrorMessages.S, "signal only works in main thread of the main interpreter");
                }
                if (!Signals.isValidSignal(signum)) {
                    throw PRaiseNode.raiseStatic(inliningTarget, PythonErrorType.ValueError, T_SIGNAL_NUMBER_OUT_OF_RANGE);
                }
                String name = Signals.signalNumberToName(signum);
                if (name.equals("KILL") || name.equals("STOP")) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSError(frame, OSErrorEnum.EINVAL);
                }
            }
            return signalHandlerBoundary(self, handler, inliningTarget, signum);
        }

        @TruffleBoundary
        private static Object signalHandlerBoundary(PythonModule self, Object handler, Node inliningTarget, int signum) {
            ModuleData data = self.getModuleState(ModuleData.class);
            if (PyCallableCheckNode.executeUncached(handler)) {
                if (data.hostSignals != null) {
                    return data.setHostHandler(signum, handler);
                }
                return signal(inliningTarget, signum, handler, data);
            } else {
                // Note: CPython checks if id is the same reference as SIG_IGN/SIG_DFL constants,
                // which
                // are instances of Handlers enum
                // The -1 fallback will be correctly reported as an error later on
                int id;
                try {
                    id = CastToJavaIntExactNode.executeUncached(handler);
                } catch (CannotCastException | PException e) {
                    id = -1;
                }
                if (data.hostSignals != null) {
                    if (id != Signals.SIG_DFL && id != Signals.SIG_IGN) {
                        throw PRaiseNode.raiseStatic(inliningTarget, PythonErrorType.TypeError, ErrorMessages.SIGNAL_MUST_BE_SIGIGN_SIGDFL_OR_CALLABLE_OBJ);
                    }
                    return data.setHostHandler(signum, id == Signals.SIG_DFL ? null : Signals.SIG_IGN);
                }
                return signal(inliningTarget, signum, id, data);
            }
        }

        static Object signal(Node raisingNode, int signum, Object handler, ModuleData data) {
            CompilerAsserts.neverPartOfCompilation();
            SignalHandler oldHandler;
            SignalTriggerAction signalTrigger = new SignalTriggerAction(handler, signum, data);
            PythonContext context = PythonContext.get(null);
            try {
                // runs on the JVM's signal dispatcher thread
                oldHandler = Signals.setSignalHandler(signum, () -> data.trip(context, signalTrigger));
            } catch (IllegalArgumentException e) {
                throw PRaiseNode.raiseStatic(raisingNode, PythonErrorType.ValueError, e);
            }
            Object result = handlerToPython(oldHandler, signum, data);
            data.signalHandlers.put(signum, handler);
            return result;
        }

        private static Object signal(Node raisingNode, int signum, int id, ModuleData data) {
            CompilerAsserts.neverPartOfCompilation();
            SignalHandler oldHandler;
            try {
                if (id == Signals.SIG_DFL && data.defaultSignalHandlers.containsKey(signum)) {
                    oldHandler = Signals.setSignalHandler(signum, data.defaultSignalHandlers.get(signum));
                } else {
                    oldHandler = Signals.setSignalHandler(signum, id);
                }
            } catch (IllegalArgumentException e) {
                throw PRaiseNode.raiseStatic(raisingNode, PythonErrorType.TypeError, ErrorMessages.SIGNAL_MUST_BE_SIGIGN_SIGDFL_OR_CALLABLE_OBJ);
            }
            Object result = handlerToPython(oldHandler, signum, data);
            data.signalHandlers.remove(signum);
            return result;
        }
    }

    @Builtin(name = "set_wakeup_fd", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "fd"}, keywordOnlyNames = {"warn_on_full_buffer"}, declaresExplicitSelf = true)
    @ArgumentClinic(name = "fd", conversion = ArgumentClinic.ClinicConversion.Int)
    @ArgumentClinic(name = "warn_on_full_buffer", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "true")
    @GenerateNodeFactory
    abstract static class SetWakeupFdNode extends PythonTernaryClinicBuiltinNode {
        private static final TruffleString T_FD_MUST_BE_NON_BLOCKING = tsLiteral("the fd %d must be in non-blocking mode");

        @Specialization
        static int doInt(VirtualFrame frame, PythonModule self, int fd, boolean warnOnFullBuffer,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Cached PRaiseNode raiseNode) {
            if (Thread.currentThread() != context.getMainThread()) {
                throw raiseNode.raise(inliningTarget, PythonErrorType.ValueError, ErrorMessages.S, "set_wakeup_fd only works in main thread of the main interpreter");
            }
            if (fd != -1) {
                try {
                    context.getPosixSupport().fstat(fd);
                } catch (PosixException e) {
                    throw raiseNode.raise(inliningTarget, PythonErrorType.ValueError, ErrorMessages.S, "invalid fd");
                }
                boolean blocking;
                try {
                    blocking = context.getPosixSupport().getBlocking(fd);
                } catch (PosixException e) {
                    throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
                }
                if (blocking) {
                    throw raiseNode.raise(inliningTarget, PythonErrorType.ValueError, T_FD_MUST_BE_NON_BLOCKING, fd);
                }
            }
            return setWakeupFd(self, fd, warnOnFullBuffer);
        }

        @TruffleBoundary
        private static int setWakeupFd(PythonModule self, int fd, boolean warnOnFullBuffer) {
            ModuleData data = self.getModuleState(ModuleData.class);
            int oldFd = data.wakeupFd;
            data.wakeupFd = fd;
            data.wakeupWarnOnFullBuffer = warnOnFullBuffer;
            return oldFd;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SignalModuleBuiltinsClinicProviders.SetWakeupFdNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "siginterrupt", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"signalnum", "flag"})
    @ArgumentClinic(name = "signalnum", conversion = ArgumentClinic.ClinicConversion.Int)
    @ArgumentClinic(name = "flag", conversion = ArgumentClinic.ClinicConversion.Boolean)
    @GenerateNodeFactory
    abstract static class SigInterruptNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static PNone doInt(VirtualFrame frame, @SuppressWarnings("unused") int signalnum, boolean flag,
                        @Bind Node inliningTarget,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            if (flag) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSError(frame, OSErrorEnum.EINVAL);
            }
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SignalModuleBuiltinsClinicProviders.SigInterruptNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "raise_signal", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"signalnum"})
    @ArgumentClinic(name = "signalnum", conversion = ArgumentClinic.ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class RaiseSignalNode extends PythonUnaryClinicBuiltinNode {
        @Specialization
        static PNone doInt(VirtualFrame frame, int signum,
                        @Bind PythonContext context,
                        @Bind Node inliningTarget,
                        @Cached GilNode gil,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            boolean main = Thread.currentThread() == context.getMainThread();
            long receivedBefore = main ? receivedBeforeRaise(context, signum) : -1;
            try {
                if (main) {
                    context.getPosixSupport().raise(signum);
                } else {
                    gil.release(true);
                    try {
                        context.getPosixSupport().raise(signum);
                    } finally {
                        gil.acquire();
                    }
                }
            } catch (PosixException e) {
                throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
            }
            if (receivedBefore >= 0) {
                waitForHandler(inliningTarget, context, receivedBefore);
            }
            return PNone.NONE;
        }

        /**
         * @return the number of signals received so far if a Python handler is installed for
         *         {@code signum}, -1 otherwise
         */
        @TruffleBoundary
        static long receivedBeforeRaise(PythonContext context, int signum) {
            PythonModule module = context.lookupBuiltinModule(T__SIGNAL);
            ModuleData data = module == null ? null : module.getModuleState(ModuleData.class);
            return data != null && data.callableHandler(signum) != null ? data.received.get() : -1;
        }

        /**
         * CPython runs the Python handler of a signal raised in the process before
         * {@code raise_signal} or a self-directed {@code kill} returns. The JVM dispatches signals on a separate thread, so wait
         * (bounded) until the signal arrived there and its handler ran at a safepoint here; the
         * handler's exception, if any, propagates out of {@link TruffleSafepoint#poll}.
         */
        @TruffleBoundary
        static void waitForHandler(Node node, PythonContext context, long receivedBefore) {
            ModuleData data = context.lookupBuiltinModule(T__SIGNAL).getModuleState(ModuleData.class);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (System.nanoTime() < deadline) {
                TruffleSafepoint.poll(node);
                if (data.received.get() > receivedBefore && data.pendingHandlers.get() == 0) {
                    return;
                }
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SignalModuleBuiltinsClinicProviders.RaiseSignalNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "setitimer", minNumOfPositionalArgs = 2, parameterNames = {"which", "seconds", "interval"})
    @ArgumentClinic(name = "which", conversion = ArgumentClinic.ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class SetitimerNode extends PythonTernaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SignalModuleBuiltinsClinicProviders.SetitimerNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object doIt(VirtualFrame frame, int which, Object seconds, Object interval,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyTimeFromObjectNode timeFromObjectNode,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Bind PythonLanguage language) {
            Timeval delay = toTimeval(frame, inliningTarget, seconds, timeFromObjectNode);
            Timeval intervalTimeval = toTimeval(frame, inliningTarget, interval, timeFromObjectNode);
            try {
                return createResultTuple(language, context.getPosixSupport().setitimer(which, delay, intervalTimeval));
            } catch (PosixException e) {
                throw raiseItimerError(frame, inliningTarget, e, constructAndRaiseNode);
            }
        }

        private static Timeval toTimeval(VirtualFrame frame, Node inliningTarget, Object obj, PyTimeFromObjectNode timeFromObjectNode) {
            if (obj == PNone.NO_VALUE) {
                return new Timeval(0, 0);
            }
            long microseconds = timeFromObjectNode.execute(frame, inliningTarget, obj, RoundType.CEILING, SEC_TO_US);
            return new Timeval(microseconds / SEC_TO_US, microseconds % SEC_TO_US);
        }

        private static PTuple createResultTuple(PythonLanguage language, Timeval[] timeval) {
            return PFactory.createTuple(language, new Object[]{toSeconds(timeval[0]), toSeconds(timeval[1])});
        }

        private static double toSeconds(Timeval timeval) {
            return timeval.getSeconds() + timeval.getMicroseconds() / (double) SEC_TO_US;
        }

        private static PException raiseItimerError(VirtualFrame frame, Node inliningTarget, PosixException e, PConstructAndRaiseNode.Lazy constructAndRaiseNode) {
            if (e instanceof PosixErrnoException errnoException) {
                throw constructAndRaiseNode.get(inliningTarget).executeWithArgsOnly(frame, PythonBuiltinClassType.SignalItimerError,
                                new Object[]{errnoException.getErrorCode(), errnoException.getMessageAsTruffleString()});
            }
            throw constructAndRaiseNode.get(inliningTarget).raiseOSErrorFromPosixException(frame, e);
        }
    }

    @Builtin(name = "getitimer", minNumOfPositionalArgs = 1, parameterNames = {"which"})
    @ArgumentClinic(name = "which", conversion = ArgumentClinic.ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class GetitimerNode extends PythonUnaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return SignalModuleBuiltinsClinicProviders.GetitimerNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object doIt(VirtualFrame frame, int which,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PConstructAndRaiseNode.Lazy constructAndRaiseNode,
                        @Bind PythonLanguage language) {
            try {
                return SetitimerNode.createResultTuple(language, context.getPosixSupport().getitimer(which));
            } catch (PosixException e) {
                throw SetitimerNode.raiseItimerError(frame, inliningTarget, e, constructAndRaiseNode);
            }
        }
    }

    /**
     * A host can deliver from outside the interpreter. Serialize shutdown with the wakeup write
     * and drop both references so a stale callback cannot retain the context or guest handlers.
     */
    private static final class HostSignals implements ElidePosixSupport.SignalSink {
        private PythonContext context;
        private ModuleData data;

        HostSignals(PythonContext context, ModuleData data) {
            this.context = context;
            this.data = data;
        }

        @Override
        @TruffleBoundary
        public synchronized SignalDelivery deliver(int signum) {
            if (context == null) {
                return SignalDelivery.CLOSED;
            }
            if (!Signals.isValidSignal(signum)) {
                return SignalDelivery.INVALID;
            }
            Object handler = data.signalHandlers.get(signum);
            if (handler == null) {
                return SignalDelivery.DEFAULT;
            }
            if (handler instanceof Integer) {
                return SignalDelivery.IGNORED;
            }
            data.trip(context, new SignalTriggerAction(handler, signum, data));
            return SignalDelivery.QUEUED;
        }

        synchronized boolean close() {
            if (context == null) {
                return false;
            }
            context = null;
            data = null;
            return true;
        }
    }

    private static final class ModuleData {
        HostSignals hostSignals;
        final Map<String, Integer> signals = new HashMap<>();
        // The host stores SIG_IGN as an integer. Missing entries represent SIG_DFL.
        final ConcurrentHashMap<Integer, Object> signalHandlers = new ConcurrentHashMap<>();
        final ConcurrentHashMap<Integer, SignalHandler> defaultSignalHandlers = new ConcurrentHashMap<>();
        final ConcurrentLinkedDeque<AsyncHandler.AsyncAction> signalQueue = new ConcurrentLinkedDeque<>();
        final Semaphore signalSema = new Semaphore(0);
        /**
         * The fd set with {@code signal.set_wakeup_fd}, or -1. Written from the thread that
         * receives the signal, see {@link #trip(PythonContext, SignalTriggerAction)}.
         */
        volatile int wakeupFd = -1;
        volatile boolean wakeupWarnOnFullBuffer = true;
        /** Signals received by the Java-level handlers, see {@link RaiseSignalNode}. */
        final AtomicLong received = new AtomicLong();
        /** Python handlers queued but not yet run on the main thread. */
        final AtomicInteger pendingHandlers = new AtomicInteger();
        final AtomicIntegerArray tripped = new AtomicIntegerArray(Signals.SIGMAX + 1);

        void reportHostHandlers(ElidePosixSupport host, boolean handled) {
            if (!signalHandlers.isEmpty()) {
                for (int signum : signalHandlers.keySet()) {
                    host.handlerChanged(hostSignals, signum, handled);
                }
            }
        }

        Object setHostHandler(int signum, Object handler) {
            Object previous = handler == null ? signalHandlers.remove(signum) : signalHandlers.put(signum, handler);
            // Finalizers may still change dispositions after the sink has been closed.
            PythonContext context = hostSignals.context;
            if (context != null && (previous == null) != (handler == null)) {
                context.getHostPosixSupport().handlerChanged(hostSignals, signum, handler != null);
            }
            return previous == null ? Signals.SIG_DFL : previous;
        }

        Object callableHandler(int signum) {
            Object handler = signalHandlers.get(signum);
            return handler instanceof Integer ? null : handler;
        }

        /**
         * Queues the Python-level handler for execution as an async action and, as CPython's C
         * signal handler does, writes the signal number to the wakeup fd. The Python handler only
         * runs once the main thread reaches a safepoint, which does not happen while it is blocked
         * in a native call such as {@code poll()}: the wakeup byte is what makes such a call return
         * (asyncio relies on it to wake its event loop for SIGCHLD).
         */
        void trip(PythonContext context, SignalTriggerAction trigger) {
            // Like CPython, keep one pending callback per signal number. A worker can
            // otherwise flood the main thread with safepoint actions before it gets the GIL.
            boolean enqueue = tripped.compareAndSet(trigger.signum, 0, 1);
            if (enqueue) {
                pendingHandlers.incrementAndGet();
            }
            received.incrementAndGet();
            // The wakeup byte goes first, as in CPython's trip_signal(): a failed write is
            // reported from the main thread before the handler runs.
            int fd = wakeupFd;
            if (fd != -1) {
                int errno = context.getPosixSupport().writeSignalWakeupByte(fd, (byte) trigger.signum);
                if (errno != 0) {
                    boolean fullBuffer = errno == OSErrorEnum.EAGAIN.getNumber() || errno == OSErrorEnum.EWOULDBLOCK.getNumber();
                    if (!fullBuffer || wakeupWarnOnFullBuffer) {
                        signalQueue.add(new WakeupWriteErrorAction(errno));
                        signalSema.release();
                    }
                }
            }
            if (enqueue) {
                signalQueue.add(trigger);
                signalSema.release();
            }
        }
    }

    /**
     * Reports a failed write to the wakeup fd through {@code sys.unraisablehook}, from the main
     * thread (the error cannot be raised in the thread that received the signal).
     */
    private static final class WakeupWriteErrorAction implements AsyncHandler.AsyncAction {
        private static final TruffleString T_WAKEUP_WRITE_ERROR = tsLiteral("Exception ignored when trying to write to the signal wakeup fd");
        private final int errno;

        WakeupWriteErrorAction(int errno) {
            this.errno = errno;
        }

        @Override
        public void execute(PythonContext context, ThreadLocalAction.Access access) {
            try {
                TruffleString message = context.getPosixSupport().strerror(errno);
                throw PConstructAndRaiseNode.getUncached().raiseOSError(null, errno, message, PNone.NONE);
            } catch (PException e) {
                WriteUnraisableNode.getUncached().execute(e.getUnreifiedException(), T_WAKEUP_WRITE_ERROR, PNone.NONE);
            }
        }
    }

}

// Checkstyle: stop
/*
 * (tfel): This class is supposed to go away to be replaced with a yet to be designed Truffle API
 * for signals
 */
final class Signals {
    static final int SIG_DFL = 0;
    static final int SIG_IGN = 1;
    static final int SIGMAX = 64;
    static final String[] SIGNAL_NAMES = new String[SIGMAX + 1];
    static final TruffleString[] PYTHON_SIGNAL_NAMES = new TruffleString[SIGMAX + 1];

    static {
        for (String signal : new String[]{"HUP", "INT", "BREAK", "QUIT", "ILL", "TRAP", "IOT", "ABRT", "EMT", "FPE",
                        "KILL", "BUS", "SEGV", "SYS", "PIPE", "ALRM", "TERM", "USR1", "USR2", "CLD", "CHLD", "PWR",
                        "IO", "URG", "WINCH", "POLL", "STOP", "TSTP", "CONT", "TTIN", "TTOU", "VTALRM", "PROF",
                        "XCPU", "XFSZ", "RTMIN", "RTMAX", "INFO", "STKFLT"}) {
            try {
                int number = new sun.misc.Signal(signal).getNumber();
                if (number > SIGMAX) {
                    continue;
                }
                SIGNAL_NAMES[number] = signal;
                PYTHON_SIGNAL_NAMES[number] = tsLiteral("SIG" + signal);
            } catch (IllegalArgumentException e) {
                // Ignore
            }
        }
    }

    static class PythonSignalHandler implements sun.misc.SignalHandler {
        private final Runnable handler;

        public PythonSignalHandler(Runnable handler) {
            this.handler = handler;
        }

        @Override
        public void handle(sun.misc.Signal arg0) {
            handler.run();
        }
    }

    static String signalNumberToName(int signum) {
        return isValidSignal(signum) ? SIGNAL_NAMES[signum] : "INVALID SIGNAL";
    }

    static boolean isValidSignal(int signum) {
        return signum > 0 && signum <= SIGMAX && SIGNAL_NAMES[signum] != null;
    }

    @TruffleBoundary
    synchronized static SignalHandler setSignalHandler(int signum, Runnable handler) throws IllegalArgumentException {
        return setSignalHandler(signum, new PythonSignalHandler(handler));
    }

    @TruffleBoundary
    synchronized static SignalHandler setSignalHandler(int signum, SignalHandler handler) throws IllegalArgumentException {
        return sun.misc.Signal.handle(new sun.misc.Signal(signalNumberToName(signum)), handler);
    }

    @TruffleBoundary
    synchronized static SignalHandler setSignalHandler(int signum, int handler) throws IllegalArgumentException {
        sun.misc.SignalHandler h;
        if (handler == SIG_DFL) {
            h = sun.misc.SignalHandler.SIG_DFL;
        } else if (handler == SIG_IGN) {
            h = sun.misc.SignalHandler.SIG_IGN;
        } else {
            throw new IllegalArgumentException();
        }
        return sun.misc.Signal.handle(new sun.misc.Signal(signalNumberToName(signum)), h);
    }

    @TruffleBoundary
    synchronized static SignalHandler getCurrentSignalHandler(int signum) {
        // To check what the current signal handler, we install default to get the current one
        // and immediately replace it again.
        sun.misc.SignalHandler oldH;
        try {
            oldH = sun.misc.Signal.handle(new sun.misc.Signal(signalNumberToName(signum)), sun.misc.SignalHandler.SIG_DFL);
        } catch (IllegalArgumentException e) {
            return sun.misc.SignalHandler.SIG_DFL;
        }
        try {
            sun.misc.Signal.handle(new sun.misc.Signal(signalNumberToName(signum)), oldH);
        } catch (IllegalArgumentException e) {
            return sun.misc.SignalHandler.SIG_DFL;
        }
        return oldH;
    }
}
