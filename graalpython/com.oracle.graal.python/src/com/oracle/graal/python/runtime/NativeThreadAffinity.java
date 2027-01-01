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

import java.lang.ref.WeakReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.AbstractQueuedSynchronizer;

import com.oracle.graal.python.runtime.PythonContext.PythonThreadState;
import com.oracle.truffle.api.TruffleContext;
import com.oracle.truffle.api.TruffleSafepoint;

/**
 * One host-created platform thread per virtual Python thread that uses native extensions. The
 * virtual thread leaves the context and waits outside it while its twin executes native code.
 * The twin enters the same context with the caller's Python state. Reentrant calls from C are
 * already on a platform thread and do not cross the queue again.
 */
public final class NativeThreadAffinity {
    // Scoped worker-thread handoff set before TruffleContext.enter() and cleared in finally.
    @SuppressWarnings("TruffleStaticContextState")
    private static final ThreadLocal<NativeThreadAffinity> CURRENT = new ThreadLocal<>();
    private final WeakReference<Thread> owner;
    private final PythonContext context;
    private final PythonThreadState state;
    private final Thread worker;
    private final ArrayBlockingQueue<Request<?>> requests = new ArrayBlockingQueue<>(1);
    private volatile boolean closed;
    private ThreadDeath cancellation;

    /**
     * A Truffle cancellation must never escape an FFM upcall. Finish unwinding the C stack
     * before forwarding the cancellation to the owner, even if the extension clears PyErr.
     */
    public static void deferCancellation(ThreadDeath failure) {
        NativeThreadAffinity twin = CURRENT.get();
        if (twin == null || twin.context != PythonContext.get(null)) {
            throw failure;
        }
        twin.cancellation = failure;
        twin.context.ensureGilAfterFailure();
    }

    @FunctionalInterface
    public interface Operation<T> {
        T execute() throws Throwable;
    }

    private static final class Request<T> {
        // Keep the binding alive until the worker has returned ownership.
        final NativeThreadAffinity binding;
        final Operation<T> operation;
        final CountDownLatch done = new CountDownLatch(1);
        T result;
        Throwable failure;

        Request(NativeThreadAffinity binding, Operation<T> operation) {
            this.binding = binding;
            this.operation = operation;
        }
    }

    NativeThreadAffinity(PythonContext context, PythonThreadState state, ThreadFactory factory) {
        this.context = context;
        this.state = state;
        owner = new WeakReference<>(Thread.currentThread());
        WeakReference<NativeThreadAffinity> binding = new WeakReference<>(this);
        ArrayBlockingQueue<Request<?>> queue = requests;
        worker = factory.newThread(() -> run(binding, queue));
        if (worker == null || worker.isVirtual() || worker.getState() != Thread.State.NEW) {
            throw new IllegalStateException("Native Python calls require a new dedicated platform thread");
        }
        worker.start();
    }

    static PythonThreadState attachedState(PythonContext context, Thread thread) {
        NativeThreadAffinity twin = CURRENT.get();
        return twin != null && twin.context == context && twin.worker == thread ? twin.state : null;
    }

    public static Thread logicalThread() {
        NativeThreadAffinity twin = CURRENT.get();
        return twin != null && twin.context == PythonContext.get(null) ? twin.owner.get() : Thread.currentThread();
    }

    // An idle host thread must not keep an abandoned Python context or its owner alive.
    private static boolean active(WeakReference<NativeThreadAffinity> binding) {
        NativeThreadAffinity twin = binding.get();
        if (twin == null) {
            return false;
        }
        Thread thread = twin.owner.get();
        return !twin.requests.isEmpty() || (!twin.closed && thread != null && thread.isAlive());
    }

    private static void run(WeakReference<NativeThreadAffinity> binding, ArrayBlockingQueue<Request<?>> queue) {
        while (active(binding)) {
            try {
                Request<?> request = queue.poll(1, TimeUnit.SECONDS);
                if (request != null) {
                    NativeThreadAffinity twin = request.binding;
                    CURRENT.set(twin);
                    try {
                        twin.execute(request);
                    } finally {
                        CURRENT.remove();
                    }
                }
            } catch (InterruptedException ignored) {
                // Recheck shutdown. A cancelled call can leave the interrupt flag set.
            }
        }
    }

    private <T> void execute(Request<T> request) {
        try {
            TruffleContext truffle = context.getEnv().getContext();
            Object previous = truffle.enter(null);
            try {
                if (context.getCApiState() == PythonContext.CApiState.INITIALIZED && !state.isNativeThreadStateInitialized()) {
                    context.initializeNativeThreadState(state);
                }
                request.result = request.operation.execute();
            } finally {
                truffle.leave(null, previous);
            }
        } catch (Throwable failure) {
            request.failure = failure;
        } finally {
            if (cancellation != null) {
                request.failure = cancellation;
                cancellation = null;
            }
            context.transferGil(owner.get());
            request.done.countDown();
        }
    }

    <T> T invoke(Operation<T> operation) throws Throwable {
        if (closed || !worker.isAlive() || owner.get() != Thread.currentThread()) {
            throw new IllegalStateException("Inactive Python native thread");
        }
        Request<T> request = new Request<>(this, operation);
        context.getEnv().getContext().leaveAndEnter(null, TruffleSafepoint.Interrupter.THREAD_INTERRUPT, this::dispatch, request);
        if (request.failure != null) {
            throw request.failure;
        }
        return request.result;
    }

    private Void dispatch(Request<?> request) {
        synchronized (requests) {
            if (closed) {
                throw new IllegalStateException("Closed Python native thread");
            }
            context.transferGil(worker);
            requests.add(request);
        }
        boolean interrupted = false;
        while (true) {
            try {
                request.done.await();
                break;
            } catch (InterruptedException ignored) {
                // Never unwind the owner while C still has borrowed arguments or a live callback.
                interrupted = true;
                worker.interrupt();
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    void close() {
        synchronized (requests) {
            closed = true;
        }
        worker.interrupt();
        boolean interrupted = false;
        while (worker != Thread.currentThread() && worker.isAlive()) {
            try {
                worker.join();
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Python RLocks and the import lock follow the logical Python thread, including in callbacks.
     * The GIL is a fair, non-recursive mutex whose physical owner can be handed off without
     * briefly unlocking it. In particular, no third thread may run between preparing native
     * arguments and consuming them. Native PyEval_SaveThread/RestoreThread still unlock/lock.
     */
    static final class Lock extends AbstractQueuedSynchronizer implements PythonContext.PythonLock {
        private static final long serialVersionUID = 1L;

        private final boolean reentrant;

        Lock(boolean reentrant) {
            this.reentrant = reentrant;
        }

        private Thread currentOwner() {
            return reentrant ? logicalThread() : Thread.currentThread();
        }

        @Override
        protected boolean tryAcquire(int unused) {
            if ((reentrant || !hasQueuedPredecessors()) && compareAndSetState(0, 1)) {
                setExclusiveOwnerThread(currentOwner());
                return true;
            }
            if (reentrant && isHeldByCurrentThread()) {
                setState(Math.incrementExact(getState()));
                return true;
            }
            return false;
        }

        @Override
        protected boolean tryRelease(int unused) {
            if (!isHeldByCurrentThread()) {
                throw new IllegalMonitorStateException();
            }
            if (getState() > 1) {
                setState(getState() - 1);
                return false;
            }
            setExclusiveOwnerThread(null);
            setState(0);
            return true;
        }

        void transfer(Thread next) {
            if (isHeldByCurrentThread()) {
                setExclusiveOwnerThread(next);
            }
        }

        @Override
        public Thread getOwner() {
            return getExclusiveOwnerThread();
        }

        @Override
        public boolean isHeldByCurrentThread() {
            return getExclusiveOwnerThread() == currentOwner();
        }

        @Override
        public int getHoldCount() {
            return isHeldByCurrentThread() ? getState() : 0;
        }

        @Override
        public boolean isLocked() {
            return getState() != 0;
        }

        @Override
        public boolean tryLock() {
            return tryAcquire(1);
        }

        @Override
        public boolean tryLock(long timeout, TimeUnit unit) throws InterruptedException {
            return tryAcquireNanos(1, unit.toNanos(timeout));
        }

        @Override
        public void lock() {
            acquire(1);
        }

        @Override
        public void lockInterruptibly() throws InterruptedException {
            acquireInterruptibly(1);
        }

        @Override
        public void unlock() {
            release(1);
        }
    }
}
