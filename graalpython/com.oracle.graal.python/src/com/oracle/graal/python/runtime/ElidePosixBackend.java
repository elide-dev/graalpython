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

import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import org.graalvm.polyglot.Context;

/**
 * Asynchronous host descriptor I/O for unrestricted Python contexts. Other POSIX operations use
 * GraalPy's native backend. This interface does not enforce filesystem, process, or network policy.
 * <p>
 * Implementations must be thread-safe, submit promptly without entering Python, and complete each
 * operation exactly once with the byte count or a negative host errno. A short transfer is valid.
 * Completion publishes all changes to the supplied array and ends the host's access to it, including
 * on cancellation. A failed submission or exceptional completion is reported as EIO.
 */
public interface ElidePosixBackend {
    /**
     * Called after a successful dup, dup2, or F_DUPFD operation. Replace any existing target
     * binding with the source binding, including when the source has no binding. Implementations
     * must be thread-safe, must not throw, and must not enter Python.
     */
    default void onDup(int source, int target) {
    }

    /** Drop a binding after close succeeds. Same callback requirements as {@link #onDup}. */
    default void onClose(int fd) {
    }

    /**
     * True for a redirected host output stream, including its duplicates. It reports a blocking
     * pipe and is always writable. Its underlying process descriptor is ignored by select and poll.
     * Same callback requirements as {@link #onDup}.
     */
    default boolean isRedirectedStream(int fd) {
        return false;
    }

    /**
     * Opt into capturing child output for redirected streams. Called once when the backend is
     * attached. Returning null preserves native child descriptor inheritance.
     */
    default ChildProcesses childProcesses() {
        return null;
    }

    /** Host operations for a redirected child. Callbacks must be thread-safe and never enter Python. */
    interface ChildProcesses {
        /**
         * Start draining a POSIX child pipe into the current binding of sourceFd. Duplicate the
         * borrowed reader to a descriptor above 2 with close-on-exec before returning. The host
         * owns the duplicate and a snapshot of the binding, even if the guest later closes or
         * replaces sourceFd. Drain concurrently and release resources on EOF or host shutdown.
         * Clean up before throwing if submission fails. A failed submission aborts the launch
         * with EIO.
         * <p>
         * Return a non-null completion callback. GraalPy invokes it once after reaping the child
         * or abandoning the launch, or when disposing a context with outstanding captures. Before
         * returning, flush any pending output and close the duplicate. Do not wait for a running
         * child or descendants that hold the pipe open. This also applies to successful nonblocking
         * waits. Report sink errors in the host and keep draining or close the reader so the
         * child cannot block. The completion callback must not throw.
         */
        Runnable capture(int sourceFd, int reader);

        /**
         * Execute a redirected os.system command. The private copy contains the original bytes
         * without a terminator (UTF-16LE on Windows). Snapshot the indicated bindings, preserve
         * other descriptor inheritance and use the platform shell and environment. Complete after
         * reaping and draining with the native system result (raw wait status on POSIX), or -1 on
         * failure. GraalPy waits through interruption. The host owns cancellation and cleanup.
         */
        CompletionStage<Integer> system(byte[] command, boolean captureStdout, boolean captureStderr);
    }

    /** Read up to target.length bytes from the host descriptor. Zero indicates EOF. */
    CompletionStage<Integer> read(int fd, byte[] target);

    /** Write up to source.length bytes to the host descriptor. The array is a private snapshot. */
    CompletionStage<Integer> write(int fd, byte[] source);

    /**
     * Select the elide POSIX backend and initialize Python with this adapter. The caller owns the
     * returned context and the adapter. Requires native access and unrestricted I/O and processes.
     */
    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    default Context createContext(Context.Builder builder) {
        return createContext(builder, Context.Builder::build);
    }

    /**
     * Compose with another language's context initializer. The supplied function must build and
     * return the configured context on this thread.
     */
    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    default Context createContext(Context.Builder builder, Function<Context.Builder, Context> create) {
        builder.option("python.PosixModuleBackend", "elide");
        return PythonContext.createContextWithBackend(() -> create.apply(builder), this);
    }
}
