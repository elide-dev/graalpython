/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.test.interop;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.proxy.ProxyExecutable;

import com.oracle.graal.python.runtime.ElidePosixSupport;

/**
 * Run each mode in a fresh JVM or native executable on Linux with python-resources on the
 * classpath. This test loads the process-wide native C API, so it must run outside shared JUnit.
 */
public final class ElideNativeAffinity {
    private static final String INITIALIZE = """
                    import sys, _imp, _thread, _contextvars
                    def load(name):
                        # The synthetic POSIX host has no directory listings.
                        class Spec: pass
                        Spec.name = name
                        Spec.origin = sys.path[-1] + '/' + name + _imp.extension_suffixes()[0]
                        module = _imp.create_dynamic(Spec())
                        sys.modules[name] = module
                        _imp.exec_dynamic(module)
                        return module
                    ffi = load('_ctypes')
                    capi = load('_testcapi')
                    libc = ffi.dlopen(None)
                    gettid = ffi.dlsym(libc, 'gettid')
                    def native_id():
                        return ffi.call_function(gettid, ())
                    """;

    private static final String CALLBACKS = """
                    local = _thread._local()
                    def worker():
                        ident = _thread.get_ident()
                        native = native_id()
                        local.value = ident
                        var = _contextvars.ContextVar('logical')
                        var.set(ident)
                        lock = _thread.RLock()
                        def callback():
                            assert not is_virtual()
                            assert _thread.get_ident() == var.get() == local.value == ident
                            assert native_id() == native
                            assert lock.acquire(False)
                            lock.release()
                            assert _imp.lock_held()
                            _imp.acquire_lock()
                            _imp.release_lock()
                            return ident
                        capi.gilstate_ensure_release()
                        for _ in range(2):
                            with lock:
                                _imp.acquire_lock()
                                try:
                                    assert capi.pycfunction_call(callback, (), {}) == ident
                                finally:
                                    _imp.release_lock()
                            assert native_id() == native
                        return native
                    original = worker()
                    results = []
                    def run():
                        assert is_virtual()
                        results.append(worker())
                    handles = [_thread.start_joinable_thread(run, daemon=False) for _ in range(4)]
                    for handle in handles:
                        handle.join(20)
                    assert len(results) == 4 and original not in results
                    """;

    private ElideNativeAffinity() {
    }

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        String script = switch (mode) {
            case "virtual", "platform" -> CALLBACKS;
            case "cancel" -> """
                            sleep = ffi.dlsym(libc, 'usleep')
                            ready()
                            ffi.call_function(sleep, (900000,))
                            raise AssertionError('expected cancellation')
                            """;
            case "callback" -> """
                            def callback():
                                ready()
                                while True: pass
                            capi.pycfunction_call(callback, (), {})
                            """;
            default -> throw new IllegalArgumentException(mode);
        };
        List<Thread> workers = new CopyOnWriteArrayList<>();
        TestElidePosixSupport host = new TestElidePosixSupport() {
            @Override
            public boolean useVirtualThreads() {
                return true;
            }

            @Override
            public ThreadFactory nativeThreadFactory() {
                return task -> {
                    Thread thread = Thread.ofPlatform().daemon().unstarted(task);
                    workers.add(thread);
                    return thread;
                };
            }
        };
        Context.Builder builder = Context.newBuilder("python").allowAllAccess(true).allowExperimentalOptions(true).option("python.WarnExperimentalFeatures", "false");
        Context context = ElidePosixSupport.createContext(builder, host);
        CountDownLatch ready = new CountDownLatch(1);
        context.getBindings("python").putMember("ready", (ProxyExecutable) values -> {
            ready.countDown();
            return null;
        });
        context.getBindings("python").putMember("is_virtual", (ProxyExecutable) values -> Thread.currentThread().isVirtual());
        boolean platform = mode.equals("platform");
        FutureTask<Void> task = new FutureTask<>(() -> {
            context.eval("python", "assert is_virtual() == " + (platform ? "False" : "True"));
            if (!workers.isEmpty()) {
                throw new AssertionError("Premature native worker creation");
            }
            context.eval("python", INITIALIZE + script);
            return null;
        });
        if (platform) {
            task.run();
        } else {
            Thread.startVirtualThread(task);
        }
        if (mode.equals("cancel") || mode.equals("callback")) {
            if (!ready.await(30, TimeUnit.SECONDS)) {
                throw new AssertionError("Did not reach native call");
            }
            Thread.sleep(100);
            context.close(true);
            try {
                task.get(10, TimeUnit.SECONDS);
                throw new AssertionError("Cancellation lost");
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof PolyglotException pe && pe.isCancelled())) {
                    throw e;
                }
            }
        } else {
            task.get(45, TimeUnit.SECONDS);
            for (Thread worker : workers) {
                worker.join(5000);
                if (worker.isAlive()) {
                    throw new AssertionError("Worker survived its owner");
                }
            }
            context.close();
        }
        int expected = platform ? 4 : mode.equals("virtual") ? 5 : 1;
        for (Thread worker : workers) {
            if (worker.isAlive()) {
                throw new AssertionError("Active worker after context shutdown");
            }
        }
        if (workers.size() != expected) {
            throw new AssertionError(workers);
        }
        System.out.println("Native affinity passed " + mode);
    }
}
