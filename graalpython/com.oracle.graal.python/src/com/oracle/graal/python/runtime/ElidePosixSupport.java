/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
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

import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.function.Function;

import org.graalvm.polyglot.Context;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.utilities.AssumedValue;

/**
 * A complete, trusted, embedder-supplied POSIX implementation. GraalPy calls this object directly.
 * All host operations in {@link PosixSupport} must be implemented, including platform-specific
 * methods. Report unavailable features using their normal POSIX errors. No calls fall back to the
 * GraalPy native library. Use {@link EncodedPwdResult} for password database entries.
 * <p>
 * Implementations must be thread-safe. Annotate operation overrides with {@link TruffleBoundary}
 * as described by {@link PosixSupport}. Inputs, including buffers and path bytes, are borrowed for
 * the duration of the call. Submit blocking work once, then use {@link #await(Pending)} if the
 * result is pending. Only the calling thread may interact with Python or its context.
 * <p>
 * The embedder owns the implementation and its resources. Use a separate instance for each
 * context unless the implementation explicitly supports sharing. Keep it alive through context
 * close, including finalizers.
 * <p>
 * Truffle may discard a patched preinitialized context when another language rejects its patch.
 * In that case GraalPy detaches the discarded context's signal sink and calls {@link #setEnv}
 * again for the replacement context. Keep the host usable across this transition. The initializer
 * delivers one {@link #contextClosed()} call when the replacement closes or initialization fails.
 */
public abstract class ElidePosixSupport extends EncodedPosixSupport {
    /**
     * Identity fields the host guarantees are stable until explicitly invalidated. A value of -1
     * requests a live query for that field. The single-argument constructor caches only the PID.
     * The parent PID and supplementary groups always remain live.
     */
    public record Identity(long pid, long uid, long euid, long gid, long egid) {
        static final Identity DYNAMIC = new Identity(-1);

        public Identity(long pid) {
            this(pid, -1, -1, -1, -1);
        }

        public Identity {
            if (pid < -1 || uid < -1 || euid < -1 || gid < -1 || egid < -1) {
                throw new IllegalArgumentException("Identity fields must be nonnegative or -1");
            }
        }
    }

    private final AssumedValue<Identity> identity = new AssumedValue<>("Python POSIX identity", Identity.DYNAMIC);

    /**
     * Publish a snapshot without a syscall or a Truffle boundary on subsequent identity reads.
     * Leave fields dynamic unless the host controls all changes, including native code, fork and
     * credential transitions. Quiesce guest execution and invalidate before any such change.
     * Shared implementations share this snapshot.
     */
    @TruffleBoundary
    public final void setStableIdentity(Identity snapshot) {
        identity.set(Objects.requireNonNull(snapshot));
    }

    /** Invalidate compiled users of the snapshot and resume live queries. */
    @TruffleBoundary
    public final void invalidateIdentity() {
        identity.set(Identity.DYNAMIC);
    }

    final Identity identity() {
        return identity.get();
    }

    /** Truffle permissions at context initialization. File access can be to a custom filesystem. */
    public record Access(boolean nativeAccess, boolean fileIO, boolean socketIO, boolean createProcess) {
    }

    /**
     * Called once before the first operation. Override only if the implementation itself enforces
     * the host policy, including any custom filesystem, descriptor, network and process restrictions.
     * These flags alone do not describe the host's policy.
     */
    public boolean acceptsAccess(Access access) {
        return access.nativeAccess() && access.fileIO() && access.socketIO() && access.createProcess();
    }

    /**
     * Opt all Python-created threads into virtual threads. The embedding thread is chosen by the
     * caller. Native extensions also require {@link #nativeThreadFactory()}.
     */
    public boolean useVirtualThreads() {
        return false;
    }

    /**
     * Opt in to native extension support on virtual threads. Called once per binding. Return a
     * factory creating a fresh, unstarted, dedicated platform thread for each supplied task.
     * The host must never reuse that thread or run the task inline. GraalPy starts it lazily,
     * owns its native TLS and drains outstanding calls before teardown. Returning null retains
     * the default rejection of native extensions in virtual-thread contexts.
     */
    public ThreadFactory nativeThreadFactory() {
        return null;
    }

    @Override
    @TruffleBoundary
    public final TruffleString getBackend() {
        return PythonOptions.T_ELIDE;
    }

    /** Return a stable feature set for the lifetime of this context. */
    @Override
    @TruffleBoundary
    public abstract Capabilities getCapabilities();

    /** Called without the GIL. An explicitly configured {@link org.graalvm.polyglot.GuestClock} takes precedence. */
    @TruffleBoundary
    public abstract void sleepNanos(long nanos);

    public record ResourceLimit(long soft, long hard) {
    }

    /** Uses GraalPy's exported resource.RLIMIT_* IDs and Long.MAX_VALUE for RLIM_INFINITY. */
    @TruffleBoundary
    public abstract ResourceLimit getrlimit(int resource) throws PosixException;

    /** Page size in bytes, stable for the lifetime of the context. */
    @TruffleBoundary
    public abstract int getPageSize();

    public record LoadAverage(double one, double five, double fifteen) {
    }

    /** Run queue averages over the last one, five and fifteen minutes. */
    @TruffleBoundary
    public abstract LoadAverage getloadavg() throws PosixException;

    /** Number of logical CPUs, unless explicitly overridden by python.CpuCount. */
    @TruffleBoundary
    public abstract int cpuCount();

    /** Fill the entire buffer with cryptographically secure random bytes or throw an error. */
    @TruffleBoundary
    public abstract void urandom(byte[] target) throws PosixException;

    public enum SignalDelivery {
        DEFAULT, IGNORED, QUEUED, INVALID, CLOSED
    }

    @FunctionalInterface
    public interface SignalSink {
        /**
         * May be called on any host thread. Queues a Python handler and writes the configured
         * wakeup byte without entering Python. The host decides how to handle DEFAULT.
         */
        SignalDelivery deliver(int signum);
    }

    /**
     * Register the signal sink for one live context. Shared hosts must use sink identity.
     * Do not throw or enter Python. Hosts without an external signal source can leave this empty.
     */
    @TruffleBoundary
    public void attachSignals(SignalSink sink) {
    }

    /**
     * Report a change in the signals to route to this sink. A Python callable or SIG_IGN
     * requests delivery ({@code handled == true}). Restoring SIG_DFL releases it. Replacing
     * one non-default disposition with another does not change routing.
     * <p>
     * Called after {@link #attachSignals} for initial handlers and before {@link #detachSignals}
     * to release remaining signals. Track each sink by identity. Do not throw or enter Python.
     */
    @TruffleBoundary
    public void handlerChanged(SignalSink sink, int signum, boolean handled) {
    }

    /**
     * Simulate a signal for _thread.interrupt_main without signalling the process. Hosts can
     * override this to wake a blocked main thread after the sink reports QUEUED. Deliver only
     * to the supplied context and never apply an OS default disposition.
     */
    @TruffleBoundary
    public void raiseLocalSignal(SignalSink sink, int signum) {
        sink.deliver(signum);
    }

    /** Unregister this context's signal sink. Do not throw or enter Python. */
    @TruffleBoundary
    public void detachSignals(SignalSink sink) {
    }

    /**
     * Release this context's host resources. Called once on disposal after signal detachment,
     * including cancellation and initialization failures once {@link #setEnv} has been entered.
     * Shared hosts must keep resources needed by other contexts alive. Do not throw or enter Python.
     */
    @TruffleBoundary
    public void contextClosed() {
    }

    /** Called on the signal dispatcher outside Python. Must be nonblocking and return 0 or errno. */
    @Override
    @TruffleBoundary
    public abstract int writeSignalWakeupByte(int fd, byte value);

    /** A submitted operation. The embedder can implement this on its existing completion slot. */
    public interface Pending {
        /**
         * Await the same operation on each call. Throw InterruptedException on interruption so
         * Truffle can run safepoint actions. Normal return publishes the result and ends all native
         * access to borrowed buffers.
         */
        void await() throws InterruptedException;

        /**
         * Called if the wait is unwound, for example during context cancellation. Cancel the
         * operation or wait for completion. Do not return until the host has stopped accessing
         * borrowed data. Must not throw or re-enter Python.
         */
        void cancelAndDrain();
    }

    /**
     * Wait for an already submitted request from an entered Python thread. Releases the GIL if
     * held and lets Truffle interrupt the wait without repeating the syscall. No future, argument
     * array or boxed result is required. For synchronous completions simply return the result.
     */
    @TruffleBoundary
    public static void await(Pending pending) {
        Objects.requireNonNull(pending);
        GilNode gil = GilNode.getUncached();
        PythonContext context = PythonContext.get(gil);
        boolean released = gil.tryRelease();
        try {
            TruffleSafepoint.setBlockedThreadInterruptible(gil, Pending::await, pending);
        } catch (RuntimeException | Error ex) {
            pending.cancelAndDrain();
            throw ex;
        } finally {
            if (released) {
                gil.acquire(context);
            }
        }
    }

    /** Build and initialize Python with this context's complete POSIX implementation. */
    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    public static Context createContext(Context.Builder builder, ElidePosixSupport backend) {
        return createContext(builder, backend, Context.Builder::build);
    }

    /**
     * Compose with another initializer such as {@code clock::createContext}. The function must
     * build a fresh context from the supplied builder on this thread.
     */
    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    public static Context createContext(Context.Builder builder, ElidePosixSupport backend, Function<Context.Builder, Context> create) {
        Objects.requireNonNull(backend);
        builder.option("python.PosixModuleBackend", "elide");
        return PythonContext.createContextWithHost(() -> create.apply(builder), backend);
    }
}
