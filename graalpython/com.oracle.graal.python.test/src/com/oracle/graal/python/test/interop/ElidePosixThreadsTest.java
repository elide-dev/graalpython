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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assume.assumeFalse;

import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.Test;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

public class ElidePosixThreadsTest {

    @Test
    public void daemonShutdownBypassesPythonHandlers() {
        assumeFalse(File.separatorChar == '\\');
        for (String catchAll : new String[]{"false", "true"}) {
            // A host query records entry even after shutdown has made Python output unavailable.
            AtomicBoolean entered = new AtomicBoolean();
            TestElidePosixSupport host = new TestElidePosixSupport() {
                @Override
                @TruffleBoundary
                public ResourceLimit getrlimit(int resource) {
                    entered.set(true);
                    return new ResourceLimit(0, 0);
                }
            };
            Context.Builder builder = Context.newBuilder("python").allowAllAccess(true).allowExperimentalOptions(true).option("python.CatchAllExceptions", catchAll);
            try (Context context = ElidePosixSupport.createContext(builder, host)) {
                context.eval("python", """
                                import _thread, resource
                                ready = _thread.allocate_lock()
                                ready.acquire()
                                blocker = _thread.allocate_lock()
                                blocker.acquire()
                                def wait():
                                    try:
                                        ready.release()
                                        blocker.acquire()
                                    except BaseException:
                                        resource.getrlimit(1)
                                    finally:
                                        resource.getrlimit(2)
                                _thread.start_new_thread(wait, ())
                                assert ready.acquire(timeout=10)
                                """);
            }
            assertFalse("Python handler ran with CatchAllExceptions=" + catchAll, entered.get());
        }
    }

    @Test
    public void virtualEmbedderPreventsNativeInitializationWhileAlive() throws Exception {
        // The host creates ordinary platform workers. The embedder can still enter on a virtual
        // thread, whose native TLS would belong to a carrier that can change at any time.
        try (Context context = ElidePosixSupport.createContext(Context.newBuilder("python").allowAllAccess(true), new TestElidePosixSupport())) {
            context.eval("python", """
                            import _imp
                            class Spec:
                                name = 'virtual_embedder_probe'
                                origin = 'virtual_embedder_probe.so'
                            """);
            CompletableFuture<Void> attached = new CompletableFuture<>();
            CompletableFuture<Void> release = new CompletableFuture<>();
            Thread embedder = Thread.startVirtualThread(() -> {
                try {
                    context.eval("python", """
                                    try:
                                        _imp.create_dynamic(Spec())
                                    except SystemError as e:
                                        assert 'Java virtual threads' in str(e), str(e)
                                    else:
                                        raise AssertionError('native import on a virtual thread succeeded')
                                    """);
                    attached.complete(null);
                    release.join();
                } catch (Throwable t) {
                    attached.completeExceptionally(t);
                }
            });
            try {
                attached.get(30, TimeUnit.SECONDS);
                // Leaving a context does not detach a live thread. Even a platform caller must
                // reject initialization while the virtual embedder can re-enter.
                context.eval("python", """
                                try:
                                    _imp.create_dynamic(Spec())
                                except ImportError as e:
                                    assert 'virtual thread is attached' in str(e), str(e)
                                else:
                                    raise AssertionError('native import with a live virtual embedder succeeded')
                                """);
            } finally {
                release.complete(null);
                embedder.join();
            }
            // Preserve the process-wide native library slot for other tests. A subsequent
            // platform-thread import must still be able to start initialization.
            context.enter();
            try {
                assertEquals(PythonContext.CApiState.UNINITIALIZED, PythonContext.get(null).getCApiState());
            } finally {
                context.leave();
            }
        }
    }

    @Test
    public void guestThreadsOptInPerContext() {
        checkWorkers(new TestElidePosixSupport(), false);
        checkWorkers(new TestElidePosixSupport() {
            @Override
            public boolean useVirtualThreads() {
                return true;
            }
        }, true);
    }

    private static void checkWorkers(ElidePosixSupport host, boolean virtual) {
        try (Context context = ElidePosixSupport.createContext(Context.newBuilder("python").allowAllAccess(true), host)) {
            context.getBindings("python").putMember("is_virtual", (ProxyExecutable) args -> Thread.currentThread().isVirtual());
            assertEquals(Thread.currentThread().isVirtual(), context.eval("python", "is_virtual()").asBoolean());
            context.eval("python", """
                            import _thread
                            results = []
                            def work():
                                results.append(is_virtual())
                            worker = _thread.start_joinable_thread(work, daemon=False)
                            worker.join(10)
                            assert worker.is_done()
                            done = _thread.allocate_lock()
                            done.acquire()
                            def detached():
                                work()
                                done.release()
                            _thread.start_new_thread(detached, ())
                            assert done.acquire(timeout=10)
                            """);
            assertEquals(virtual, context.eval("python", "results[0]").asBoolean());
            assertEquals(virtual, context.eval("python", "results[1]").asBoolean());
            if (virtual) {
                // Initialization would install native TLS on all workers even if the caller is a
                // platform thread. Reject it before accessing the library or changing C API state.
                context.eval("python", """
                                import _imp
                                class Spec:
                                    name = 'virtual_thread_probe'
                                    origin = 'virtual_thread_probe.so'
                                for _ in range(2):
                                    try:
                                        _imp.create_dynamic(Spec())
                                    except ImportError as e:
                                        assert 'useVirtualThreads()' in str(e), str(e)
                                    else:
                                        raise AssertionError('native import was accepted')
                                """);
            }
        }
    }
}
