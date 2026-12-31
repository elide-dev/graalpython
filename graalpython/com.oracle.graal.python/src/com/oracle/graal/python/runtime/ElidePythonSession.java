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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.function.Supplier;

import org.graalvm.polyglot.Context;

import com.oracle.truffle.api.TruffleContext;

/**
 * One platform-thread owner for a Python context that may load native extensions. Callers can
 * wait on virtual threads without entering the guest or borrowing the owner's native thread
 * state. Use try-with-resources and keep guest values, callbacks and child contexts on the owner.
 */
@SuppressWarnings("TruffleHostInterop") // This embedding adapter owns the host Context and its lifetime.
public final class ElidePythonSession implements AutoCloseable {
    private final ExecutorService turns = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("GraalPy session").factory());
    private volatile Thread owner;
    private volatile TruffleContext parent;
    private Context python;
    private TruffleContext js;
    private Future<?> closing;
    private int depth;

    private ElidePythonSession() {
    }

    /**
     * Invoke the factory once on the owner. Supply a fresh, unentered context with Python
     * permitted. For nested JavaScript permit JS too, but leave its initialization to the child.
     * If using {@link ElidePosixSupport}, leave Python-created workers on platform threads.
     */
    public static ElidePythonSession open(Supplier<Context> factory) {
        Objects.requireNonNull(factory);
        ElidePythonSession session = new ElidePythonSession();
        try {
            await(session.turns.submit(() -> {
                session.owner = Thread.currentThread();
                session.python = Objects.requireNonNull(factory.get());
                session.python.initialize("python");
                session.python.enter();
                try {
                    PythonContext context = PythonContext.get(null);
                    session.parent = context.getEnv().getContext();
                    if (context.useHostVirtualThreads()) {
                        throw new IllegalArgumentException("Native Python sessions require platform-thread Python workers");
                    }
                } finally {
                    session.python.leave();
                }
            }));
            return session;
        } catch (RuntimeException | Error failure) {
            try {
                session.close();
            } catch (RuntimeException | Error closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /**
     * Run one turn with Python entered. A reentrant callback runs inline, even when a close
     * request is queued behind the current turn. Return detached host data to other threads.
     * An interrupted waiter still waits for native code to return and retains its interrupt.
     */
    public <T> T call(Function<Context, T> action) {
        Objects.requireNonNull(action);
        if (Thread.currentThread() == owner) {
            if (depth == 0) {
                throw new IllegalStateException("Cannot start a turn during session teardown");
            }
            return enter(action);
        }
        checkCanWait();
        Future<T> result;
        synchronized (this) {
            if (closing != null) {
                throw new IllegalStateException("Python session is closing");
            }
            result = turns.submit(() -> enter(action));
        }
        return await(result);
    }

    private void checkCanWait() {
        // A Python worker may hold the GIL or be joined by the owner. Waiting for another
        // turn on the owner from that worker could deadlock both threads.
        TruffleContext context = parent;
        if (context != null && context.isActive()) {
            throw new IllegalStateException("A Python worker cannot wait for its session owner");
        }
    }

    private <T> T enter(Function<Context, T> action) {
        python.enter();
        try {
            depth++;
            return action.apply(python);
        } finally {
            depth--;
            python.leave();
        }
    }

    /**
     * Return the session's lazy JS child during a call. Use {@link TruffleContext#evalPublic}
     * to evaluate JS while Python is entered. The session owns the child's lifetime.
     */
    public TruffleContext javaScript() {
        if (Thread.currentThread() != owner || depth == 0 || !parent.isEntered()) {
            throw new IllegalStateException("Access the JS child inside a Python session call");
        }
        if (js == null) {
            // Keep the parent's language evaluation policy. Other privileges stay at the
            // inner context defaults. Never initialize Python again in the child.
            js = PythonContext.get(null).getEnv().newInnerContextBuilder("js").allowPolyglotAccess(true).initializeCreatorContext(false).build();
        }
        return js;
    }

    /**
     * Reject new turns, drain accepted work and close on the owner. A callback may request
     * close without waiting for itself. An external caller can then await teardown by closing
     * again. This cannot forcibly stop a blocking native call.
     */
    @Override
    public void close() {
        if (Thread.currentThread() != owner) {
            checkCanWait();
        }
        Future<?> result;
        synchronized (this) {
            if (closing == null) {
                closing = turns.submit(this::closeOnOwner);
                turns.shutdown();
            }
            result = closing;
        }
        if (Thread.currentThread() != owner) {
            await(result);
        }
    }

    private void closeOnOwner() {
        if (python != null) {
            try (Context context = python) {
                if (js != null && !js.isClosed()) {
                    context.enter();
                    try {
                        js.close();
                    } finally {
                        context.leave();
                    }
                }
            } finally {
                js = null;
                python = null;
                parent = null;
            }
        }
    }

    private static <T> T await(Future<T> result) {
        boolean interrupted = false;
        try {
            for (;;) {
                try {
                    return result.get();
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof RuntimeException exception) {
                        throw exception;
                    }
                    if (cause instanceof Error error) {
                        throw error;
                    }
                    throw new IllegalStateException(cause);
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
