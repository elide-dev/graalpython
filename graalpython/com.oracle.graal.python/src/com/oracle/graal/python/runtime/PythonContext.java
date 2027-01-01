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
package com.oracle.graal.python.runtime;

import static com.oracle.graal.python.PythonLanguage.getPythonOS;
import static com.oracle.graal.python.PythonLanguage.throwIfUnsupported;
import static com.oracle.graal.python.annotations.PythonOS.PLATFORM_WIN32;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.RecursionError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.SystemError;
import static com.oracle.graal.python.builtins.modules.io.IONodes.T_CLOSED;
import static com.oracle.graal.python.builtins.modules.io.IONodes.T_FLUSH;
import static com.oracle.graal.python.builtins.objects.PythonAbstractObject.NATIVE_POINTER_FREED;
import static com.oracle.graal.python.builtins.objects.PythonAbstractObject.UNINITIALIZED;
import static com.oracle.graal.python.nodes.BuiltinNames.T_PYEXPAT;
import static com.oracle.graal.python.nodes.BuiltinNames.T_SHA3;
import static com.oracle.graal.python.nodes.BuiltinNames.T_STDERR;
import static com.oracle.graal.python.nodes.BuiltinNames.T_STDOUT;
import static com.oracle.graal.python.nodes.BuiltinNames.T_THREADING;
import static com.oracle.graal.python.nodes.BuiltinNames.T___BUILTINS__;
import static com.oracle.graal.python.nodes.BuiltinNames.T___MAIN__;
import static com.oracle.graal.python.nodes.BuiltinNames.T___STDOUT__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___ANNOTATIONS__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___FILE__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T_INSERT;
import static com.oracle.graal.python.nodes.StringLiterals.J_EXT_DLL;
import static com.oracle.graal.python.nodes.StringLiterals.J_EXT_DYLIB;
import static com.oracle.graal.python.nodes.StringLiterals.J_EXT_SO;
import static com.oracle.graal.python.nodes.StringLiterals.J_LIB_PREFIX;
import static com.oracle.graal.python.nodes.StringLiterals.T_DOT;
import static com.oracle.graal.python.nodes.StringLiterals.T_EMPTY_STRING;
import static com.oracle.graal.python.nodes.StringLiterals.T_JAVA;
import static com.oracle.graal.python.nodes.StringLiterals.T_NATIVE;
import static com.oracle.graal.python.nodes.StringLiterals.T_PATH;
import static com.oracle.graal.python.nodes.StringLiterals.T_SITE;
import static com.oracle.graal.python.nodes.StringLiterals.T_SLASH;
import static com.oracle.graal.python.nodes.StringLiterals.T_WARNINGS;
import static com.oracle.graal.python.nodes.truffle.TruffleStringMigrationHelpers.isJavaString;
import static com.oracle.graal.python.runtime.nativeaccess.NativeMemory.NULLPTR;
import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;
import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.nio.file.LinkOption;
import java.security.NoSuchAlgorithmException;
import java.security.ProviderException;
import java.security.SecureRandom;
import java.text.MessageFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TimeZone;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.logging.Level;

import org.graalvm.options.OptionKey;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.SandboxPolicy;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.PythonOS;
import com.oracle.graal.python.builtins.Python3Core;
import com.oracle.graal.python.builtins.modules.MarshalModuleBuiltins;
import com.oracle.graal.python.builtins.modules.MathGuards;
import com.oracle.graal.python.builtins.modules.SSLModuleBuiltins.SSLProtocolDefaults;
import com.oracle.graal.python.builtins.modules.SignalModuleBuiltins;
import com.oracle.graal.python.builtins.modules.SysModuleBuiltins;
import com.oracle.graal.python.builtins.modules.io.PendingWriter;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.cext.PythonNativeClass;
import com.oracle.graal.python.builtins.objects.cext.capi.CApiContext;
import com.oracle.graal.python.builtins.objects.cext.capi.ExternalFunctionInvoker;
import com.oracle.graal.python.builtins.objects.cext.capi.NativeCAPISymbol;
import com.oracle.graal.python.builtins.objects.cext.capi.PThreadState;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTiming;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.HandleContext;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.HandlePointerConverter;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.GetItemNode;
import com.oracle.graal.python.builtins.objects.common.HashingStorage;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageGetIterator;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIterator;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorKey;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorNext;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorValue;
import com.oracle.graal.python.builtins.objects.common.SequenceStorageNodes;
import com.oracle.graal.python.builtins.objects.contextvars.PContextVarsContext;
import com.oracle.graal.python.builtins.objects.decimal.DecimalModuleState;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.frame.PFrame;
import com.oracle.graal.python.builtins.objects.frame.PFrame.Reference;
import com.oracle.graal.python.builtins.objects.function.PArguments;
import com.oracle.graal.python.builtins.objects.function.PFunction;
import com.oracle.graal.python.builtins.objects.function.PKeyword;
import com.oracle.graal.python.builtins.objects.list.PList;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.builtins.objects.str.PString;
import com.oracle.graal.python.builtins.objects.str.StringNodes.StringReplaceNode;
import com.oracle.graal.python.builtins.objects.thread.PLock;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.lib.PyObjectCallMethodObjArgs;
import com.oracle.graal.python.lib.PyObjectGetAttr;
import com.oracle.graal.python.lib.PyObjectIsTrueNode;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.PRootNode;
import com.oracle.graal.python.nodes.SpecialAttributeNames;
import com.oracle.graal.python.nodes.SpecialMethodNames;
import com.oracle.graal.python.nodes.WriteUnraisableNode;
import com.oracle.graal.python.nodes.attributes.ReadAttributeFromObjectNode;
import com.oracle.graal.python.nodes.bytecode_dsl.PBytecodeDSLRootNode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.frame.ReadFrameNode;
import com.oracle.graal.python.nodes.object.SetDictNode;
import com.oracle.graal.python.nodes.statement.AbstractImportNode;
import com.oracle.graal.python.nodes.util.CannotCastException;
import com.oracle.graal.python.nodes.util.CastToTruffleStringNode;
import com.oracle.graal.python.runtime.AsyncHandler.AsyncAction;
import com.oracle.graal.python.runtime.PythonContextFactory.GetThreadStateNodeGen;
import com.oracle.graal.python.runtime.arrow.ArrowSupport;
import com.oracle.graal.python.runtime.exception.ExceptionUtils;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.exception.PythonExitException;
import com.oracle.graal.python.runtime.exception.PythonThreadKillException;
import com.oracle.graal.python.runtime.locale.PythonLocale;
import com.oracle.graal.python.runtime.nativeaccess.NativeAccessSupport;
import com.oracle.graal.python.runtime.nativeaccess.NativeContext;
import com.oracle.graal.python.runtime.nativeaccess.NativeMemory;
import com.oracle.graal.python.runtime.object.IDUtils;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.util.Consumer;
import com.oracle.graal.python.util.PythonSystemThreadTask;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.graal.python.util.ShutdownHook;
import com.oracle.graal.python.util.Supplier;
import com.oracle.graal.python.util.SuppressFBWarnings;
import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.ContextThreadLocal;
import com.oracle.truffle.api.HostCompilerDirectives.InliningCutoff;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.ThreadLocalAction;
import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.TruffleLanguage.ContextReference;
import com.oracle.truffle.api.TruffleLanguage.Env;
import com.oracle.truffle.api.TruffleLogger;
import com.oracle.truffle.api.TruffleOptions;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.debug.Debugger;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.NonIdempotent;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.exception.AbstractTruffleException;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameInstance;
import com.oracle.truffle.api.interop.ExceptionType;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.nodes.EncapsulatingNodeReference;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.strings.TruffleString.Encoding;
import com.oracle.truffle.api.utilities.CyclicAssumption;
import com.oracle.truffle.api.utilities.TriState;
import com.oracle.truffle.api.utilities.TruffleWeakReference;

import sun.misc.Unsafe;

@Bind.DefaultExpression("get($node)")
public final class PythonContext extends Python3Core {
    /**
     * A `PythonAbstractObject` that gets converted to native `nullptr`.
     */
    public static final PNone NATIVE_NULL = PNone.NO_VALUE;

    public static final TruffleString T_IMPLEMENTATION = tsLiteral("implementation");
    @Deprecated public static final boolean DEBUG_CAPI = false;
    public static final Unsafe UNSAFE = PythonUtils.initUnsafe();

    private static final TruffleLogger LOGGER = PythonLanguage.getLogger(PythonContext.class);
    private static final long SIZEOF_INT64 = 8;

    public final HandleContext handleContext;
    public final NativeBufferContext nativeBufferContext = new NativeBufferContext();
    public final ArrowSupport arrowSupport = new ArrowSupport(this);

    public boolean isDebugCAPI() {
        return getOption(PythonOptions.DebugCAPI);
    }

    /**
     * List of native memory that should be free'd if this context is finalized.
     */
    private List<Long> nativeResources;

    private volatile boolean finalizing;
    private final Assumption noForcedThreadShutdown = Assumption.create("No running Python thread has been shut down");

    /* Counter used to give code compiled from interactive sources unique filenames. */
    private long interactiveSourceCount;

    private TruffleString sysPath0;

    public TruffleString getSysPath0() {
        return sysPath0;
    }

    public void setSysPath0(TruffleString sysPath0) {
        this.sysPath0 = sysPath0;
    }

    // Used for testing only.
    public boolean wasStackWalk;

    public static boolean isCurrentThreadVirtual() {
        return NativeAccessSupport.isCurrentThreadVirtual();
    }

    @TruffleBoundary
    public static String getSupportLibName(PythonOS os, String libName) {
        // note: this should be aligned with MX's "lib" substitution
        return switch (os) {
            case PLATFORM_LINUX -> J_LIB_PREFIX + libName + J_EXT_SO;
            case PLATFORM_DARWIN -> J_LIB_PREFIX + libName + J_EXT_DYLIB;
            case PLATFORM_WIN32 -> libName + J_EXT_DLL;
            default -> libName;
        };
    }

    @TruffleBoundary
    public static String getSupportLibName(String libName) {
        throwIfUnsupported("Trying to load a native library on an unsupported platform. " +
                        "This is not possible and will fail. " +
                        "Ensure that native access is disallowed for this context and configure GraalPy to use Java backends where possible. " +
                        "Refer to https://www.graalvm.org/python/docs/ for more information on native and Java module backends.");
        return getSupportLibName(getPythonOS(), libName);
    }

    /**
     * Encodes the provided {@link TruffleString} as UTF-8 bytes and copies the bytes (and an
     * additional NUL char) to a freshly allocated off-heap {@code int8*} (using {@code Unsafe}).
     *
     * @param string The string to copy to native.
     * @param contextMemory If {@code true}, the allocated memory will automatically be released at
     *            context finalization. Otherwise, the caller needs to manually free the memory.
     */
    @TruffleBoundary
    public long stringToNativeUtf8Bytes(TruffleString string, boolean contextMemory) {
        if (!isNativeAccessAllowed()) {
            throw CompilerDirectives.shouldNotReachHere();
        }
        TruffleString utf8String = string.switchEncodingUncached(Encoding.UTF_8);
        long mem;
        int byteLength = utf8String.byteLength(Encoding.UTF_8);
        if (contextMemory) {
            mem = allocateContextMemory(byteLength + 1);
            NativeMemory.writeByte(mem + byteLength, (byte) 0);
        } else {
            mem = NativeMemory.callocByteArray(byteLength + 1);
        }
        utf8String.copyToNativeMemoryUncached(0, mem, 0, byteLength, Encoding.UTF_8);
        return mem;
    }

    public void ensureNativeAccess() {
        if (!nativeAccessAllowed) {
            CompilerDirectives.transferToInterpreter();
            throw new RuntimeException("Native access not allowed, cannot manipulate native memory");
        }
    }

    /**
     * An enum of events which can currently be traced using python's tracing
     */
    public enum TraceEvent {
        CALL("call"),
        EXCEPTION("exception"),
        LINE("line"),
        OPCODE("opcode"),
        RETURN("return"),
        DISABLED("");

        public final TruffleString pythonName;

        TraceEvent(String pythonName) {
            this.pythonName = tsLiteral(pythonName);
        }
    }

    /**
     * An enum of events used by python's source code profiler
     *
     * 'call', 'return', 'c_call', 'c_return', or 'c_exception'
     */
    public enum ProfileEvent {
        CALL("call"),
        C_CALL("c_call"),
        C_EXCEPTION("c_exception"),
        C_RETURN("c_return"),
        RETURN("return");

        public final TruffleString name;

        ProfileEvent(String name) {
            this.name = tsLiteral(name);
        }
    }

    public static final class GCState {
        private boolean enabled = true;
        private int debug;

        private final int[] thresholds = {
                        700, // { .threshold = 700, },
                        10, // { .threshold = 10, },
                        10, // { .threshold = 10, },
        };

        private final AtomicLong sideEffectEpoch = new AtomicLong();
        private volatile boolean hasFullGc;
        private volatile long lastFullGcEndNanos;
        private volatile long heapUsedAfterLastFullGc;
        private volatile long lastCollectSideEffectEpoch = -1L;
        private volatile long lastCollectThreadId = -1L;
        private volatile int lastCollectRootHash;
        private volatile int lastCollectSourceHash;
        private volatile int lastCollectCharEnd = -1;
        private volatile int lastCollectEndLine = -1;
        private volatile int lastCollectStartColumn = -1;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getDebug() {
            return debug;
        }

        public void setDebug(int debug) {
            this.debug = debug;
        }

        public int[] getThresholds() {
            return thresholds;
        }

        public long getSideEffectEpoch() {
            return sideEffectEpoch.get();
        }

        public void recordCollectorSideEffect() {
            sideEffectEpoch.incrementAndGet();
        }

        public boolean hasFullGc() {
            return hasFullGc;
        }

        public long getLastFullGcEndNanos() {
            return lastFullGcEndNanos;
        }

        public long getHeapUsedAfterLastFullGc() {
            return heapUsedAfterLastFullGc;
        }

        public boolean hasSideEffectsSinceLastFullGc() {
            return !hasFullGc || sideEffectEpoch.get() != lastCollectSideEffectEpoch;
        }

        public long getLastCollectThreadId() {
            return lastCollectThreadId;
        }

        public int getLastCollectRootHash() {
            return lastCollectRootHash;
        }

        public int getLastCollectSourceHash() {
            return lastCollectSourceHash;
        }

        public int getLastCollectCharEnd() {
            return lastCollectCharEnd;
        }

        public int getLastCollectEndLine() {
            return lastCollectEndLine;
        }

        public int getLastCollectStartColumn() {
            return lastCollectStartColumn;
        }

        public void recordFullGc(long endNanos, long heapUsed, boolean hadSideEffects, long epochAfter,
                        long threadId, int rootHash, int sourceHash, int charEnd, int endLine, int startColumn) {
            this.lastFullGcEndNanos = endNanos;
            this.heapUsedAfterLastFullGc = heapUsed;
            this.lastCollectSideEffectEpoch = hadSideEffects ? -1L : epochAfter;
            this.lastCollectThreadId = threadId;
            this.lastCollectRootHash = rootHash;
            this.lastCollectSourceHash = sourceHash;
            this.lastCollectCharEnd = charEnd;
            this.lastCollectEndLine = endLine;
            this.lastCollectStartColumn = startColumn;
            this.hasFullGc = true;
        }

        public void advanceCoalescedCallerSite(int charEnd, int endLine, int startColumn) {
            this.lastCollectCharEnd = charEnd;
            this.lastCollectEndLine = endLine;
            this.lastCollectStartColumn = startColumn;
        }
    }

    public static final class BytecodeLoadScratch {
        public byte[] pycBytes;
        public byte[] hashBytes;
        public boolean inUse;
    }

    /**
     * A class to store thread-local data mostly like CPython's {@code PyThreadState}.
     */
    public static final class PythonThreadState {
        private volatile boolean shuttingDown = false;

        /* A temporary native detach leaves this object cached in Truffle's ContextThreadLocal. */
        private boolean unused;

        /*
         * The reference to the last top frame on the Python stack during interop calls. Initially,
         * this is EMPTY representing the top frame.
         */
        PFrame.Reference topframeref = Reference.EMPTY;

        WeakReference<PLock> sentinelLock;

        /* corresponds to 'PyThreadState.exc_info' */
        private AbstractTruffleException caughtException = PException.NO_EXCEPTION;

        /* set to emulate Py_ReprEnter/Leave */
        HashSet<Object> reprObjectSet;

        /* corresponds to 'PyThreadState.dict' */
        PDict dict;

        /* The native pointer if we need to expose the thread state as PyThreadState struct. */
        long nativePointer = UNINITIALIZED;

        /*
         * Pointer to the native thread-local variable used to store the native PyThreadState struct
         * for this thread.
         */
        long nativeThreadLocalVarPointer;
        private NativeThreadAffinity nativeTwin;
        private Map<ThreadLocal<PDict>, PDict> localDicts;

        public PDict getLocalDict(ThreadLocal<PDict> key) {
            return localDicts == null ? null : localDicts.get(key);
        }

        public void setLocalDict(ThreadLocal<PDict> key, PDict value) {
            if (localDicts == null) {
                localDicts = new WeakHashMap<>();
            }
            localDicts.put(key, value);
        }

        /* The global tracing function, set by sys.settrace and returned by sys.gettrace. */
        Object traceFun;

        /* Keep track of execution to avoid tracing code inside the tracing function. */
        boolean tracing;

        /* Keep track of execution to avoid profiling code inside the profile function. */
        boolean profiling;

        /* Keep track of execution to avoid re-entering sys.monitoring callbacks. */
        boolean inMonitoring;

        /* Last exception object for which sys.monitoring RAISE/RERAISE/PY_THROW was already fired. */
        Object lastMonitoredException;

        /* Per-thread scratch buffers for .pyc loading and source hash validation. */
        WeakReference<BytecodeLoadScratch> bytecodeLoadScratch;

        /* Per-thread reusable scratch buffer for JSONWriter. */
        private byte[] jsonWriterBuffer;

        /* The event currently being traced, only useful if tracing is true. */
        TraceEvent tracingWhat;

        /* The global profiling function, set by sys.setprofile and returned by sys.getprofile. */
        Object profileFun;

        /*
         * the current contextvars.Context for the thread.
         */
        PContextVarsContext contextVarsContext;

        /*
         * The current running event loop
         */
        Object runningEventLoop;

        /*
         * A callable that should be called for the first iteration of an async generators.
         */
        Object asyncgenFirstIter;

        /*
         * Per-thread depth set by sys.set_coroutine_origin_tracking_depth().
         */
        int coroutineOriginTrackingDepth;

        /*
         * Instrumentation data for bytecode roots.
         */
        PBytecodeDSLRootNode.InstrumentationData instrumentationData;

        /*
         * Counter for C-level recursion depth used for Py_(Enter/Leave)RecursiveCall.
         */
        public int recursionDepth;

        // Python calls and the C API's Py_EnterRecursiveCall have independent budgets.
        public int pythonCallDepth;
        int asyncCallDepth = -1;

        /*
         * The constructor needs to have this particular signature such that we can use it for
         * ContextThreadLocal.
         */
        @SuppressWarnings("unused")
        public PythonThreadState(PythonContext context, Thread owner) {
        }

        public static PythonThreadState forThread(PythonContext context, Thread owner) {
            PythonThreadState shared = NativeThreadAffinity.attachedState(context, owner);
            return shared != null ? shared : new PythonThreadState(context, owner);
        }

        void shutdown() {
            shuttingDown = true;
        }

        public Object getRunningEventLoop() {
            return runningEventLoop;
        }

        public void setRunningEventLoop(Object runningEventLoop) {
            this.runningEventLoop = runningEventLoop;
        }

        public boolean isShuttingDown() {
            return shuttingDown;
        }

        public boolean isUnused() {
            return unused;
        }

        @TruffleBoundary
        boolean reprEnter(Object item) {
            if (reprObjectSet == null) {
                reprObjectSet = new HashSet<>();
            }
            return reprObjectSet.add(item);
        }

        @TruffleBoundary
        void reprLeave(Object item) {
            reprObjectSet.remove(item);
        }

        public AbstractTruffleException getCaughtException() {
            return caughtException;
        }

        public void setCaughtException(AbstractTruffleException caughtException) {
            this.caughtException = caughtException;
        }

        public void setTopFrameInfo(PFrame.Reference topframeref) {
            this.topframeref = topframeref;
        }

        public PFrame.Reference popTopFrameInfo() {
            PFrame.Reference ref = topframeref;
            topframeref = null;
            return ref;
        }

        public PDict getDict() {
            return dict;
        }

        public void setDict(PDict dict) {
            this.dict = dict;
        }

        public long getNativePointer() {
            return nativePointer;
        }

        public void setNativePointer(long pointer) {
            assert this.nativePointer == UNINITIALIZED;
            assert pointer != NATIVE_POINTER_FREED;
            this.nativePointer = pointer;
        }

        public void clearNativePointer() {
            assert this.nativePointer != NATIVE_POINTER_FREED;
            this.nativePointer = NATIVE_POINTER_FREED;
        }

        public void resetNativePointerAfterDetach() {
            assert this.nativePointer != NATIVE_POINTER_FREED;
            this.nativePointer = UNINITIALIZED;
        }

        public PContextVarsContext getContextVarsContext(Node node) {
            return getContextVarsContext(node, InlinedBranchProfile.getUncached());
        }

        public PContextVarsContext getContextVarsContext(Node node, InlinedBranchProfile initializeProfile) {
            if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, contextVarsContext == null)) {
                initializeProfile.enter(node);
                initializeContextVarsContext(node);
            }
            return contextVarsContext;
        }

        @TruffleBoundary
        private void initializeContextVarsContext(Node node) {
            contextVarsContext = PFactory.createContextVarsContext(PythonLanguage.get(node));
        }

        public void setContextVarsContext(PContextVarsContext contextVarsContext) {
            assert contextVarsContext != null;
            this.contextVarsContext = contextVarsContext;
        }

        public void dispose(PythonContext context, boolean clearNativeThreadLocalVarPointer, boolean markShuttingDown) {
            // This method may be called twice on the same object.
            if (nativeTwin != null) {
                nativeTwin.close();
                nativeTwin = null;
                // The TLS address is invalid once the platform thread has exited.
                nativeThreadLocalVarPointer = NULLPTR;
            }

            /*
             * Note: we may only free the native wrappers if they have no PythonObjectReference
             * otherwise it could happen that we free them here and again in
             * 'CApiTransitions.pollReferenceQueue'.
             */
            if (dict != null) {
                if (dict.isNative() && ((CApiContext.USE_PINNED_NATIVE_COMPANIONS && HandlePointerConverter.pointsToPyHandleSpace(dict.getNativePointer())) ||
                                dict.getNativeObjectReference() == null)) {
                    CApiTransitions.releaseNativeWrapper(context, dict.getNativePointer());
                }
                dict = null;
            }

            PThreadState.dispose(this, markShuttingDown);
            if (!markShuttingDown) {
                caughtException = null;
                topframeref = null;
                traceFun = null;
                tracing = false;
                profileFun = null;
                profiling = false;
                contextVarsContext = null;
                runningEventLoop = null;
                asyncgenFirstIter = null;
                coroutineOriginTrackingDepth = 0;
                recursionDepth = 0;
                pythonCallDepth = 0;
                asyncCallDepth = -1;
            }

            /*
             * Write 'NULL' to the native thread-local variable used to store the PyThreadState
             * struct such that it cannot accidentally be reused.
             */
            if (nativeThreadLocalVarPointer != NULLPTR && clearNativeThreadLocalVarPointer) {
                NativeMemory.writePtr(nativeThreadLocalVarPointer, NULLPTR);
            }
            nativeThreadLocalVarPointer = NULLPTR;
            if (!markShuttingDown) {
                unused = true;
            }
        }

        public Object getTraceFun() {
            return traceFun;
        }

        public void setTraceFun(Node location, Object traceFun, PythonLanguage language) {
            if (this.traceFun != traceFun) {
                enableTracingOrProfiling(location, language);
                this.traceFun = traceFun;
            }
        }

        public boolean isTracing() {
            return tracing;
        }

        public void tracingStart(TraceEvent newTracingWhat) {
            assert !this.tracing : "Attempt made to trace a call while inside a trace function. Did you forget to check isTracing before calling invokeTraceFunction?";
            this.tracing = true;
            setTracingWhat(newTracingWhat);
        }

        public void tracingStop() {
            this.tracing = false;
        }

        public TraceEvent getTracingWhat() {
            return tracingWhat;
        }

        public void setTracingWhat(TraceEvent tracingWhat) {
            this.tracingWhat = tracingWhat;
        }

        public void setProfileFun(Node location, Object profileFun, PythonLanguage language) {
            if (this.profileFun != profileFun) {
                enableTracingOrProfiling(location, language);
                this.profileFun = profileFun;
            }
        }

        public void enableTracingOrProfiling(Node location, PythonLanguage language) {
            if (language.noTracingOrProfilingAssumption.isValid()) {
                language.noTracingOrProfilingAssumption.invalidate();
            }
            try {
                PBytecodeDSLRootNode.updateAllToTracingConfig(language);
            } catch (MarshalModuleBuiltins.ReparseError e) {
                CompilerDirectives.transferToInterpreter();
                throw PRaiseNode.raiseStatic(location, SystemError, ErrorMessages.FAILED_TO_REPARSE_BYTECODE_FILE);
            }
        }

        public boolean isInMonitoring() {
            return inMonitoring;
        }

        public void enterMonitoring() {
            this.inMonitoring = true;
        }

        public void exitMonitoring() {
            this.inMonitoring = false;
        }

        public Object getLastMonitoredException() {
            return lastMonitoredException;
        }

        public void setLastMonitoredException(Object exc) {
            this.lastMonitoredException = exc;
        }

        public BytecodeLoadScratch getOrCreateBytecodeLoadScratch() {
            BytecodeLoadScratch scratch = bytecodeLoadScratch != null ? bytecodeLoadScratch.get() : null;
            if (scratch == null) {
                scratch = new BytecodeLoadScratch();
                bytecodeLoadScratch = new WeakReference<>(scratch);
            }
            return scratch;
        }

        public byte[] takeJsonWriterBuffer() {
            byte[] buf = jsonWriterBuffer;
            jsonWriterBuffer = null;
            return buf;
        }

        public void releaseJsonWriterBuffer(byte[] buf) {
            jsonWriterBuffer = buf;
        }

        public Object getProfileFun() {
            return profileFun;
        }

        public boolean isProfiling() {
            return profiling;
        }

        public void profilingStart() {
            assert !this.profiling : "Attempt made to trace a call while inside a profile function. Did you forget to check isProfiling before calling invokeTraceFunction?";
            this.profiling = true;
        }

        public void profilingStop() {
            this.profiling = false;
        }

        public Object getAsyncgenFirstIter() {
            return asyncgenFirstIter;
        }

        public void setAsyncgenFirstIter(Object asyncgenFirstIter) {
            this.asyncgenFirstIter = asyncgenFirstIter;
        }

        public int getCoroutineOriginTrackingDepth() {
            return coroutineOriginTrackingDepth;
        }

        public void setCoroutineOriginTrackingDepth(int coroutineOriginTrackingDepth) {
            this.coroutineOriginTrackingDepth = coroutineOriginTrackingDepth;
        }

        public void setNativeThreadLocalVarPointer(long ptr) {
            // either unset or same
            assert nativeThreadLocalVarPointer == NULLPTR || nativeThreadLocalVarPointer == ptr : //
                            String.format("ptr = %s; nativeThreadLocalVarPointer = %s", ptr, nativeThreadLocalVarPointer);
            this.nativeThreadLocalVarPointer = ptr;
        }

        public Object getNativeThreadLocalVarPointer() {
            return nativeThreadLocalVarPointer;
        }

        public boolean isNativeThreadStateInitialized() {
            return nativeThreadLocalVarPointer != NULLPTR;
        }
    }

    private static final class AtExitHook {
        final Object callable;
        final Object[] arguments;
        final PKeyword[] keywords;
        final RootNode rootNode;

        AtExitHook(Object callable, Object[] arguments, PKeyword[] keywords, RootNode rootNode) {
            this.callable = callable;
            this.arguments = arguments;
            this.keywords = keywords;
            this.rootNode = rootNode;
        }
    }

    @GenerateUncached
    @GenerateInline(inlineByDefault = true)
    public abstract static class GetThreadStateNode extends Node {

        @NeverDefault
        public static GetThreadStateNode create() {
            return GetThreadStateNodeGen.create();
        }

        @TruffleBoundary
        @NeverDefault
        public static GetThreadStateNode getUncached() {
            return GetThreadStateNodeGen.getUncached();
        }

        public abstract PythonThreadState execute(Node inliningTarget, PythonContext context);

        public final PythonThreadState execute(Node inliningTarget) {
            return execute(inliningTarget, PythonContext.get(inliningTarget));
        }

        public final PythonThreadState executeCached(PythonContext context) {
            return execute(this, context);
        }

        public final PythonThreadState executeCached() {
            return executeCached(PythonContext.get(this));
        }

        public final void setTopFrameInfoCached(PythonContext context, PFrame.Reference topframeref) {
            executeCached(context).topframeref = topframeref;
        }

        public final void clearTopFrameInfoCached(PythonContext context) {
            executeCached(context).topframeref = null;
        }

        @Specialization(guards = "!curThreadState.isShuttingDown()")
        @SuppressWarnings("unused")
        static PythonThreadState doNoShutdownWithContext(Node inliningTarget, PythonContext context,
                        @Bind("getThreadState(inliningTarget)") PythonThreadState curThreadState) {
            return curThreadState;
        }

        @Specialization(replaces = "doNoShutdownWithContext")
        @InliningCutoff
        static PythonThreadState doGenericWithContext(Node inliningTarget, PythonContext context) {
            PythonThreadState curThreadState = context.getLanguage(inliningTarget).getThreadStateLocal().get(context.env.getContext());
            if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, curThreadState.isShuttingDown())) {
                throw context.killThread();
            }
            return curThreadState;
        }

        @NonIdempotent
        static PythonThreadState getThreadState(Node n) {
            return PythonLanguage.get(n).getThreadStateLocal().get();
        }
    }

    private static final TruffleString T_PREFIX = T_SLASH;
    private static final TruffleString T_LIB_PYTHON_3 = tsLiteral("/lib/python" + PythonLanguage.MAJOR + "." + PythonLanguage.MINOR);
    private static final TruffleString T_LIB_GRAALPYTHON = tsLiteral("/lib/graalpy" + PythonLanguage.GRAALVM_MAJOR + "." + PythonLanguage.GRAALVM_MINOR);
    private static final TruffleString T_STD_LIB_PLACEHOLDER = tsLiteral("!stdLibHome!");
    private static final String J_NO_CORE_FATAL = "could not determine Graal.Python's core path - you must pass --python.CoreHome.";
    private static final String J_NO_PREFIX_WARNING = "could not determine Graal.Python's sys prefix path - you may need to pass --python.SysPrefix.";
    private static final String J_NO_CORE_WARNING = "could not determine Graal.Python's core path - you may need to pass --python.CoreHome.";
    private static final String J_NO_STDLIB = "could not determine Graal.Python's standard library path. You need to pass --python.StdLibHome if you want to use the standard library.";
    private static final String J_NO_CAPI = "could not determine Graal.Python's C API library path. You need to pass --python.CAPI if you want to use the C extension modules.";

    private PythonModule mainModule;
    private final List<ShutdownHook> shutdownHooks = new ArrayList<>();
    private final List<AtExitHook> atExitHooks = new ArrayList<>();
    private final List<Object> auditHooks = new ArrayList<>();
    private final List<Runnable> capiHooks = new ArrayList<>();
    private final HashMap<PythonNativeClass, CyclicAssumption> nativeClassStableAssumptions = new HashMap<>();
    private final ThreadGroup threadGroup = new ThreadGroup("GRAALPYTHON_THREADS");
    private final IDUtils idUtils = new IDUtils();

    @CompilationFinal private SecureRandom secureRandom;
    private InitializationEntropySource initializationEntropySource;

    @CompilationFinal private PosixSupport posixSupport;
    @CompilationFinal private NativeZlibSupport nativeZlib;
    @CompilationFinal private NativeBz2Support nativeBz2lib;
    @CompilationFinal private NativeLZMASupport nativeLZMA;

    // This is just a shortcut to the module state of _decimal module.
    // It's used all the time in decimal builtins and needs to be fast.
    @CompilationFinal private DecimalModuleState decimalModuleState;

    private volatile SSLProtocolDefaults sslProtocolDefaults;

    public SSLProtocolDefaults getSSLProtocolDefaults() {
        return sslProtocolDefaults;
    }

    public void setSSLProtocolDefaults(SSLProtocolDefaults sslProtocolDefaults) {
        this.sslProtocolDefaults = sslProtocolDefaults;
    }

    // if set to 0 the VM will set it to whatever it likes
    private final AtomicLong pythonThreadStackSize = new AtomicLong(0);

    @CompilationFinal private TruffleLanguage.Env env;

    /* map of Python threads' IDs to the corresponding 'threadStates' */
    private final Map<Thread, PythonThreadState> threadStateMapping = new WeakHashMap<>();
    // Virtual threads share the JVM's thread group. Only interrupt ones we created.
    @CompilationFinal private Set<Thread> virtualPythonThreads;
    private WeakReference<Thread> mainThread;

    /* List of non-Python level threads. Those threads will be joined in finalizeContext. */
    private final ArrayList<WeakReference<Thread>> systemThreads = new ArrayList<>();

    @CompilationFinal private PythonLock importLock = new PlatformLock(false);
    @CompilationFinal private boolean isInitialized = false;

    private OutputStream out;
    private OutputStream err;
    private InputStream in;

    public enum CApiState {
        UNINITIALIZED,
        INITIALIZING,
        INITIALIZED,
        FAILED,
        CANNOT_IMPORT
    }

    /** Initialization state of the C API context. */
    private volatile CApiState cApiState = CApiState.UNINITIALIZED;
    private final SysMonitoringState monitoringState = new SysMonitoringState();

    public SysMonitoringState getMonitoringState() {
        return monitoringState;
    }
    private final ReentrantLock cApiInitializationLock = new ReentrantLock(false);
    @CompilationFinal private CApiContext cApiContext;
    @CompilationFinal private boolean nativeAccessAllowed;
    @CompilationFinal private NativeContext nativeContext;

    public interface PythonLock {
        boolean tryLock();

        boolean isLocked();

        boolean isHeldByCurrentThread();

        int getHoldCount();

        Thread getOwner();

        boolean hasQueuedThreads();

        void lock();

        void lockInterruptibly() throws InterruptedException;

        boolean tryLock(long timeout, TimeUnit unit) throws InterruptedException;

        void unlock();
    }

    private static final class PlatformLock extends ReentrantLock implements PythonLock {
        private static final long serialVersionUID = 1L;

        PlatformLock(boolean fair) {
            super(fair);
        }

        @Override
        public Thread getOwner() {
            return super.getOwner();
        }
    }

    @CompilationFinal private PythonLock globalInterpreterLock = new PlatformLock(true);
    // Only the owner sets this, and unlocking satisfies any outstanding request.
    private boolean gilReleaseDeferred;
    @CompilationFinal private ThreadFactory nativeThreadFactory;

    public boolean hasNativeThreadAffinity() {
        return nativeThreadFactory != null;
    }

    void transferGil(Thread target) {
        ((NativeThreadAffinity.Lock) globalInterpreterLock).transfer(target);
    }

    @TruffleBoundary
    public <T> T callOnNativeThread(NativeThreadAffinity.Operation<T> operation) throws Throwable {
        PythonThreadState state = getThreadState(getLanguage());
        if (state.nativeTwin == null) {
            state.nativeTwin = new NativeThreadAffinity(this, state, nativeThreadFactory);
        }
        return state.nativeTwin.invoke(operation);
    }

    /*
     * Used to avoid triggering more async handlers from an async handler. We run those only on the
     * main thread, so it doesn't have to be thread-local.
     */
    private final AtomicBoolean inAsyncHandler = new AtomicBoolean(false);

    // The context-local resources
    private final AsyncHandler handler;
    private final AsyncHandler.SharedFinalizer sharedFinalizer;

    // decides if we run the async weakref callbacks and destructors
    private final GCState gcState = new GCState();

    // A thread-local to store the full path to the currently active import statement, for Jython
    // compat
    private final ThreadLocal<ArrayDeque<TruffleString>> currentImport = new ThreadLocal<>();

    /** State for the locale module, the default locale can be passed as an option */
    private PythonLocale currentLocale;

    /** The current time zone, which can be changed by {@code time.tzset()}. */
    private ZoneId currentZoneId;

    @CompilationFinal(dimensions = 1) private Object[] optionValues;

    // A successful Python patch is provisional until all other languages accept the context.
    // One initializer can therefore install its facilities twice, but never in two live contexts.
    private abstract static class InitialBinding {
        PythonContext owner;
    }

    // A single slot keeps nested host and compatibility initializers mutually exclusive.
    private static final class PosixBinding extends InitialBinding {
        final ElidePosixSupport host;
        final ElidePosixBackend descriptorAdapter;
        boolean closePending;

        PosixBinding(ElidePosixSupport host, ElidePosixBackend descriptorAdapter) {
            this.host = host;
            this.descriptorAdapter = descriptorAdapter;
        }
    }

    // Scoped host-to-context bootstrap handoff before TruffleContext exists; cleared in finally.
    @SuppressWarnings("TruffleStaticContextState")
    private static final ThreadLocal<PosixBinding> INITIAL_BACKEND = new ThreadLocal<>();
    @CompilationFinal private ElidePosixSupport hostPosix;

    private static final class ClockBinding extends InitialBinding {
        final PythonClock clock;
        final LongSupplier randomSeeds;

        ClockBinding(PythonClock clock, LongSupplier randomSeeds) {
            this.clock = clock;
            this.randomSeeds = randomSeeds;
        }
    }

    // Scoped host-to-context bootstrap handoff before TruffleContext exists; cleared in finally.
    @SuppressWarnings("TruffleStaticContextState")
    private static final ThreadLocal<ClockBinding> INITIAL_CLOCK = new ThreadLocal<>();
    @CompilationFinal private PythonClock clock;
    @CompilationFinal private LongSupplier randomSeeds;
    @CompilationFinal private long perfCounterStart;

    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    static Context createContextWithBackend(Supplier<Context> create, ElidePosixBackend backend) {
        return initializeWith(create, INITIAL_BACKEND, new PosixBinding(null, backend));
    }

    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    static Context createContextWithHost(Supplier<Context> create, ElidePosixSupport host) {
        return initializeWith(create, INITIAL_BACKEND, new PosixBinding(host, null));
    }

    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    static Context createContextWithClock(Supplier<Context> create, PythonClock clock, LongSupplier randomSeeds) {
        return initializeWith(create, INITIAL_CLOCK, new ClockBinding(clock, randomSeeds));
    }

    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    private static <T extends InitialBinding> Context initializeWith(Supplier<Context> create, ThreadLocal<T> slot, T value) {
        T previous = slot.get();
        slot.set(value);
        try {
            Context context = create.get();
            try {
                context.initialize("python");
                if (value instanceof PosixBinding && value.owner == null) {
                    throw new IllegalStateException("The initializer did not install the supplied POSIX implementation");
                }
                if (value instanceof ClockBinding && value.owner == null) {
                    throw new IllegalStateException("The initializer did not install the supplied Python clock");
                }
                return context;
            } catch (RuntimeException | Error e) {
                context.close();
                throw e;
            }
        } finally {
            if (previous == null) {
                slot.remove();
            } else {
                slot.set(previous);
            }
            if (value instanceof PosixBinding binding && binding.closePending) {
                // Initialization failed after setEnv and no replacement took ownership.
                binding.host.contextClosed();
            }
        }
    }

    public void disposeInitialBindings() {
        PosixSupport support = posixSupport instanceof LoggingPosixSupport logging ? logging.getDelegate() : posixSupport;
        if (support instanceof NativePosixSupport nativeSupport) {
            nativeSupport.disposeChildPipes();
        }
        if (clock != null) {
            ClockBinding binding = INITIAL_CLOCK.get();
            if (binding != null && binding.owner == this) {
                binding.owner = null;
            }
        }
        if (hostPosix != null) {
            // Failed initialization can skip finalizeContext, including signal detachment.
            SignalModuleBuiltins.detachHostSignals(this);
        }
        PosixBinding binding = INITIAL_BACKEND.get();
        if (binding != null && binding.owner == this) {
            // Truffle can still discard this patch and initialize a fresh context.
            binding.owner = null;
            binding.closePending = hostPosix != null;
        } else if (hostPosix != null) {
            hostPosix.contextClosed();
        }
    }

    public boolean useHostVirtualThreads() {
        return virtualPythonThreads != null;
    }

    public ElidePosixSupport getHostPosixSupport() {
        return hostPosix;
    }

    public ElidePosixSupport.Identity getPosixIdentity() {
        return hostPosix == null ? ElidePosixSupport.Identity.DYNAMIC : hostPosix.identity();
    }

    public PythonClock getClock() {
        return clock;
    }

    public LongSupplier getRandomSeeds() {
        return randomSeeds;
    }

    @TruffleBoundary
    public long monotonicNanos() {
        return clock == null ? System.nanoTime() : clock.monotonicNanos();
    }

    @TruffleBoundary
    public Instant wallTime() {
        return clock == null ? Instant.now() : Instant.ofEpochSecond(0, clock.epochNanos());
    }

    private boolean codecsInitialized;
    private final List<Object> codecSearchPath = new ArrayList<>();
    private final Map<TruffleString, PTuple> codecSearchCache = new HashMap<>();
    private final Map<TruffleString, Object> codecErrorRegistry = new HashMap<>();

    private int intMaxStrDigits;
    private int minIntBitLengthOverLimit;
    private static final double LOG2_10 = Math.log(10) / Math.log(2);

    // Used by CPython tests to selectively enable or disable frozen modules.
    private TriState overrideFrozenModules = TriState.UNDEFINED;

    /**
     * Per-interpreter override for checking legacy extension modules.
     * Subinterpreters are not supported yet, but keeping this state on the context makes the
     * eventual implementation independent for each interpreter.
     */
    private int overrideMultiInterpExtensionsCheck;

    // the full module name for package imports
    private TruffleString pyPackageContext;

    public RootCallTarget signatureContainer;

    // Used to store classes registered for interop behavior by the user
    // Keys: MetaObject/Class | Value: PythonClass[]
    public final PDict interopTypeRegistry;

    // Used to store classes generated for interop behavior by the user
    // Keys: MetaObject/Class | Value: PythonClass
    // Gets cleared every time a user registers a new class
    public final PDict interopGeneratedClassCache;

    // Invalidated every time a user registers a class
    public final CyclicAssumption interopTypeRegistryCacheValidAssumption = new CyclicAssumption("InteropTypeRegistryCacheValid");

    public TruffleString getPyPackageContext() {
        return pyPackageContext;
    }

    public void setPyPackageContext(TruffleString pyPackageContext) {
        this.pyPackageContext = pyPackageContext;
    }

    public List<Object> getCodecSearchPath() {
        return codecSearchPath;
    }

    public boolean isCodecsInitialized() {
        return codecsInitialized;
    }

    public void markCodecsInitialized() {
        this.codecsInitialized = true;
    }

    public Map<TruffleString, PTuple> getCodecSearchCache() {
        return codecSearchCache;
    }

    public Map<TruffleString, Object> getCodecErrorRegistry() {
        return codecErrorRegistry;
    }

    public int getIntMaxStrDigits() {
        return intMaxStrDigits;
    }

    /**
     * Returns cached bit length of a smallest positive number that is over the intMaxStrDigits
     * limit
     */
    public int getMinIntBitLengthOverLimit() {
        return minIntBitLengthOverLimit;
    }

    public void setIntMaxStrDigits(int intMaxStrDigits) {
        this.intMaxStrDigits = intMaxStrDigits;
        this.minIntBitLengthOverLimit = computeMinIntBitLengthOverLimit(intMaxStrDigits);
    }

    public TriState getOverrideFrozenModules() {
        return overrideFrozenModules;
    }

    public void setOverrideFrozenModules(TriState overrideFrozenModules) {
        this.overrideFrozenModules = overrideFrozenModules;
    }

    public int getOverrideMultiInterpExtensionsCheck() {
        return overrideMultiInterpExtensionsCheck;
    }

    public void setOverrideMultiInterpExtensionsCheck(int override) {
        this.overrideMultiInterpExtensionsCheck = override;
    }

    /** GraalPy does not support subinterpreters yet, so every context is currently the main one. */
    public boolean isMainInterpreter() {
        return true;
    }

    @TruffleBoundary
    private static int computeMinIntBitLengthOverLimit(int limit) {
        /*
         * Let L be the limit. Smallest positive number over the limit is 10 ^ L. Its bit length is
         * floor(log2(10 ^ L)) + 1. That is equivalent to floor(L * log2(10)) + 1;
         */
        double bitLength = Math.floor(limit * LOG2_10) + 1;
        if (MathGuards.fitInt(bitLength)) {
            return (int) bitLength;
        } else {
            // The number wouldn't be representable as BigInteger, so there's no practical limit
            return Integer.MAX_VALUE;
        }
    }

    public boolean tryEnterAsyncHandler() {
        return inAsyncHandler.compareAndSet(false, true);
    }

    public void leaveAsyncHandler() {
        inAsyncHandler.set(false);
    }

    public PythonContext(PythonLanguage language, TruffleLanguage.Env env) {
        super(language, env);
        this.interopTypeRegistry = PFactory.createDict(language);
        this.interopGeneratedClassCache = PFactory.createDict(language);
        this.env = env;
        if (env.isPreInitialization()) {
            // Context.Builder.build() can preinitialize and then patch on the same thread. Bind only when
            // PythonLanguage.patchContext restores the context for this embedder.
            perfCounterStart = monotonicNanos();
        } else {
            resetPerfCounter();
        }
        this.handler = new AsyncHandler(this);
        this.sharedFinalizer = new AsyncHandler.SharedFinalizer(this);
        this.optionValues = PythonOptions.createOptionValuesStorage(env);
        this.handleContext = HandleContext.create(getOption(PythonOptions.DebugCAPI));
        this.in = env.in();
        this.out = env.out();
        this.err = env.err();
        this.nativeAccessAllowed = env.isNativeAccessAllowed() && !PythonOS.isUnsupported() && NativeAccessSupport.isAvailable();
    }

    private static final ContextReference<PythonContext> REFERENCE = ContextReference.create(PythonLanguage.class);

    public static PythonContext get(Node node) {
        return REFERENCE.get(node);
    }

    public ThreadGroup getThreadGroup() {
        return threadGroup;
    }

    @TruffleBoundary(allowInlining = true)
    public long getPythonThreadStackSize() {
        return pythonThreadStackSize.get();
    }

    public long getAndSetPythonsThreadStackSize(long value) {
        return pythonThreadStackSize.getAndSet(value);
    }

    public long getNextObjectId() {
        return idUtils.getNextObjectId();
    }

    public long getNextObjectId(Object object) {
        return idUtils.getNextObjectId(object);
    }

    public long getNextStringId(TruffleString string) {
        return idUtils.getNextStringId(string);
    }

    public <T> T getOption(OptionKey<T> key) {
        assert !PythonOptions.detailedAssertionsEnabled() || !PythonOptions.isEngineOption(key) : "Querying engine option via context.";
        if (CompilerDirectives.inInterpreter()) {
            return getEnv().getOptions().get(key);
        } else {
            return PythonOptions.getOptionUnrolling(this.optionValues, PythonOptions.getOptionKeys(), key);
        }
    }

    public PythonLock newReentrantLock() {
        return hasNativeThreadAffinity() ? new NativeThreadAffinity.Lock(true) : new PlatformLock(false);
    }

    public PythonLock getImportLock() {
        return importLock;
    }

    public PFunction importFunc() {
        return getImportFunc();
    }

    public PosixSupport getPosixSupport() {
        return posixSupport;
    }

    public boolean isNativeAccessAllowed() {
        return nativeAccessAllowed;
    }

    public NativeZlibSupport getNativeZlibSupport() {
        return nativeZlib;
    }

    public NativeBz2Support getNativeBz2Support() {
        return nativeBz2lib;
    }

    public NativeLZMASupport getNativeLZMASupport() {
        return nativeLZMA;
    }

    public TruffleLanguage.Env getEnv() {
        return env;
    }

    public void setEnv(TruffleLanguage.Env newEnv) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        env = newEnv;
        in = env.in();
        out = env.out();
        err = env.err();
        nativeAccessAllowed = newEnv.isNativeAccessAllowed() && !PythonOS.isUnsupported() && NativeAccessSupport.isAvailable();
        optionValues = PythonOptions.createOptionValuesStorage(newEnv);
        if (getLanguage().getEngineOption(PythonOptions.PosixModuleBackend).equalsUncached(PythonOptions.T_ELIDE, TS_ENCODING)) {
            // Bind the live embedder only after restoring the image. No host or native handles
            // may be captured in a preinitialized context.
            initializePosixSupport();
        } else {
            posixSupport.setEnv(env);
        }
    }

    /**
     * Just for testing
     */
    public void setOut(OutputStream out) {
        this.out = out;
    }

    /**
     * Just for testing
     */
    public void setErr(OutputStream err) {
        this.err = err;
    }

    public PythonModule getMainModule() {
        return mainModule;
    }

    public Python3Core getCore() {
        return this;
    }

    public InputStream getStandardIn() {
        return in;
    }

    public OutputStream getStandardErr() {
        return err;
    }

    public OutputStream getStandardOut() {
        return out;
    }

    public PFrame.Reference peekTopFrameInfo(PythonLanguage lang) {
        return getThreadState(lang).topframeref;
    }

    @TruffleBoundary
    public boolean reprEnter(Object item) {
        return getThreadState(getLanguage()).reprEnter(item);
    }

    @TruffleBoundary
    public void reprLeave(Object item) {
        getThreadState(getLanguage()).reprLeave(item);
    }

    public long getPerfCounterStart() {
        return perfCounterStart;
    }

    @TruffleBoundary
    public TruffleString getNextInteractiveSourceFilename(TruffleString filename) {
        String name = filename.toJavaStringUncached();
        long count = interactiveSourceCount++;
        if (name.length() >= 2 && name.charAt(0) == '<' && name.charAt(name.length() - 1) == '>') {
            name = name.substring(0, name.length() - 1) + "-" + count + ">";
        } else {
            name = name + "-" + count;
        }
        return toTruffleStringUncached(name);
    }

    /**
     * Get a SecureRandom instance using a non-blocking source.
     */
    public SecureRandom getSecureRandom() {
        assert !env.isPreInitialization();
        if (secureRandom == null) {
            if (CompilerDirectives.inCompiledCode() && CompilerDirectives.isPartialEvaluationConstant(this)) {
                CompilerDirectives.transferToInterpreterAndInvalidate();
            }
            secureRandom = createSecureRandom();
        }
        return secureRandom;
    }

    @TruffleBoundary
    private static SecureRandom createSecureRandom() {
        /*
         * Be careful with what we initialize here. Doing stuff likes Security.getAlgorithms may
         * eagerly initialize bouncycastle and bloat the heap. Run the heap:post-startup
         * benchmark when making changes.
         */
        try {
            return SecureRandom.getInstance("NATIVEPRNGNONBLOCKING");
        } catch (NoSuchAlgorithmException e) {
            return new SecureRandom();
        }
    }

    public void fillInitializationEntropyBytes(byte[] bytes) {
        getInitializationEntropySource().nextBytes(bytes);
    }

    @TruffleBoundary
    private InitializationEntropySource getInitializationEntropySource() {
        assert !env.isPreInitialization();
        if (initializationEntropySource == null) {
            initializationEntropySource = createInitializationEntropySource(getOption(PythonOptions.InitializationEntropySource));
        }
        return initializationEntropySource;
    }

    private InitializationEntropySource createInitializationEntropySource(String spec) {
        if ("default".equals(spec)) {
            return new DefaultInitializationEntropySource(getSecureRandom());
        }
        if (spec.startsWith("device:")) {
            String path = spec.substring("device:".length());
            if (path.isEmpty()) {
                throw new IllegalArgumentException("python.InitializationEntropySource device path must not be empty");
            }
            return new DeviceInitializationEntropySource(env, path);
        }
        if (spec.startsWith("fixed:")) {
            String seed = spec.substring("fixed:".length());
            if (seed.isEmpty()) {
                throw new IllegalArgumentException("python.InitializationEntropySource fixed seed must not be empty");
            }
            try {
                return new FixedInitializationEntropySource(Long.decode(seed));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("python.InitializationEntropySource fixed seed must be a decimal or hexadecimal long", e);
            }
        }
        throw new IllegalArgumentException("python.InitializationEntropySource must be 'default', 'device:<path>', or 'fixed:<seed>'");
    }

    public void setCurrentLocale(PythonLocale locale) {
        CompilerAsserts.neverPartOfCompilation();
        if (getOption(PythonOptions.RunViaLauncher)) {
            locale.setAsJavaDefault();
        }
        currentLocale = locale;
    }

    public PythonLocale getCurrentLocale() {
        return currentLocale;
    }

    public ZoneId getCurrentZoneId() {
        return currentZoneId;
    }

    public void setCurrentZoneId(ZoneId currentZoneId) {
        this.currentZoneId = currentZoneId;
    }

    /**
     * Return the current time zone, which can be changed by {@code time.tzset()}.
     */
    @TruffleBoundary
    public TimeZone getGlobalTimeZone() {
        return TimeZone.getTimeZone(currentZoneId);
    }

    public boolean isInitialized() {
        return isInitialized;
    }

    public void initialize() {
        try {
            acquireGil();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        try {
            mainThread = new WeakReference<>(Thread.currentThread());
            initializePosixSupport();
            initialize(this);
            setupRuntimeInformation(false);
            postInitialize(env);
            if (!env.isPreInitialization()) {
                importSiteIfForced();
            } else {
                if (posixSupport instanceof PreInitPosixSupport) {
                    ((PreInitPosixSupport) posixSupport).checkLeakingResources();
                }
                if (Boolean.getBoolean(PRE_INITIALIZE_PARSER_PROPERTY)) {
                    preInitializeParser();
                }
            }
        } finally {
            if (env.isPreInitialization()) {
                mainThread = null;
            }
            releaseGil();
        }

    }

    public DecimalModuleState getDecimalModuleState() {
        return decimalModuleState;
    }

    public void setDecimalModuleState(DecimalModuleState state) {
        CompilerDirectives.transferToInterpreterAndInvalidate();
        decimalModuleState = state;
    }

    public void resetPerfCounter() {
        ClockBinding binding = INITIAL_CLOCK.get();
        if (binding != null && binding.owner == null) {
            binding.owner = this;
            clock = binding.clock;
            randomSeeds = binding.randomSeeds;
        } else {
            clock = null;
            randomSeeds = null;
        }
        perfCounterStart = monotonicNanos();
    }

    public void patch(Env newEnv) {
        try {
            acquireGil();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        try {
            mainThread = new WeakReference<>(Thread.currentThread());
            setEnv(newEnv);
            setupRuntimeInformation(true);
            if (PythonImageBuildOptions.PRE_INIT_BUILTINS) {
                patchPostInitialize(newEnv);
            } else {
                postInitialize(newEnv);
            }
            importSiteIfForced();
        } finally {
            releaseGil();
        }

    }

    /**
     * Image build time system property that enables {@link #preInitializeParser()}. It is a system
     * property, not a language option, because language options set for the image build do not
     * reach the pre-initialized context. Off by default.
     */
    private static final String PRE_INITIALIZE_PARSER_PROPERTY = "polyglot.image-build-time.python.PreInitializeParser";

    /**
     * Parses a trivial internal source during context pre-initialization, so that the parser, the
     * compiler and the specializations they use are initialized when the image is built rather than
     * on the first parse at run time. Loading frozen modules during pre-initialization does not
     * reach these paths. A failure is not fatal: the first parse at run time then initializes them.
     */
    private void preInitializeParser() {
        try {
            Source source = Source.newBuilder(PythonLanguage.ID, "pass\n", "<preinit-parser>").mimeType(PythonLanguage.MIME_TYPE).internal(true).cached(false).build();
            env.parseInternal(source);
            LOGGER.fine("Pre-initialized the parser");
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "Parser pre-initialization failed", e);
        }
    }

    private void importSiteIfForced() {
        try {
            if (getOption(PythonOptions.ForceImportSite)) {
                AbstractImportNode.importModule(T_SITE);
            }
            if (!getOption(PythonOptions.WarnOptions).isEmpty() || SysModuleBuiltins.hasWarnOptions(getSysModule())) {
                // we must force an import of the warnings module here if warnings were passed
                AbstractImportNode.importModule(T_WARNINGS);
            }
            if (getOption(PythonOptions.InputFilePath).isEmpty()) {
                // When InputFilePath is set, this is handled by __graalpython__.run_path
                addSysPath0();
            }
        } catch (PException e) {
            flushStdFiles();
            throw e;
        }
    }

    public void addSysPath0() {
        if (!Boolean.TRUE.equals(getOption(PythonOptions.SafePathFlag))) {
            TruffleString path0 = computeSysPath0();
            sysPath0 = path0;
            if (path0 != null) {
                PythonModule sys = getSysModule();
                Object path = sys.getAttribute(T_PATH);
                PyObjectCallMethodObjArgs.executeUncached(path, T_INSERT, 0, path0);
            }
        } else {
            sysPath0 = null;
        }
    }

    // Equivalent of pathconfig.c:_PyPathConfig_ComputeSysPath0
    private TruffleString computeSysPath0() {
        String[] args = env.getApplicationArguments();
        if (args.length == 0) {
            return null;
        }
        String argv0 = args[0];
        if (argv0.isEmpty()) {
            return T_EMPTY_STRING;
        } else if (argv0.equals("-m")) {
            try {
                return toTruffleStringUncached(env.getCurrentWorkingDirectory().getPath());
            } catch (SecurityException e) {
                return null;
            }
        } else if (!argv0.equals("-c")) {
            TruffleFile scriptFile = env.getPublicTruffleFile(argv0);
            TruffleFile parent;
            try {
                parent = scriptFile.getCanonicalFile().getParent();
            } catch (SecurityException | IOException e) {
                parent = scriptFile.getParent();
            }
            if (parent != null) {
                return toTruffleStringUncached(parent.getPath());
            }
        }
        return T_EMPTY_STRING;
    }

    /**
     * During pre-initialization, we're also loading code from the Python standard library. Since
     * some of those modules may be packages, they will have their __path__ attribute set to the
     * absolute path of the package on the build system. We use this function to patch the paths
     * during build time and after starting up from a pre-initialized context so they point to the
     * run-time package paths.
     */
    private void patchPackagePaths(TruffleString from, TruffleString to) {
        HashingStorage modulesStorage = getSysModules().getDictStorage();
        HashingStorageIterator it = HashingStorageGetIterator.executeUncached(modulesStorage);
        while (HashingStorageIteratorNext.executeUncached(modulesStorage, it)) {
            Object v = HashingStorageIteratorValue.executeUncached(modulesStorage, it);
            if (v instanceof PythonModule) {
                // Update module.__path__
                Object path = ((PythonModule) v).getAttribute(SpecialAttributeNames.T___PATH__);
                if (path instanceof PList) {
                    Object[] paths = SequenceStorageNodes.CopyInternalArrayNode.executeUncached(((PList) path).getSequenceStorage());
                    for (int i = 0; i < paths.length; i++) {
                        Object pathElement = paths[i];
                        try {
                            TruffleString strPath = CastToTruffleStringNode.executeUncached(pathElement);
                            if (strPath.regionEqualsUncached(0, from, 0, from.codePointLengthUncached(TS_ENCODING), TS_ENCODING)) {
                                paths[i] = StringReplaceNode.getUncached().execute(strPath, from, to, -1);
                            }
                        } catch (CannotCastException e) {
                            // ignore
                        }
                    }
                    ((PythonModule) v).setAttribute(SpecialAttributeNames.T___PATH__, PFactory.createList(PythonLanguage.get(null), paths));
                }

                // Update module.__file__
                Object file = ((PythonModule) v).getAttribute(T___FILE__);
                if (file instanceof PString) {
                    file = ((PString) file).getValueUncached();
                }
                if (file instanceof TruffleString) {
                    TruffleString strFile = (TruffleString) file;
                    ((PythonModule) v).setAttribute(T___FILE__, StringReplaceNode.getUncached().execute(strFile, from, to, -1));
                }
                if (isJavaString(file)) {
                    TruffleString strFile = toTruffleStringUncached((String) file);
                    ((PythonModule) v).setAttribute(T___FILE__, StringReplaceNode.getUncached().execute(strFile, from, to, -1));
                }
            }
        }
    }

    /**
     * Repair frozen stdlib packages whose {@code __path__} was sealed to an empty list during
     * pre-initialization (the pre-init context is built without a stdlib home, so frozen packages
     * such as {@code encodings} get {@code __path__ == []} and their non-frozen submodules cannot
     * be found at run time). {@link #patchPackagePaths} only rewrites placeholder path *strings*, so
     * it cannot repair an empty list; this points each such package's {@code __path__} at its
     * directory under the run-time stdlib home. Runs on the patch (pre-initialized) path only.
     */
    @TruffleBoundary
    private void repairFrozenPackagePaths() {
        TruffleString stdlibHome = getStdlibHome();
        if (stdlibHome.isEmpty()) {
            return;
        }
        TruffleFile stdlibDir = env.getPublicTruffleFile(stdlibHome.toJavaStringUncached());
        PythonLanguage lang = PythonLanguage.get(null);
        HashingStorage modulesStorage = getSysModules().getDictStorage();
        HashingStorageIterator it = HashingStorageGetIterator.executeUncached(modulesStorage);
        while (HashingStorageIteratorNext.executeUncached(modulesStorage, it)) {
            Object v = HashingStorageIteratorValue.executeUncached(modulesStorage, it);
            if (!(v instanceof PythonModule module)) {
                continue;
            }
            Object path = module.getAttribute(SpecialAttributeNames.T___PATH__);
            if (!(path instanceof PList plist)) {
                continue;
            }
            // Only repair a sealed (empty) __path__; a populated list is already correct.
            if (SequenceStorageNodes.CopyInternalArrayNode.executeUncached(plist.getSequenceStorage()).length != 0) {
                continue;
            }
            Object key = HashingStorageIteratorKey.executeUncached(modulesStorage, it);
            TruffleString name;
            try {
                name = CastToTruffleStringNode.executeUncached(key);
            } catch (CannotCastException e) {
                continue;
            }
            TruffleFile pkgDir = stdlibDir;
            for (String segment : name.toJavaStringUncached().split("\\.")) {
                pkgDir = pkgDir.resolve(segment);
            }
            try {
                if (!pkgDir.isDirectory()) {
                    continue;
                }
            } catch (SecurityException e) {
                // The embedder may deny access to this package. Leave its path sealed.
                continue;
            }
            TruffleString pkgPath = toTruffleStringUncached(pkgDir.getPath());
            module.setAttribute(SpecialAttributeNames.T___PATH__, PFactory.createList(lang, new Object[]{pkgPath}));
        }
    }

    private void initializeLocale() {
        setCurrentLocale(PythonLocale.initializeFromContext(this));
    }

    private void setupRuntimeInformation(boolean isPatching) {
        if (isPatching) {
            patchRuntimeInformation();
            return;
        }
        initializeLocale();
        currentZoneId = env.getTimeZone();
        setIntMaxStrDigits(getOption(PythonOptions.IntMaxStrDigits));
        if (!PythonImageBuildOptions.WITHOUT_COMPRESSION_LIBRARIES) {
            nativeZlib = NativeZlibSupport.createNative(this, "");
            nativeBz2lib = NativeBz2Support.createNative(this, "");
            nativeLZMA = NativeLZMASupport.createNative(this, "");
        }

        mainModule = PFactory.createPythonModule(T___MAIN__);
        mainModule.setAttribute(T___BUILTINS__, getBuiltins());
        mainModule.setAttribute(T___ANNOTATIONS__, PFactory.createDict(getLanguage()));
        SetDictNode.executeUncached(mainModule, PFactory.createDictFixedStorage(getLanguage(), mainModule));
        getSysModules().setItem(T___MAIN__, mainModule);

        if (env.isPreInitialization()) {
            patchPackagePaths(getStdlibHome(), T_STD_LIB_PLACEHOLDER);
        }

        isInitialized = true;
    }

    /**
     * Runtime information of a pre-initialized context that was captured at image build time and
     * must be taken from the run-time environment instead. The native compression supports are
     * created without native access during pre-initialization (their native functions are
     * {@code null}), so unless they are re-created here, {@code bz2}, {@code zlib} and {@code lzma}
     * fail with a {@link NullPointerException} in native standalones.
     */
    private void patchRuntimeInformation() {
        initializeLocale();
        currentZoneId = env.getTimeZone();
        setIntMaxStrDigits(getOption(PythonOptions.IntMaxStrDigits));
        if (!PythonImageBuildOptions.WITHOUT_COMPRESSION_LIBRARIES) {
            nativeZlib = NativeZlibSupport.createNative(this, "");
            nativeBz2lib = NativeBz2Support.createNative(this, "");
            nativeLZMA = NativeLZMASupport.createNative(this, "");
        }
        patchPackagePaths(T_STD_LIB_PLACEHOLDER, getStdlibHome());
        repairFrozenPackagePaths();
        cachedCoreModulesHome = null;
        cachedStdlibStat = null;
        cachedCoreModulesStat = null;
        isInitialized = true;
    }

    public byte[] createHashSecret() {
        assert !env.isPreInitialization();
        byte[] hashSecret = new byte[24];
        Optional<Integer> hashSeed = getOption(PythonOptions.HashSeed);
        if (hashSeed.isPresent()) {
            int hashSeedValue = hashSeed.get();
            // 0 disables the option, leaving the secret at 0
            if (hashSeedValue != 0) {
                // Generate the whole secret from the seed number the same way as CPython
                // Taken from bootstrap_hash.c:lcg_urandom
                // hashSeedValue was parsed as unsigned integer
                int x = hashSeedValue;
                for (int i = 0; i < hashSecret.length; i++) {
                    x *= 214013;
                    x += 2531011;
                    /* modulo 2 ^ (8 * sizeof(int)) */
                    hashSecret[i] = (byte) ((x >>> 16) & 0xff);
                }
            }
        } else {
            // Generate random seed
            fillInitializationEntropyBytes(hashSecret);
        }
        return hashSecret;
    }

    private interface InitializationEntropySource {
        void nextBytes(byte[] bytes);
    }

    private static final class DefaultInitializationEntropySource implements InitializationEntropySource {
        private final SecureRandom secureRandom;

        DefaultInitializationEntropySource(SecureRandom secureRandom) {
            this.secureRandom = secureRandom;
        }

        @Override
        public synchronized void nextBytes(byte[] bytes) {
            secureRandom.nextBytes(bytes);
        }
    }

    private static final class DeviceInitializationEntropySource implements InitializationEntropySource {
        private final InputStream inputStream;

        DeviceInitializationEntropySource(TruffleLanguage.Env env, String path) {
            try {
                inputStream = env.getPublicTruffleFile(path).newInputStream();
            } catch (IOException | SecurityException | UnsupportedOperationException e) {
                throw new IllegalArgumentException("failed to open initialization entropy device: " + path, e);
            }
        }

        @Override
        public synchronized void nextBytes(byte[] bytes) {
            int offset = 0;
            try {
                while (offset < bytes.length) {
                    int read = inputStream.read(bytes, offset, bytes.length - offset);
                    if (read < 0) {
                        throw new ProviderException("initialization entropy device exhausted");
                    }
                    offset += read;
                }
            } catch (IOException e) {
                throw new ProviderException("failed to read initialization entropy device", e);
            }
        }
    }

    private static final class FixedInitializationEntropySource implements InitializationEntropySource {
        private final Random random;

        FixedInitializationEntropySource(long seed) {
            this.random = new Random(seed);
        }

        @Override
        public synchronized void nextBytes(byte[] bytes) {
            random.nextBytes(bytes);
        }
    }

    public void applyModuleOptions() {
        assert !isInitialized : "cannot apply module options after initialization";
        TruffleString sha3Backend = getLanguage().getEngineOption(PythonOptions.Sha3ModuleBackend);
        TruffleString.EqualNode eqNode = TruffleString.EqualNode.getUncached();
        if (!eqNode.execute(T_JAVA, sha3Backend, TS_ENCODING)) {
            removeBuiltinModule(T_SHA3);
        }
        TruffleString pyexpatBackend = getLanguage().getEngineOption(PythonOptions.PyExpatModuleBackend);
        if (!eqNode.execute(T_JAVA, pyexpatBackend, TS_ENCODING)) {
            removeBuiltinModule(T_PYEXPAT);
        }
    }

    private PosixSupport initializeElidePosixSupport(TruffleString option) {
        if (env.isPreInitialization()) {
            return new PreInitPosixSupport(env, null, new EmulatedPosixSupport(this));
        }
        PosixBinding binding = INITIAL_BACKEND.get();
        if (binding == null || binding.owner != null) {
            throw new IllegalStateException("python.PosixModuleBackend=elide requires ElidePosixSupport.createContext or ElidePosixBackend.createContext");
        }
        if (binding.host == null) {
            // The descriptor-only adapter from revision 4 explicitly opts into native delegation.
            if (PythonImageBuildOptions.WITHOUT_NATIVE_POSIX || !NativeAccessSupport.isAvailable()) {
                throw new IllegalStateException("The descriptor adapter requires native POSIX support");
            }
            binding.owner = this;
            return new NativePosixSupport(this, option, binding.descriptorAdapter);
        }
        ElidePosixSupport host = binding.host;
        ElidePosixSupport.Access access = new ElidePosixSupport.Access(env.isNativeAccessAllowed(), env.isFileIOAllowed(), env.isSocketIOAllowed(), env.isCreateProcessAllowed());
        if (!host.acceptsAccess(access)) {
            throw new IllegalStateException("The supplied POSIX implementation does not accept the context's access policy");
        }
        boolean virtual = host.useVirtualThreads();
        ThreadFactory factory = env.isNativeAccessAllowed() ? host.nativeThreadFactory() : null;
        if (virtual && (getCApiState() == CApiState.INITIALIZED || getCApiState() == CApiState.INITIALIZING)) {
            throw new IllegalStateException("Python virtual threads cannot be enabled with an active native C API");
        }
        binding.owner = this;
        binding.closePending = false;
        hostPosix = host;
        if (factory != null) {
            // Binding runs before the context is published, also when restoring a preinitialized
            // context. Preserve ownership if the initialization thread already holds the GIL.
            CompilerDirectives.transferToInterpreterAndInvalidate();
            NativeThreadAffinity.Lock lock = new NativeThreadAffinity.Lock(false);
            if (globalInterpreterLock.isHeldByCurrentThread()) {
                lock.lock();
                globalInterpreterLock.unlock();
            }
            globalInterpreterLock = lock;
            nativeThreadFactory = factory;
            importLock = newReentrantLock();
        }
        if (virtual) {
            virtualPythonThreads = Collections.synchronizedSet(new HashSet<>());
        }
        host.setEnv(env);
        return host;
    }

    private void initializePosixSupport() {
        TruffleString option = getLanguage().getEngineOption(PythonOptions.PosixModuleBackend);
        PosixSupport result;
        // The resources field will be removed once all posix builtins go through PosixSupport
        TruffleString.EqualNode eqNode = TruffleString.EqualNode.getUncached();
        boolean selectedJavaBackend = eqNode.execute(T_JAVA, option, TS_ENCODING);
        boolean selectedElideBackend = eqNode.execute(PythonOptions.T_ELIDE, option, TS_ENCODING);
        boolean selectedNativeBackend = eqNode.execute(T_NATIVE, option, TS_ENCODING);
        if (selectedElideBackend) {
            result = initializeElidePosixSupport(option);
        } else if (selectedJavaBackend) {
            result = new EmulatedPosixSupport(this);
        } else if (selectedNativeBackend && PythonImageBuildOptions.WITHOUT_NATIVE_POSIX) {
            writeWarning("Native Posix backend selected, but it was excluded from the runtime, " +
                            "switching to Java backend.");
            result = new EmulatedPosixSupport(this);
        } else if (selectedNativeBackend && !NativeAccessSupport.isAvailable()) {
            writeWarning("Native Posix backend selected, but native access downcalls are not available in this runtime, " +
                            "switching to Java backend.");
            result = new EmulatedPosixSupport(this);
        } else if (selectedNativeBackend) {
            if (env.isPreInitialization()) {
                EmulatedPosixSupport emulatedPosixSupport = new EmulatedPosixSupport(this);
                NativePosixSupport nativePosixSupport = new NativePosixSupport(this, option);
                result = new PreInitPosixSupport(env, nativePosixSupport, emulatedPosixSupport);
            } else if (TruffleOptions.AOT) {
                // We always use a PreInitPosixSupport on SVM to keep the type of the posixSupport
                // field consistent for both pre-initialized and not-pre-initialized contexts so
                // that host inlining and PE see only one type, and also to avoid polymorphism when
                // calling library methods.
                NativePosixSupport nativePosixSupport = new NativePosixSupport(this, option);
                result = new PreInitPosixSupport(env, nativePosixSupport, null);
            } else {
                if (!getOption(PythonOptions.RunViaLauncher)) {
                    writeWarning("Native Posix backend is not fully supported when embedding. For example, standard I/O always uses file " +
                                    "descriptors 0, 1 and 2 regardless of stream redirection specified in Truffle environment");
                }
                result = new NativePosixSupport(this, option);
            }
        } else {
            throw new IllegalStateException(String.format("Wrong value for the PosixModuleBackend option: '%s'", option));
        }
        if (LoggingPosixSupport.isEnabled()) {
            posixSupport = new LoggingPosixSupport(result);
        } else {
            posixSupport = result;
        }
    }

    private TruffleString langHome, sysPrefix, basePrefix, coreHome, capiHome, stdLibHome;

    public void initializeHomeAndPrefixPaths(Env newEnv, String languageHome) {
        if (env.isPreInitialization()) {
            // at buildtime we do not need these paths to be valid, since all boot files are frozen
            basePrefix = sysPrefix = langHome = coreHome = stdLibHome = capiHome = T_DOT;
            return;
        }

        String pythonHome = newEnv.getOptions().get(PythonOptions.PythonHome);
        if (pythonHome.isEmpty()) {
            try {
                pythonHome = newEnv.getEnvironment().get("GRAAL_PYTHONHOME");
            } catch (SecurityException e) {
            }
        }

        final TruffleFile home;
        if (languageHome != null && pythonHome == null) {
            home = newEnv.getInternalTruffleFile(languageHome);
        } else if (pythonHome != null) {
            boolean envHomeIsDirectory = false;
            TruffleFile envHomeFile = null;
            try {
                envHomeFile = newEnv.getInternalTruffleFile(pythonHome);
                envHomeIsDirectory = envHomeFile.isDirectory();
            } catch (SecurityException e) {
            }
            home = envHomeIsDirectory ? envHomeFile : null;
        } else {
            home = null;
        }

        Supplier<?>[] homeCandidates = new Supplier<?>[]{
                        () -> home,
                        () -> {
                            try {
                                TruffleFile internalResource = newEnv.getInternalResource("python-home");
                                if (internalResource == null) {
                                    PythonLanguage.getLogger(Python3Core.class).fine("Couldn't load python internal resources");
                                    return null;
                                }
                                return internalResource.getAbsoluteFile();
                            } catch (IOException e) {
                                PythonLanguage.getLogger(Python3Core.class).log(Level.INFO, "Internal resources loading error", e);
                            }
                            return null;
                        }
        };
        for (Supplier<?> homeCandidateSupplier : homeCandidates) {
            sysPrefix = newEnv.getOptions().get(PythonOptions.SysPrefix);
            basePrefix = newEnv.getOptions().get(PythonOptions.SysBasePrefix);
            coreHome = newEnv.getOptions().get(PythonOptions.CoreHome);
            stdLibHome = newEnv.getOptions().get(PythonOptions.StdLibHome);
            capiHome = newEnv.getOptions().get(PythonOptions.CAPI);
            final TruffleFile homeCandidate = (TruffleFile) homeCandidateSupplier.get();
            if (homeCandidate == null) {
                continue;
            }
            boolean homeSeemsValid = !coreHome.isEmpty() && !stdLibHome.isEmpty();

            Python3Core.writeInfo(() -> MessageFormat.format("Initial locations:" +
                            "\n\tLanguage home: {0}" +
                            "\n\tSysPrefix: {1}" +
                            "\n\tBaseSysPrefix: {2}" +
                            "\n\tCoreHome: {3}" +
                            "\n\tStdLibHome: {4}" +
                            "\n\tCAPI: {5}" +
                            "\n\tHome candidate: {6}", languageHome, sysPrefix, basePrefix, coreHome, stdLibHome, capiHome, homeCandidate.toString()));

            langHome = toTruffleStringUncached(homeCandidate.toString());
            TruffleString prefix = toTruffleStringUncached(homeCandidate.getAbsoluteFile().getPath());
            if (sysPrefix.isEmpty()) {
                sysPrefix = prefix;
            }

            if (basePrefix.isEmpty()) {
                basePrefix = prefix;
            }

            if (coreHome.isEmpty()) {
                try {
                    outer: for (TruffleFile f : homeCandidate.list()) {
                        if (f.getName().equals("lib-graalpython") && f.isDirectory()) {
                            coreHome = toTruffleStringUncached(f.getPath());
                            homeSeemsValid = true;
                            break;
                        } else if (f.getName().equals("lib") && f.isDirectory()) {
                            for (TruffleFile f2 : f.list()) {
                                if (f2.getName().equals("graalpy" + PythonLanguage.GRAALVM_MAJOR + "." + PythonLanguage.GRAALVM_MINOR) && f.isDirectory()) {
                                    coreHome = toTruffleStringUncached(f2.getPath());
                                    homeSeemsValid = true;
                                    break outer;
                                }
                            }
                        }
                    }
                } catch (SecurityException | IOException e) {
                }
            }

            if (stdLibHome.isEmpty()) {
                // try stdlib layouts per sysconfig or our sources
                try {
                    outer: for (TruffleFile f : homeCandidate.list()) {
                        if (getPythonOS() == PLATFORM_WIN32 && (f.getName().equals("Lib") || f.getName().equals("lib")) && f.isDirectory()) {
                            // nt stdlib layout
                            stdLibHome = toTruffleStringUncached(f.getPath());
                        } else if (f.getName().equals("lib") && f.isDirectory()) {
                            // posix stdlib layout
                            for (TruffleFile f2 : f.list()) {
                                if (f2.getName().equals("python" + PythonLanguage.MAJOR + "." + PythonLanguage.MINOR) && f.isDirectory()) {
                                    stdLibHome = toTruffleStringUncached(f2.getPath());
                                    homeSeemsValid = true;
                                    break outer;
                                }
                            }
                        } else if (f.getName().equals("lib-python") && f.isDirectory()) {
                            // source stdlib layout
                            for (TruffleFile f2 : f.list()) {
                                if (f2.getName().equals("3") && f.isDirectory()) {
                                    stdLibHome = toTruffleStringUncached(f2.getPath());
                                    homeSeemsValid = true;
                                    break outer;
                                }
                            }
                        }
                    }
                } catch (SecurityException | IOException e) {
                }
            }

            if (capiHome.isEmpty()) {
                capiHome = coreHome;
            }

            if (homeSeemsValid) {
                break;
            }
        }

        Python3Core.writeInfo(() -> MessageFormat.format("Updated locations:" +
                        "\n\tLanguage home: {0}" +
                        "\n\tSysPrefix: {1}" +
                        "\n\tBaseSysPrefix: {2}" +
                        "\n\tCoreHome: {3}" +
                        "\n\tStdLibHome: {4}" +
                        "\n\tExecutable: {5}" +
                        "\n\tCAPI: {6}", langHome, sysPrefix, basePrefix, coreHome, stdLibHome, newEnv.getOptions().get(PythonOptions.Executable), capiHome));
    }

    @TruffleBoundary
    public TruffleString getLanguageHome() {
        if (langHome == null || langHome.isEmpty()) {
            langHome = T_PREFIX;
        }
        return langHome;
    }

    @TruffleBoundary
    public TruffleString getSysPrefix() {
        if (sysPrefix.isEmpty()) {
            writeWarning(J_NO_PREFIX_WARNING);
            sysPrefix = T_PREFIX;
        }
        return sysPrefix;
    }

    @TruffleBoundary
    public TruffleString getSysBasePrefix() {
        if (basePrefix.isEmpty()) {
            basePrefix = getLanguageHome();
        }
        return basePrefix;
    }

    @TruffleBoundary
    public TruffleString getCoreHome() {
        if (coreHome.isEmpty()) {
            writeWarning(J_NO_CORE_WARNING);
            coreHome = T_LIB_GRAALPYTHON;
        }
        return coreHome;
    }

    private transient TruffleString cachedCoreModulesHome;
    private transient long[] cachedStdlibStat;
    private transient long[] cachedCoreModulesStat;

    @TruffleBoundary
    public long[] statHomeDirCached(int dirFd, Object posixPath, TruffleString originalPath) throws PosixSupport.PosixException {
        if (!env.isPreInitialization() && !stdLibHome.isEmpty()) {
            if (originalPath == stdLibHome || originalPath.equalsUncached(stdLibHome, TS_ENCODING)) {
                long[] stat = cachedStdlibStat;
                if (stat == null) {
                    stat = getPosixSupport().fstatat(dirFd, posixPath, true);
                    cachedStdlibStat = stat;
                }
                return stat;
            }
        }
        if (!env.isPreInitialization() && !coreHome.isEmpty()) {
            TruffleString modulesHome = cachedCoreModulesHome;
            if (modulesHome == null) {
                modulesHome = toTruffleStringUncached(coreHome + env.getFileNameSeparator() + "modules");
                cachedCoreModulesHome = modulesHome;
            }
            if (originalPath == modulesHome || originalPath.equalsUncached(modulesHome, TS_ENCODING)) {
                long[] stat = cachedCoreModulesStat;
                if (stat == null) {
                    stat = getPosixSupport().fstatat(dirFd, posixPath, true);
                    cachedCoreModulesStat = stat;
                }
                return stat;
            }
        }
        return getPosixSupport().fstatat(dirFd, posixPath, true);
    }

    @TruffleBoundary
    public TruffleString getStdlibHome() {
        if (stdLibHome.isEmpty()) {
            writeWarning(J_NO_STDLIB);
            stdLibHome = T_LIB_PYTHON_3;
        }
        return stdLibHome;
    }

    @TruffleBoundary
    public TruffleString getCoreHomeOrFail() {
        if (coreHome.isEmpty()) {
            throw new RuntimeException(J_NO_CORE_FATAL);
        }
        return coreHome;
    }

    @TruffleBoundary
    public TruffleString getCAPIHome() {
        if (capiHome.isEmpty()) {
            writeWarning(J_NO_CAPI);
            return coreHome;
        }
        return capiHome;
    }

    private static void writeWarning(String warning) {
        LOGGER.warning(warning);
    }

    @TruffleBoundary
    public void registerAtexitHook(ShutdownHook shutdownHook) {
        shutdownHooks.add(shutdownHook);
    }

    @TruffleBoundary
    public void registerAtexitHook(Object callable, Object[] arguments, PKeyword[] keywords, RootNode rootNode) {
        atExitHooks.add(new AtExitHook(callable, arguments, keywords, rootNode));
    }

    @TruffleBoundary
    public void unregisterAtexitHook(Object callable) {
        atExitHooks.removeIf(hook -> hook.callable == callable);
    }

    @TruffleBoundary
    public void clearAtexitHooks() {
        atExitHooks.clear();
    }

    @TruffleBoundary
    public Object[] getAuditHooks() {
        return auditHooks.toArray(PythonUtils.EMPTY_OBJECT_ARRAY);
    }

    @TruffleBoundary
    public void addAuditHook(Object hook) {
        auditHooks.add(hook);
    }

    public void registerCApiHook(Runnable hook) {
        if (getCApiState() == CApiState.INITIALIZED) {
            hook.run();
        } else {
            capiHooks.add(hook);
        }
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    @SuppressWarnings("try")
    public void finalizeContext() {
        boolean cancelling = env.getContext().isCancelling();
        boolean stdioFlushFailed = false;
        try (GilNode.UncachedAcquire gil = GilNode.uncachedAcquire()) {
            try {
                if (!cancelling) {
                    // this uses the threading module and runs python code to join the threads
                    shutdownThreads();
                    // run any user code that's registered to shut down now
                    runShutdownHooks();
                    flushOpenWriters();
                }
            } finally {
                if (hostPosix != null) {
                    SignalModuleBuiltins.detachHostSignals(this);
                }
                handler.shutdown();
            }
            finalizing = true;
            // Flushing may execute arbitrary guest code, including C extension code. Do it before
            // finalizeCApi tears down native wrappers and other C API state.
            stdioFlushFailed = flushStdFiles();
            if (getOption(PythonOptions.HoldCollectorActions) || getOption(PythonOptions.NoAsyncActions)) {
                sharedFinalizer.releaseHeldResources();
            }
            if (cApiContext != null) {
                cApiContext.finalizeCApi(cancelling);
            }
            // interrupt and join or kill python threads
            joinPythonThreads();
            freeContextMemory();
            // destroy thread state data, if anything is still running, it will crash now
            disposeThreadStates();
            /*
             * Closing NativeContext must be the last operation because it may unload native libraries
             * with their global state. If any code still has the address to some variable and writes
             * to it, this can cause severe memory corruptions. E.g. the address of `tstate_current` is
             * stored in `PythonThreadState.nativeThreadLocalVarPointer` and will be nulled on disposal.
             */
            if (nativeContext != null) {
                nativeContext.close();
            }
        }
        // interrupt and join or kill system threads
        joinSystemThreads();
        mainThread = null;
        if (stdioFlushFailed) {
            throw new PythonExitException(null, 120);
        }
    }

    private static final int MAX_PENDING_WRITERS = 256;
    private final LinkedHashSet<PendingWriter> pendingWriters = new LinkedHashSet<>();
    private final ReferenceQueue<Object> pendingWriterQueue = new ReferenceQueue<>();
    private boolean pollingPendingWriters;
    private boolean flushingPendingWriters;

    public ReferenceQueue<Object> getPendingWriterQueue() {
        return pendingWriterQueue;
    }

    @TruffleBoundary
    public void trackPendingWriter(PendingWriter writer) {
        if (!pollingPendingWriters && !env.isPreInitialization()) {
            if (!getOption(PythonOptions.HoldCollectorActions)) {
                registerAsyncAction(() -> pendingWriterQueue.poll() == null ? null : (ctx, access) -> ctx.flushCollectedWriters());
            }
            pollingPendingWriters = true;
        }
        if (pendingWriters.add(writer) && !flushingPendingWriters && pendingWriters.size() > MAX_PENDING_WRITERS) {
            // A text flush can register a binary writer. Drain iteratively, never recursively.
            flushingPendingWriters = true;
            try {
                while (pendingWriters.size() > MAX_PENDING_WRITERS) {
                    pendingWriters.removeFirst().flush(this);
                }
            } finally {
                flushingPendingWriters = false;
            }
        }
    }

    @TruffleBoundary
    public void forgetPendingWriter(PendingWriter writer) {
        pendingWriters.remove(writer);
        writer.clear();
    }

    @TruffleBoundary
    public void discardPendingWriters() {
        pendingWriters.clear();
    }

    @TruffleBoundary
    public void flushCollectedWriters() {
        if (getOption(PythonOptions.HoldCollectorActions)) {
            return;
        }
        // A weak reference can be cleared before it is enqueued. Check all registered
        // writers here so gc.collect() observes the flush even when notification is pending.
        while (pendingWriterQueue.poll() != null) {
            // Drain notifications before taking the snapshot.
        }
        flushPendingWriters(true, null);
    }

    @TruffleBoundary
    public void flushBorrowedWriters(int fd) {
        if (!pendingWriters.isEmpty()) {
            for (PendingWriter writer : pendingWriters.toArray(PendingWriter[]::new)) {
                if (writer.borrows(fd) && pendingWriters.remove(writer)) {
                    writer.flush(this);
                }
            }
        }
    }

    @TruffleBoundary
    public void flushBeforeFileChange(int fd, Object path) {
        if (!pendingWriters.isEmpty()) {
            try {
                // An older buffer must not undo a truncation or overwrite an append.
                long[] stat = path == null ? getPosixSupport().fstat(fd) : getPosixSupport().fstatat(fd, path, true);
                flushPendingWriters(false, stat);
            } catch (PosixSupport.PosixException ignored) {
                // The file may not exist yet. The operation reports its own errors.
            }
        }
    }

    @TruffleBoundary
    public void flushOpenWriters() {
        flushPendingWriters(false, null);
    }

    private void flushPendingWriters(boolean collectedOnly, long[] stat) {
        // A text writer flushes its underlying buffer, which may also be in the snapshot.
        boolean flushed = false;
        for (PendingWriter writer : pendingWriters.toArray(PendingWriter[]::new)) {
            if ((!collectedOnly || writer.refersTo(null)) && (stat == null || writer.sameFile(stat)) && pendingWriters.remove(writer)) {
                writer.flush(this);
                flushed = true;
            }
        }
        if (flushed && collectedOnly) {
            gcState.recordCollectorSideEffect();
        }
    }

    // Equivalent of CPython's flush_std_files
    @TruffleBoundary
    public boolean flushStdFiles() {
        PythonModule sysModule = getSysModule();
        Object stdout = sysModule.getAttribute(T_STDOUT);
        return flushFile(stdout, sysModule.getAttribute(T___STDOUT__), true) |
                        flushFile(sysModule.getAttribute(T_STDERR), null, false);
    }

    private static final String SHUTDOWN_LOCK_ERROR_PREFIX = "could not acquire lock for ";
    private static final String SHUTDOWN_LOCK_ERROR_SUFFIX = " at interpreter shutdown, possibly due to daemon threads";
    private static final TruffleString T_EXCEPTION_IGNORED_ON_FLUSHING_SYS_STDOUT = tsLiteral("Exception ignored on flushing sys.stdout");

    private static boolean flushFile(Object file, Object originalStdout, boolean useWriteUnraisable) {
        if (!(file instanceof PNone)) {
            boolean closed = false;
            try {
                closed = PyObjectIsTrueNode.executeUncached(PyObjectGetAttr.executeUncached(file, T_CLOSED));
            } catch (PException e) {
                // Ignore
            }
            if (!closed) {
                try {
                    PyObjectCallMethodObjArgs.executeUncached(file, T_FLUSH);
                } catch (PException e) {
                    if (useWriteUnraisable) {
                        if (!isDaemonThreadShutdownLockError(file, originalStdout, e)) {
                            WriteUnraisableNode.getUncached().execute(e.getEscapedException(), T_EXCEPTION_IGNORED_ON_FLUSHING_SYS_STDOUT,
                                            PNone.NONE);
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean isDaemonThreadShutdownLockError(Object file, Object originalStdout, PException e) {
        String message = ExceptionUtils.getExceptionMessage(e.getUnreifiedException());
        return file == originalStdout && message != null && message.contains(SHUTDOWN_LOCK_ERROR_PREFIX) && message.endsWith(SHUTDOWN_LOCK_ERROR_SUFFIX);
    }

    @TruffleBoundary
    public int getAtexitHookCount() {
        return atExitHooks.size();
    }

    @TruffleBoundary
    public void runAtexitHooks() {
        // run atExitHooks in reverse order they were registered
        PException lastException = null;
        for (int i = atExitHooks.size() - 1; i >= 0; i--) {
            AtExitHook hook = atExitHooks.get(i);
            try {
                hook.rootNode.getCallTarget().call(hook.callable, hook.arguments, hook.keywords);
            } catch (PException e) {
                lastException = e;
            }
        }
        atExitHooks.clear();
        if (lastException != null) {
            throw lastException;
        }
    }

    @TruffleBoundary
    public void runShutdownHooks() {
        try {
            runAtexitHooks();
        } catch (PException e) {
            // It was printed already, so just discard
        }
        for (int i = shutdownHooks.size() - 1; i >= 0; i--) {
            ShutdownHook h = shutdownHooks.get(i);
            h.call(this);
        }
    }

    /**
     * Release all resources held by the thread states. This function needs to run as long as the
     * context is still valid because it may release handles.
     */
    @TruffleBoundary
    private void disposeThreadStates() {
        Thread currentThread = Thread.currentThread();
        synchronized (this) {
            for (Map.Entry<Thread, PythonThreadState> entry : threadStateMapping.entrySet()) {
                entry.getValue().dispose(this, true, entry.getKey() == currentThread);
            }
            threadStateMapping.clear();
        }
    }

    /**
     * This method is the equivalent to {@code pylifecycle.c: wait_for_thread_shutdown} and calls
     * {@code threading._shutdown} (if the threading module was loaded) to tear down all threads
     * created through this module. This operation must be done before flag {@link #finalizing} is
     * set to {@code true} otherwise the threads will immediately die and won't properly release
     * locks. For reference, see also {@code pylifecycle.c: Py_FinalizeEx}.
     */
    @TruffleBoundary
    private void shutdownThreads() {
        LOGGER.fine("shutting down threads");
        PDict importedModules = getSysModules();
        Object value = GetItemNode.executeUncached(importedModules, T_THREADING);
        if (value != null) {
            Object attrShutdown = ReadAttributeFromObjectNode.getUncached().execute(null, value, SpecialMethodNames.T_SHUTDOWN);
            if (attrShutdown == PNone.NO_VALUE) {
                LOGGER.fine("threading module has no member " + SpecialMethodNames.T_SHUTDOWN);
                return;
            }
            try {
                CallNode.executeUncached(attrShutdown);
            } catch (Exception | StackOverflowError e) {
                try {
                    boolean exitException = InteropLibrary.getUncached().isException(e) && InteropLibrary.getUncached().getExceptionType(e) == ExceptionType.EXIT;
                    if (!exitException) {
                        ExceptionUtils.printPythonLikeStackTrace(e);
                        if (PythonOptions.shouldPrintJavaStacktrace(getLanguage(), e)) {
                            e.printStackTrace(new PrintWriter(getStandardErr()));
                        }
                    }
                } catch (UnsupportedMessageException unsupportedMessageException) {
                    throw CompilerDirectives.shouldNotReachHere();
                }
                throw e;
            }
        } else {
            // threading was not imported; this is
            LOGGER.finest("threading module was not imported");
        }
        LOGGER.fine("successfully shut down all threads");
    }

    /**
     * This method joins all threads created by this context after the GIL was released. This is
     * required by Truffle. This is a last resort: most of the threads will already be finished,
     * because Truffle should have submitted to them a Thread Local Action that throws
     * cancelling/interrupt AbstractTruffleException that should have bubbled up to the top.
     */
    @SuppressWarnings("deprecation")
    private void joinPythonThreads() {
        LOGGER.fine("joining threads");
        try {
            // make a copy of the threads, because the threads will disappear one by one from the
            // threadStateMapping as we're joining them, which gives undefined results for the
            // iterator over keySet
            List<Thread> threads;
            synchronized (this) {
                threads = new ArrayList<>(threadStateMapping.keySet());
            }
            boolean runViaLauncher = getOption(PythonOptions.RunViaLauncher);
            for (Thread thread : threads) {
                if (thread != Thread.currentThread()) {
                    // cannot interrupt ourselves, we're holding the GIL
                    LOGGER.finest("joining thread " + thread);
                    // the threads remaining here are either daemon threads or embedder threads that
                    // evaluated some Python code, all others were shut down via the threading
                    // module above. So we just interrupt them. Their exit is handled in the
                    // acquireGil function, which will be interrupted for these threads as long as
                    // they are still running some GraalPython code, if they are embedder threads
                    // that are not running GraalPython code anymore, they will just never receive
                    // PythonThreadKillException and continue as if nothing happened.
                    disposeThread(thread, true);
                    boolean isOurThread = runViaLauncher || thread.getThreadGroup() == threadGroup || (useHostVirtualThreads() && virtualPythonThreads.contains(thread));
                    // Do not try so hard when running in embedded mode and the thread may not be
                    // running any GraalPython code anymore
                    int tries = isOurThread ? 100 : 5;
                    for (int i = 0; i < tries && thread.isAlive(); i++) {
                        thread.join(tries - i);
                        if (!thread.isAlive()) {
                            break;
                        }
                        LOGGER.fine("Trying to join " + thread.getName() + " failed after " + (tries - i) + "ms.");
                        if (isOurThread) {
                            thread.interrupt();
                            thread.join(tries - i);
                            if (!thread.isAlive()) {
                                break;
                            }
                            LOGGER.fine("Trying to interrupt our " + thread.getName() + " failed after " + (tries - i) + "ms.");
                        }
                        env.submitThreadLocal(new Thread[]{thread}, new ThreadLocalAction(true, false) {
                            @Override
                            protected void perform(ThreadLocalAction.Access access) {
                                throw PythonContext.get(null).killThread();
                            }
                        });
                    }
                    if (isOurThread) {
                        if (thread.isAlive()) {
                            LOGGER.warning("Could not stop thread " + thread.getName());
                        }
                    }
                }
            }
        } catch (InterruptedException e) {
            LOGGER.finest("got interrupt while joining threads");
            Thread.currentThread().interrupt();
        }
    }

    /**
     * This method joins all system threads, i.e., threads without mapping in
     * {@link #threadStateMapping}, created by this context. This is required by Truffle. This is a
     * last resort: most of the threads will already be finished, because Truffle should have
     * submitted to them a Thread Local Action that throws cancelling/interrupt
     * AbstractTruffleException that should have bubbled up to the top.
     */
    @SuppressWarnings("deprecation")
    private void joinSystemThreads() {
        LOGGER.fine("joining system threads");
        for (WeakReference<Thread> threadRef : systemThreads) {
            Thread thread = threadRef.get();
            if (thread == null) {
                continue;
            }
            assert thread != Thread.currentThread();
            LOGGER.finest("joining thread " + thread);
            int tries = 100;
            for (int i = 0; i < tries && thread.isAlive(); i++) {
                killSystemThread(thread);
                try {
                    thread.join(tries - i);
                } catch (InterruptedException e) {
                    LOGGER.finest("got interrupt while joining threads");
                    Thread.currentThread().interrupt();
                    return;
                }
                if (!thread.isAlive()) {
                    break;
                }
                LOGGER.fine("Trying to interrupt our " + thread.getName() + " failed after " + (tries - i) + "ms.");
            }
        }
    }

    /** Create a guest _thread worker, leaving system and extension threads on platform threads. */
    @TruffleBoundary
    public Thread createPythonThread(Runnable task) {
        var builder = env.newTruffleThreadBuilder(task).context(env.getContext());
        if (useHostVirtualThreads()) {
            // Track ownership across Truffle initialization and disposal as well as the guest call.
            return builder.virtual(true).beforeEnter(() -> virtualPythonThreads.add(Thread.currentThread())).afterLeave(() -> virtualPythonThreads.remove(Thread.currentThread())).build();
        }
        return builder.threadGroup(getThreadGroup()).build();
    }

    /**
     * See {@link PythonSystemThreadTask}.
     */
    public Thread createSystemThread(PythonSystemThreadTask task) {
        // TODO: use env.createSystemThread where applicable. Some of our "system" threads need to
        // execute Python - those can never be real Truffle system threads, and all of them use
        // TruffleLogger, which needs entered Context, but there may be some way around that.
        // Truffle system threads would not be killed by submitting TLA, but by plain Java interrupt
        // and check of thread state isShuttingDown flag.
        Thread thread = env.newTruffleThreadBuilder(task).threadGroup(getThreadGroup()).build();
        thread.setDaemon(true);
        thread.setName(task.getName());
        systemThreads.add(new TruffleWeakReference<>(thread));
        return thread;
    }

    public void killSystemThread(Thread thread) {
        env.submitThreadLocal(new Thread[]{thread}, new ThreadLocalAction(true, false) {
            @Override
            protected void perform(ThreadLocalAction.Access access) {
                throw PythonContext.get(null).killThread();
            }
        });
        thread.interrupt();
    }

    public void initializeMainModule(TruffleString path) {
        if (path != null) {
            mainModule.setAttribute(T___FILE__, path);
        }
    }

    public boolean isExecutableAccessAllowed() {
        return getEnv().isHostLookupAllowed() || isNativeAccessAllowed();
    }

    public boolean useNativeCompressionModules() {
        if (isNativeAccessAllowed()) {
            TruffleString option = getLanguage().getEngineOption(PythonOptions.CompressionModulesBackend);
            TruffleString.EqualNode eqNode = TruffleString.EqualNode.getUncached();
            return !eqNode.execute(T_JAVA, option, TS_ENCODING);
        }
        return false;
    }

    /**
     * Trigger any pending asynchronous actions
     */
    public static void triggerAsyncActions(Node node) {
        TruffleSafepoint.poll(node);
    }

    public AsyncHandler getAsyncHandler() {
        return handler;
    }

    /**
     * Register an action for regular execution. Refer to {@link AsyncHandler#registerAction} for
     * details.
     */
    public void registerAsyncAction(Supplier<AsyncAction> actionSupplier) {
        handler.registerAction(actionSupplier);
    }

    /**
     * Poll async actions in case they are not set to run automatically.
     *
     * @see PythonOptions#AUTOMATIC_ASYNC_ACTIONS
     */
    public void pollAsyncActions() {
        handler.poll();
    }

    @TruffleBoundary
    public CyclicAssumption getNativeClassStableAssumption(PythonNativeClass cls, boolean createOnDemand) {
        CyclicAssumption assumption = nativeClassStableAssumptions.get(cls);
        if (assumption == null && createOnDemand) {
            assumption = new CyclicAssumption("Native class " + cls + " stable");
            nativeClassStableAssumptions.put(cls, assumption);
        }
        return assumption;
    }

    /**
     * Acquire GIL after the normal GIL acquisition failed or there is a possibility that finally
     * blocks were skipped, such as after a {@link StackOverflowError}. To reduce the probability
     * that re-acquiring the GIL causes again a {@link StackOverflowError}, it is important to keep
     * this method as simple as possible. In particular, do not add calls if there is a way to avoid
     * it.
     */
    @TruffleBoundary
    public void ensureGilAfterFailure() {
        if (!ownsGil()) {
            globalInterpreterLock.lock();
        }
    }

    /**
     * Should not be called directly.
     *
     * @see GilNode
     */
    public boolean ownsGil() {
        return globalInterpreterLock.isHeldByCurrentThread();
    }

    /**
     * Should not be used outside of {@link AsyncHandler}
     */
    Thread getGilOwner() {
        return globalInterpreterLock.getOwner();
    }

    /**
     * Should not be used outside of {@link AsyncHandler}
     */
    boolean gilHasQueuedThreads() {
        return globalInterpreterLock.hasQueuedThreads();
    }

    @TruffleBoundary
    void requestGilRelease(Node location) {
        if (!ownsGil()) {
            return;
        }
        // Only release the GIL in ordinary Python code. A tight loop calling a builtin
        // can consume every request at the builtin's internal return safepoint.
        if (location.getRootNode() instanceof PRootNode root && !root.isInternal() && !root.isPythonInternal()) {
            releaseGil();
            GilNode.getUncached().acquire(this, location);
        } else {
            gilReleaseDeferred = true;
        }
    }

    public void pollDeferredGilRelease(Node location) {
        if (gilReleaseDeferred) {
            requestGilRelease(location);
        }
    }

    /**
     * Should not be called directly.
     *
     * @see GilNode
     */
    @TruffleBoundary
    boolean tryAcquireGil() {
        try {
            // Using tryLock with empty timeout to ensure fairness
            return globalInterpreterLock.tryLock(0, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Should not be called directly.
     *
     * @see GilNode
     */
    @TruffleBoundary
    void acquireGil() throws InterruptedException {
        assert !ownsGil() : dumpStackOnAssertionHelper("trying to acquire the GIL more than once");
        globalInterpreterLock.lockInterruptibly();
    }

    static String dumpStackOnAssertionHelper(String msg) {
        Thread.dumpStack();
        return msg;
    }

    /**
     * Should not be called directly.
     *
     * @see GilNode
     */
    @TruffleBoundary
    // intentional catch of IllegalMonitorStateException, see inline comments
    @SuppressFBWarnings("IMSE_DONT_CATCH_IMSE")
    public void releaseGil() {
        // We allow hold count == 0 when cancelling, because a thread may have given up the GIL,
        // then a cancelling (subclass of ThreadDeath) exception is thrown inside the code running
        // without GIL through thread local action and in such case, we do not try to reacquire the
        // GIL and let the ThreadDeath bubble up the stack to the top level and along the way we
        // may have some finally blocks that are trying to release the initially acquired GIL and
        // reach this method
        assert globalInterpreterLock.getHoldCount() == 1 || (env.getContext().isCancelling() && globalInterpreterLock.getHoldCount() == 0) : dumpStackOnAssertionHelper(
                        "trying to release the GIL with invalid hold count " + globalInterpreterLock.getHoldCount());
        try {
            if (ownsGil()) {
                gilReleaseDeferred = false;
            }
            globalInterpreterLock.unlock();
        } catch (IllegalMonitorStateException ex) {
            // IllegalMonitorStateException is thrown if the lock is not owned by this thread, see
            // the comment above why we allow it if the context is cancelling
            if (!env.getContext().isCancelling()) {
                throw ex;
            }
        }
    }

    /**
     * Should not be called directly.
     *
     * @see GilNode
     */
    void releaseGilAroundForeignCall() {
        if (!getLanguage().shouldGilBeLockedDuringForeignCalls().get()[0]) {
            releaseGil();
        }
    }

    public boolean setGilLockedDuringForeignCalls(boolean lock) {
        boolean[] current = getLanguage().shouldGilBeLockedDuringForeignCalls().get();
        boolean old = current[0];
        current[0] = lock;
        return old;
    }

    @TruffleBoundary(allowInlining = true)
    public TruffleFile getPublicTruffleFileRelaxed(TruffleString path) {
        return getPublicTruffleFileRelaxed(path.toJavaStringUncached());
    }

    /**
     * This is like {@code Env#getPublicTruffleFile(String)} but also allows access to files in the
     * language home directory matching one of the given file extensions. This is mostly useful to
     * access files of the {@code stdlib}, {@code core} or similar.
     */
    @TruffleBoundary
    public TruffleFile getPublicTruffleFileRelaxed(String path, String... allowedSuffixes) {
        TruffleFile f = env.getInternalTruffleFile(path);
        // 'isDirectory' does deliberately not follow symlinks because otherwise this could allow to
        // escape the language home directory.
        // Also, during pre-initialization, we allow full internal access.
        if (env.isPreInitialization() || isPyFileInLanguageHome(f) && (f.isDirectory(LinkOption.NOFOLLOW_LINKS) || hasAllowedSuffix(path, allowedSuffixes))) {
            return f;
        } else {
            return env.getPublicTruffleFile(path);
        }
    }

    private static boolean hasAllowedSuffix(String path, String[] allowedSuffixes) {
        CompilerAsserts.neverPartOfCompilation();
        int pathLen = path.length();
        for (String suffix : allowedSuffixes) {
            int suffixLen = suffix.length();
            if (suffixLen > pathLen) {
                continue;
            }
            if (path.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tests if the given {@code TruffleFile} is located in the language home directory.
     */
    @TruffleBoundary
    public boolean isPyFileInLanguageHome(TruffleFile path) {
        assert !env.isPreInitialization() : "language home won't be available during pre-initialization";
        // The language home may be 'null' if an embedder uses Python. In this case, IO must just be
        // allowed.
        if (langHome != null) {
            // This deliberately uses 'getAbsoluteFile' and not 'getCanonicalFile' because if, e.g.,
            // 'path' is a symlink outside of the language home, the user should not be able to read
            // the symlink if 'allowIO' is false.
            TruffleFile coreHomePath = getEnv().getInternalTruffleFile(langHome.toJavaStringUncached()).getAbsoluteFile().normalize();
            TruffleFile absolutePath = path.getAbsoluteFile().normalize();
            return absolutePath.startsWith(coreHomePath);
        }
        LOGGER.log(Level.FINE, () -> "Cannot access file " + path + " because there is no language home.");
        return false;
    }

    @TruffleBoundary
    public TruffleString getCurrentImport() {
        ArrayDeque<TruffleString> ci = currentImport.get();
        if (ci == null || ci.isEmpty()) {
            return T_EMPTY_STRING;
        } else {
            return ci.peek();
        }
    }

    @TruffleBoundary
    public void pushCurrentImport(TruffleString object) {
        ArrayDeque<TruffleString> ci = currentImport.get();
        if (ci == null) {
            ci = new ArrayDeque<>();
            currentImport.set(ci);
        }
        ci.push(object);
    }

    @TruffleBoundary
    public void popCurrentImport() {
        assert currentImport.get() != null && currentImport.get().peek() != null : "invalid popCurrentImport without push";
        currentImport.get().pop();
    }

    public Thread[] getThreads() {
        CompilerAsserts.neverPartOfCompilation();
        synchronized (this) {
            return threadStateMapping.keySet().toArray(new Thread[0]);
        }
    }

    /**
     * Check the depth at Python call dispatch. Leave builtins such as the default SIGINT handler
     * callable at the limit. Callers must restore the saved depth on every exit, including a yield
     * or exceptional return.
     */
    public PythonThreadState checkPythonCall(Node inliningTarget) {
        PythonLanguage lang = getLanguage(inliningTarget);
        PythonThreadState threadState;
        if (CompilerDirectives.inCompiledCode() && CompilerDirectives.isPartialEvaluationConstant(this) && noForcedThreadShutdown.isValid()) {
            // Ordinary thread disposal happens after the last guest call. Until we need to stop
            // a running thread, avoid a volatile shutdown check at every inlined Python call.
            threadState = lang.getThreadStateLocal().get();
        } else {
            threadState = getThreadState(lang);
        }
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, threadState.pythonCallDepth >= getSysModuleState().getRecursionLimit())) {
            // Allow entry to an asynchronous callback even if we interrupted a call at
            // the limit. Calls made by that callback still have to pass the depth check.
            if (threadState.pythonCallDepth != threadState.asyncCallDepth) {
                // Repeated retries never enter the call target to poll for pending actions.
                if (inliningTarget != null) {
                    TruffleSafepoint.poll(inliningTarget);
                }
                throw PRaiseNode.raiseStatic(inliningTarget, RecursionError, ErrorMessages.MAXIMUM_RECURSION_DEPTH_EXCEEDED);
            }
        }
        return threadState;
    }

    public PythonThreadState getThreadState(PythonLanguage lang) {
        PythonThreadState curThreadState = lang.getThreadStateLocal().get();
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, curThreadState.isShuttingDown())) {
            throw killThread();
        }
        return curThreadState;
    }

    private PythonThreadKillException killThread() {
        // we're shutting down, just release and die
        CompilerDirectives.transferToInterpreter();
        if (ownsGil()) {
            releaseGil();
        }
        throw PythonThreadKillException.INSTANCE;
    }

    private void applyToAllThreadStates(Consumer<PythonThreadState> action) {
        if (getLanguage().singleThreadedAssumption.isValid()) {
            action.accept(getLanguage().getThreadStateLocal().get());
        } else {
            synchronized (this) {
                for (PythonThreadState ts : threadStateMapping.values()) {
                    action.accept(ts);
                }
            }
        }
    }

    public void clearNativeThreadStateSingletons() {
        applyToAllThreadStates(PThreadState::clearSingletons);
    }

    @TruffleBoundary
    public void setTraceAllThreads(Node location, Object traceFun) {
        PythonLanguage language = getLanguage();
        applyToAllThreadStates(ts -> ts.setTraceFun(location, traceFun, language));
    }

    @TruffleBoundary
    public void setProfileAllThreads(Node location, Object profileFun) {
        PythonLanguage language = getLanguage();
        applyToAllThreadStates(ts -> ts.setProfileFun(location, profileFun, language));
    }

    @TruffleBoundary
    public void setSentinelLockWeakref(WeakReference<PLock> sentinelLock) {
        getThreadState(getLanguage()).sentinelLock = sentinelLock;
    }

    @TruffleBoundary
    public void initializeMultiThreading() {
        handler.activateGIL();
    }

    public void attachThread(Thread thread, ContextThreadLocal<PythonThreadState> threadState) {
        CompilerAsserts.neverPartOfCompilation();
        if (hasNativeThreadAffinity() && NativeThreadAffinity.attachedState(this, thread) != null) {
            // The owner remains the only registered Python thread for this state.
            return;
        }
        PythonThreadState pythonThreadState = threadState.get(thread);
        PythonThreadState previousThreadState;
        synchronized (this) {
            previousThreadState = threadStateMapping.put(thread, pythonThreadState);
        }
        ReentrantLock initLock = getcApiInitializationLock();
        /*
         * Synchronize with C API initialization so that we do not miss eager initialization of this
         * thread's 'tstate_current'. Otherwise, a thread could attach while another thread is
         * sweeping all already-attached threads during C API initialization, observe
         * 'INITIALIZING', skip eager initialization here, and then also miss the initialization
         * sweep because it was not yet part of the thread snapshot.
         */
        initLock.lock();
        try {
            if (getCApiState() == CApiState.INITIALIZED && !(hasNativeThreadAffinity() && thread.isVirtual())) {
                if (isCurrentThreadVirtual()) {
                    throw PRaiseNode.raiseStatic(getLanguage().unavailableSafepointLocation, SystemError, ErrorMessages.NATIVE_EXTENSIONS_VIRTUAL_THREAD);
                }
                // initialize this thread's native TLS slot eagerly instead of on first use
                initializeNativeThreadState(pythonThreadState);
            }
            pythonThreadState.unused = false;
        } catch (PException e) {
            synchronized (this) {
                if (previousThreadState == null) {
                    threadStateMapping.remove(thread);
                } else {
                    threadStateMapping.put(thread, previousThreadState);
                }
            }
            throw e;
        } finally {
            initLock.unlock();
        }
    }

    @TruffleBoundary
    public void initializeNativeThreadState() {
        LOGGER.fine(() -> "Initializing native thread state for thread " + Thread.currentThread());
        initializeNativeThreadState(getThreadState(getLanguage()));
    }

    private static final CApiTiming TIMING_INIT_THREAD_STATE_CURRENT = CApiTiming.create(true, NativeCAPISymbol.FUN_INIT_THREAD_STATE_CURRENT);

    @SuppressWarnings("try")
    public void initializeNativeThreadState(PythonThreadState pythonThreadState) {
        CompilerAsserts.neverPartOfCompilation();
        try (GilNode.UncachedAcquire ignored = GilNode.uncachedAcquire()) {
            assert getCApiContext() != null;
            long nativeThreadState = PThreadState.getOrCreateNativeThreadState(pythonThreadState);
            var callable = CApiContext.getNativeSymbol(null, NativeCAPISymbol.FUN_INIT_THREAD_STATE_CURRENT);
            long nativeThreadLocalVarPointer = ExternalFunctionInvoker.invokeINIT_THREAD_STATE_CURRENT(TIMING_INIT_THREAD_STATE_CURRENT, callable, nativeThreadState);
            pythonThreadState.setNativeThreadLocalVarPointer(nativeThreadLocalVarPointer);
        }
    }

    public void disposeThread(Thread thread, boolean canRunGuestCode) {
        disposeThread(thread, canRunGuestCode, true);
    }

    /**
     * Disposes GraalPy state associated with {@code thread}.
     *
     * {@code markShuttingDown} distinguishes final thread exit from a temporary native-thread
     * detach. Truffle's {@link ContextThreadLocal} does not expose a way to clear one language local
     * for a still-alive thread, so a native thread that calls {@code PyGILState_Ensure} again after
     * {@code PyGILState_Release} may receive the same Java {@link PythonThreadState} object. Such a
     * detach must remove the thread from {@link #threadStateMapping} and free the native
     * {@code PyThreadState}, but it must not mark the Java thread state as shutting down. Instead,
     * it marks the Java state as unused so that the next native attach can initialize it again.
     */
    public void disposeThread(Thread thread, boolean canRunGuestCode, boolean markShuttingDown) {
        CompilerAsserts.neverPartOfCompilation();
        if (markShuttingDown && canRunGuestCode) {
            // Invalidate before publishing shutdown to a thread that can still enter Python.
            noForcedThreadShutdown.invalidate();
        }
        PythonThreadState ts;
        synchronized (this) {
            // check if there is a live sentinel lock
            ts = threadStateMapping.get(thread);
            if (ts == null) {
                // ts already removed, that is valid during context shutdown for daemon threads
                return;
            }
            if (markShuttingDown) {
                ts.shutdown();
            }
            threadStateMapping.remove(thread);
        }
        ts.dispose(this, thread == Thread.currentThread(), markShuttingDown);
        releaseSentinelLock(ts.sentinelLock);
    }

    private static void releaseSentinelLock(WeakReference<PLock> sentinelLockWeakref) {
        if (sentinelLockWeakref != null) {
            PLock sentinelLock = sentinelLockWeakref.get();
            if (sentinelLock != null) {
                // release the sentinel lock
                sentinelLock.release();
            }
        }
    }

    public CApiState getCApiState() {
        assert cApiContext != null || cApiState == CApiState.UNINITIALIZED || cApiState == CApiState.FAILED || cApiState == CApiState.CANNOT_IMPORT : cApiState;
        return cApiState;
    }

    public void setCApiState(CApiState state) {
        /*- Allowed transitions:
         * UNINITIALIZED -> INITIALIZING, FAILED, CANNOT_IMPORT
         * INITIALIZING -> INITIALIZED, FAILED, CANNOT_IMPORT
         */
        assert state != CApiState.UNINITIALIZED;
        assert cApiInitializationLock.isHeldByCurrentThread();
        assert state != CApiState.INITIALIZING || cApiContext != null;
        assert state != CApiState.INITIALIZED || cApiContext != null;
        assert cApiState != CApiState.UNINITIALIZED || state == CApiState.INITIALIZING || state == CApiState.FAILED || state == CApiState.CANNOT_IMPORT;
        assert cApiState != CApiState.INITIALIZING || state == CApiState.INITIALIZED || state == CApiState.FAILED || state == CApiState.CANNOT_IMPORT;
        assert cApiState != CApiState.INITIALIZED;
        assert cApiState != CApiState.FAILED;
        assert cApiState != CApiState.CANNOT_IMPORT;
        cApiState = state;
    }

    public CApiContext getCApiContext() {
        assert cApiContext != null || cApiState == CApiState.UNINITIALIZED || cApiState == CApiState.FAILED || cApiState == CApiState.CANNOT_IMPORT;
        return cApiContext;
    }

    public ReentrantLock getcApiInitializationLock() {
        return cApiInitializationLock;
    }

    public void setCApiContext(CApiContext capiContext) {
        assert this.cApiContext == null : "tried to create new C API context but it was already created";
        assert getCApiState() == CApiState.UNINITIALIZED;
        this.cApiContext = capiContext;
    }

    public NativeContext ensureNativeContext() {
        if (nativeContext == null) {
            ensureNativeAccess();
            if (CompilerDirectives.inCompiledCode() && CompilerDirectives.isPartialEvaluationConstant(this)) {
                CompilerDirectives.transferToInterpreterAndInvalidate();
            }
            nativeContext = NativeContext.create();
        }
        return nativeContext;
    }

    public void runCApiHooks() {
        for (Runnable capiHook : capiHooks) {
            capiHook.run();
        }
        capiHooks.clear();
    }

    public GCState getGcState() {
        return gcState;
    }

    public AsyncHandler.SharedFinalizer getSharedFinalizer() {
        return sharedFinalizer;
    }

    @TruffleBoundary
    public static void runFinalizerSafepointAction(PythonContext context, ThreadLocalAction.Access access, Runnable body) {
        if (context.isFinalizing()) {
            return;
        }
        PythonLanguage language = context.getLanguage();
        PythonThreadState threadState = context.getThreadState(language);
        Debugger debugger = null;
        if (!language.getSandboxPolicy().isStricterThan(SandboxPolicy.TRUSTED)) {
            debugger = Debugger.find(context.getEnv());
        }
        boolean alreadyTracing = threadState.isTracing();
        if (!alreadyTracing) {
            threadState.tracingStart(TraceEvent.DISABLED);
        }
        boolean alreadyProfiling = threadState.isProfiling();
        if (!alreadyProfiling) {
            threadState.profilingStart();
        }
        if (debugger != null) {
            debugger.disableStepping();
        }
        EncapsulatingNodeReference encapsulatingNodeRef = EncapsulatingNodeReference.getCurrent();
        Node prev = null;
        boolean resetEncapsulatingNode = false;
        Node location = access != null ? access.getLocation() : null;
        if (location != null && location.isAdoptable()) {
            resetEncapsulatingNode = true;
            if (location instanceof RootNode root && PBytecodeDSLRootNode.cast(root) != null) {
                prev = encapsulatingNodeRef.set(language.unavailableSafepointLocation);
            } else {
                prev = encapsulatingNodeRef.set(location);
            }
        } else {
            Node current = encapsulatingNodeRef.get();
            if (current == null || !current.isAdoptable()) {
                prev = encapsulatingNodeRef.set(language.unavailableSafepointLocation);
                resetEncapsulatingNode = true;
            }
        }
        PFrame.Reference injectedCallerInfo = null;
        if (context.peekTopFrameInfo(language) == null) {
            Frame callerFrame = ReadFrameNode.getCurrentFrame(encapsulatingNodeRef.get(), FrameInstance.FrameAccess.READ_ONLY, CallerFlags.NEEDS_FRAME_REFERENCE);
            injectedCallerInfo = callerFrame != null ? PArguments.getFrameInfo(callerFrame) : PFrame.Reference.EMPTY;
            threadState.setTopFrameInfo(injectedCallerInfo);
        }
        int previousAsyncDepth = threadState.asyncCallDepth;
        threadState.asyncCallDepth = threadState.pythonCallDepth;
        try {
            body.run();
        } finally {
            threadState.asyncCallDepth = previousAsyncDepth;
            if (injectedCallerInfo != null) {
                PFrame.Reference restoredCallerInfo = threadState.popTopFrameInfo();
                assert restoredCallerInfo == injectedCallerInfo;
            }
            if (resetEncapsulatingNode) {
                encapsulatingNodeRef.set(prev);
            }
            if (debugger != null) {
                debugger.restoreStepping();
            }
            if (!alreadyTracing) {
                threadState.tracingStop();
            }
            if (!alreadyProfiling) {
                threadState.profilingStop();
            }
        }
    }

    public boolean isFinalizing() {
        return finalizing;
    }

    public TruffleString getExtensionSuffix() {
        return getLanguage().ensurePlatformInfo().extensionSuffix();
    }

    public Thread getMainThread() {
        if (mainThread != null) {
            return mainThread.get();
        }
        return null;
    }

    private Integer dlopenFlags = null;

    public int getDlopenFlags() {
        if (dlopenFlags == null) {
            dlopenFlags = PosixConstants.RTLD_NOW.value;
        }
        return dlopenFlags;
    }

    public void setDlopenFlags(int dlopenFlags) {
        this.dlopenFlags = dlopenFlags;
    }

    private static final class UnsafeWrapper {
        private static final Unsafe UNSAFE = initUnsafe();

        private static Unsafe initUnsafe() {
            try {
                return Unsafe.getUnsafe();
            } catch (SecurityException e) {
            }
            try {
                Field theUnsafeInstance = Unsafe.class.getDeclaredField("theUnsafe");
                theUnsafeInstance.setAccessible(true);
                return (Unsafe) theUnsafeInstance.get(Unsafe.class);
            } catch (Exception e) {
                throw new RuntimeException("exception while trying to get Unsafe.theUnsafe via reflection:", e);
            }
        }
    }

    public Unsafe getUnsafe() {
        if (isNativeAccessAllowed()) {
            return UnsafeWrapper.UNSAFE;
        }
        CompilerDirectives.transferToInterpreter();
        throw new RuntimeException("Native access not allowed, cannot manipulate native memory");
    }

    @SuppressWarnings("AssertWithSideEffects")
    public static void setWasStackWalk() {
        assert (PythonContext.get(null).wasStackWalk = true);
    }

    /**
     * Allocates native memory that will be free'd if the context is disposed.
     *
     * @param byteSize Number of bytes to allocate.
     * @return A native pointer.
     */
    @TruffleBoundary
    public long allocateContextMemory(int byteSize) {
        ensureNativeAccess();
        if (nativeResources == null) {
            nativeResources = new ArrayList<>();
        }
        long nativePointer = NativeMemory.malloc(byteSize);
        if (LOGGER.isLoggable(Level.FINE)) {
            LOGGER.fine(String.format("Allocated %d bytes of context memory: 0x%x", byteSize, nativePointer));
        }
        nativeResources.add(nativePointer);
        return nativePointer;
    }

    private void freeContextMemory() {
        if (nativeResources != null) {
            ensureNativeAccess();
            for (long nativePointer : nativeResources) {
                if (LOGGER.isLoggable(Level.FINE)) {
                    LOGGER.fine(String.format("Freeing context memory: 0x%x", nativePointer));
                }
                NativeMemory.free(nativePointer);
            }
        }
    }
}
