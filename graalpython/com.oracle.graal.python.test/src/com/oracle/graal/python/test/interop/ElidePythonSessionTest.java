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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.Test;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.graal.python.runtime.ElidePythonSession;

public class ElidePythonSessionTest {
    private static Context create(ElidePosixSupport host) {
        return ElidePosixSupport.createContext(Context.newBuilder("python").allowAllAccess(true), host);
    }

    @Test
    public void virtualCallersAndInlineReentry() throws Exception {
        AtomicReference<Thread> created = new AtomicReference<>();
        AtomicReference<Thread> closedOn = new AtomicReference<>();
        TestElidePosixSupport host = new TestElidePosixSupport() {
            @Override
            public void contextClosed() {
                closedOn.set(Thread.currentThread());
            }
        };
        FutureTask<ElidePythonSession> open = new FutureTask<>(() -> ElidePythonSession.open(() -> {
            created.set(Thread.currentThread());
            return create(host);
        }));
        Thread.startVirtualThread(open);
        ElidePythonSession session = open.get(30, TimeUnit.SECONDS);
        try (session) {
            assertFalse(created.get().isVirtual());
            assertThrows(IllegalStateException.class, session::javaScript);
            session.call(context -> {
                assertSame(created.get(), Thread.currentThread());
                context.getBindings("python").putMember("again", (ProxyExecutable) args -> session.call(parent -> {
                    assertSame(created.get(), Thread.currentThread());
                    return parent.eval("python", "cookie + 2").asInt();
                }));
                context.eval("python", "import _thread\ncookie = 40\nidentity = _thread.get_ident()");
                return null;
            });
            FutureTask<Integer> work = new FutureTask<>(() -> session.call(context -> {
                assertSame(created.get(), Thread.currentThread());
                return context.eval("python", "assert identity == _thread.get_ident()\nagain()").asInt();
            }));
            Thread.startVirtualThread(work);
            assertEquals(42, work.get(30, TimeUnit.SECONDS).intValue());
            assertThrows(PolyglotException.class, () -> session.call(context -> context.eval("python", "1 / 0")));
            assertSame(created.get(), session.call(context -> Thread.currentThread()));
        }
        assertSame(created.get(), closedOn.get());
        assertThrows(IllegalStateException.class, () -> session.call(context -> 1));
        session.close();
    }

    @Test
    @SuppressWarnings("try")
    public void closeInCallbackAndInterruptedWaiterDrainTheTurn() throws Exception {
        try (ElidePythonSession session = ElidePythonSession.open(() -> create(new TestElidePosixSupport()))) {
            CountDownLatch started = new CountDownLatch(1);
            CompletableFuture<Void> release = new CompletableFuture<>();
            FutureTask<Boolean> waiting = new FutureTask<>(() -> {
                int result = session.call(context -> {
                    session.close();
                    started.countDown();
                    release.join();
                    return session.call(parent -> parent.eval("python", "6 * 7").asInt());
                });
                return result == 42 && Thread.currentThread().isInterrupted();
            });
            Thread caller = Thread.startVirtualThread(waiting);
            try {
                assertTrue(started.await(30, TimeUnit.SECONDS));
                caller.interrupt();
                assertThrows(IllegalStateException.class, () -> session.call(context -> 0));
                assertFalse(waiting.isDone());
            } finally {
                release.complete(null);
            }
            assertTrue(waiting.get(30, TimeUnit.SECONDS));
        }
    }

    @Test
    public void workerCannotWaitForItsOwnJoin() throws Exception {
        ElidePythonSession session = ElidePythonSession.open(() -> create(new TestElidePosixSupport()));
        FutureTask<Integer> work = new FutureTask<>(() -> session.call(context -> {
            context.getBindings("python").putMember("worker", (ProxyExecutable) args -> {
                assertThrows(IllegalStateException.class, () -> session.call(parent -> 0));
                assertThrows(IllegalStateException.class, session::close);
                return 42;
            });
            context.eval("python", """
                            import _thread
                            results = []
                            t = _thread.start_joinable_thread(lambda: results.append(worker()), daemon=False)
                            t.join(10)
                            assert t.is_done()
                            """);
            return context.eval("python", "results[0]").asInt();
        }));
        Thread.startVirtualThread(work);
        try {
            assertEquals(42, work.get(30, TimeUnit.SECONDS).intValue());
            assertEquals(43, session.call(context -> context.eval("python", "results[0]+1").asInt()).intValue());
        } finally {
            if (work.isDone()) {
                session.close();
            }
        }
    }

    @Test
    public void failedOpenClosesIncompatibleContext() {
        AtomicReference<Thread> closedOn = new AtomicReference<>();
        TestElidePosixSupport host = new TestElidePosixSupport() {
            @Override
            public boolean useVirtualThreads() {
                return true;
            }

            @Override
            public void contextClosed() {
                closedOn.set(Thread.currentThread());
            }
        };
        assertThrows(IllegalArgumentException.class, () -> ElidePythonSession.open(() -> create(host)));
        assertFalse(closedOn.get().isVirtual());
        IllegalStateException failure = new IllegalStateException();
        assertSame(failure, assertThrows(IllegalStateException.class, () -> ElidePythonSession.open(() -> {
            throw failure;
        })));
    }
}
