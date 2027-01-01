/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.test.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.junit.Test;

import com.oracle.graal.python.runtime.AsyncHandler.AsyncAction;
import com.oracle.graal.python.runtime.AsyncHandler.SharedFinalizer;
import com.oracle.graal.python.runtime.GilNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.PythonOptions;

public class AsyncHandlerTests {
    @Test
    public void testGILReleaseInEachContextOnSharedEngine() {
        assumeTrue(PythonOptions.AUTOMATIC_ASYNC_ACTIONS);
        try (Engine engine = Engine.create();
                        Context first = Context.newBuilder("python").engine(engine).allowCreateThread(true).build();
                        Context second = Context.newBuilder("python").engine(engine).allowCreateThread(true).build()) {
            for (Context context : new Context[]{first, second}) {
                assertTrue(context.eval("python", """
                                import threading, time
                                # Require multiple handoffs so a lucky start cannot hide starvation.
                                request = reply = 0
                                deadline = time.monotonic() + 5
                                def work():
                                    global reply
                                    while reply < 3 and time.monotonic() < deadline:
                                        if request != reply:
                                            reply = request
                                worker = threading.Thread(target=work)
                                worker.start()
                                while reply < 3 and time.monotonic() < deadline:
                                    if request == reply:
                                        request += 1
                                rescheduled = reply == 3
                                worker.join()
                                rescheduled
                                """).asBoolean());
            }
        }
    }

    @Test
    @SuppressWarnings("try")
    public void testGILReleaseAfterOwnerReentersContext() throws Exception {
        assumeTrue(PythonOptions.AUTOMATIC_ASYNC_ACTIONS);
        CountDownLatch missed = new CountDownLatch(1);
        CountDownLatch retried = new CountDownLatch(1);
        Handler trace = new Handler() {
            @Override
            public void publish(LogRecord record) {
                String message = record.getMessage();
                if (message.contains("GilReleaseScheduler") && message.contains("submit")) {
                    if (message.contains("alive=0")) {
                        missed.countDown();
                    } else if (missed.getCount() == 0 && message.contains("alive=1")) {
                        retried.countDown();
                    }
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        try (Context context = Context.newBuilder("python").allowCreateThread(true).allowExperimentalOptions(true).option("engine.TraceThreadLocalActions", "true").logHandler(trace).build()) {
            context.initialize("python");
            CountDownLatch ready = new CountDownLatch(1);
            CountDownLatch start = new CountDownLatch(1);
            FutureTask<Void> worker = new FutureTask<>(() -> {
                context.enter();
                try {
                    ready.countDown();
                    start.await();
                    try (GilNode.UncachedAcquire ignored = GilNode.uncachedAcquire()) {
                        return null;
                    }
                } finally {
                    context.leave();
                }
            });
            context.enter();
            try {
                Thread.startVirtualThread(worker);
                assertTrue(ready.await(10, TimeUnit.SECONDS));
                try (GilNode.UncachedAcquire ignored = GilNode.uncachedAcquire()) {
                    // A native call can temporarily leave the context while retaining the GIL.
                    context.leave();
                    try {
                        start.countDown();
                        assertTrue("Expected a release targeting the absent owner", missed.await(10, TimeUnit.SECONDS));
                    } finally {
                        context.enter();
                    }
                    // Check the request itself, independently of the next guest safepoint.
                    assertTrue("The returning owner never received a retry", retried.await(5, TimeUnit.SECONDS));
                }
            } finally {
                start.countDown();
                context.leave();
            }
            worker.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testNoAsyncActionsPreservesHeldFinalizersUntilContextClose() throws Exception {
        AtomicInteger released = new AtomicInteger();
        Path tempFile = Files.createTempFile("graalpy-noasync-fd-", ".txt");
        Files.writeString(tempFile, "hello");
        try {
            try (Context context = Context.newBuilder("python").allowAllAccess(true).allowExperimentalOptions(true).option("python.NoAsyncActions", "true").build()) {
                context.initialize("python");
                context.enter();
                try {
                    PythonContext pyCtx = PythonContext.get(null);
                    Object referent = new Object();
                    new SharedFinalizer.FinalizableReference(referent, "token", pyCtx.getSharedFinalizer()) {
                        @Override
                        public AsyncAction release() {
                            return (ctx, access) -> released.incrementAndGet();
                        }
                    };
                    referent = null;
                    // Open and drop an unclosed FileIO, then run gc.collect() while NoAsyncActions=true.
                    context.getBindings("python").putMember("temp_path", tempFile.toString());
                    context.eval("python", """
                                    import _io, gc
                                    def open_and_drop(p):
                                        f = _io.FileIO(p, 'r')
                                        assert f.read() == b'hello'
                                    open_and_drop(temp_path)
                                    gc.collect()
                                    """);
                    assertEquals("NoAsyncActions must not run or drop finalizers during gc.collect()", 0, released.get());
                } finally {
                    context.leave();
                }
            }
            assertEquals("Context close must release collected SharedFinalizer resources when NoAsyncActions=true", 1, released.get());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }
}
