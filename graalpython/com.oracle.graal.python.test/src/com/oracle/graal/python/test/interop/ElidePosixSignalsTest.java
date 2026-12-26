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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.junit.Test;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.graal.python.runtime.ElidePosixSupport.SignalDelivery;
import com.oracle.graal.python.runtime.ElidePosixSupport.SignalSink;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

public class ElidePosixSignalsTest {
    private static final class Host extends TestElidePosixSupport {
        volatile SignalSink sink;
        SignalDelivery delivery;
        int wakeup;
        int writes;
        int closures;
        final List<Integer> changes = new ArrayList<>();

        @Override
        @TruffleBoundary
        public void attachSignals(SignalSink attached) {
            assertNull(sink);
            sink = attached;
        }

        @Override
        @TruffleBoundary
        public void handlerChanged(SignalSink source, int signum, boolean handled) {
            assertSame(sink, source);
            changes.add(handled ? signum : -signum);
        }

        @Override
        @TruffleBoundary
        public void detachSignals(SignalSink detached) {
            assertSame(sink, detached);
            sink = null;
        }

        @Override
        @TruffleBoundary
        public void contextClosed() {
            assertNull(sink);
            closures++;
        }

        @Override
        @TruffleBoundary
        public boolean getBlocking(int fd) {
            return fd != 411;
        }

        @Override
        @TruffleBoundary
        public int writeSignalWakeupByte(int fd, byte value) {
            assertEquals(411, fd);
            writes++;
            wakeup = value;
            return 0;
        }

        @Override
        @TruffleBoundary
        public void raise(int signum) {
            // Deliver from a host thread without an entered Python context.
            delivery = CompletableFuture.supplyAsync(() -> sink.deliver(signum)).join();
        }
    }

    private static Context.Builder builder() {
        return Context.newBuilder("python").allowAllAccess(true).option("python.AllowSignalHandlers", "true");
    }

    @Test
    public void contextsKeepIndependentDispositions() {
        Host first = new Host();
        Host second = new Host();
        int interrupt;
        try (Engine engine = Engine.create();
                        Context a = ElidePosixSupport.createContext(builder().engine(engine).option("python.InstallSignalHandlers", "true"), first);
                        Context b = ElidePosixSupport.createContext(builder().engine(engine), second)) {
            interrupt = a.eval("python", "import _signal as s; s.SIGINT").asInt();
            assertEquals(List.of(interrupt), first.changes);
            a.eval("python", """
                            assert s.getsignal(s.SIGINT) is s.default_int_handler
                            assert s.signal(s.SIGINT, s.SIG_IGN) is s.default_int_handler
                            """);
            assertEquals(List.of(interrupt), first.changes);
            assertEquals(List.of(), second.changes);
            b.eval("python", """
                            import _signal as s
                            assert s.getsignal(s.SIGINT) == s.SIG_DFL
                            delivered = []
                            def handler(signum, frame):
                                delivered.append(signum)
                            assert s.signal(s.SIGINT, handler) == s.SIG_DFL
                            assert s.getsignal(s.SIGINT) is handler
                            assert s.set_wakeup_fd(411) == -1
                            s.raise_signal(s.SIGINT)
                            assert delivered == [s.SIGINT]
                            assert s.set_wakeup_fd(-1) == 411
                            """);
            assertEquals(List.of(interrupt), second.changes);
            assertEquals(SignalDelivery.QUEUED, second.delivery);
            assertEquals(1, second.writes);
            assertEquals(b.eval("python", "s.SIGINT").asInt(), second.wakeup);
            a.eval("python", "assert s.getsignal(s.SIGINT) == s.SIG_IGN; s.raise_signal(s.SIGINT)");
            assertEquals(SignalDelivery.IGNORED, first.delivery);
            assertEquals(0, first.writes);
            b.eval("python", "assert s.signal(s.SIGINT, s.SIG_DFL) is handler; s.raise_signal(s.SIGINT)");
            assertEquals(List.of(interrupt, -interrupt), second.changes);
            assertEquals(SignalDelivery.DEFAULT, second.delivery);
            assertEquals(SignalDelivery.INVALID, second.sink.deliver(-1));
        }
        assertEquals(List.of(interrupt, -interrupt), first.changes);
        assertEquals(List.of(interrupt, -interrupt), second.changes);
        assertNull(first.sink);
        assertNull(second.sink);
        assertEquals(1, first.closures);
        assertEquals(1, second.closures);
    }

    @Test
    public void hostTracksOnlyNonDefaultDispositions() {
        Host host = new Host();
        int interrupt;
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            interrupt = context.eval("python", "import _signal as s; s.SIGINT").asInt();
            context.eval("python", """
                            s.set_wakeup_fd(411)
                            s.signal(s.SIGINT, s.SIG_DFL)
                            try:
                                s.signal(s.SIGINT, object())
                            except TypeError:
                                pass
                            else:
                                raise AssertionError("invalid handler accepted")
                            """);
            assertEquals(List.of(), host.changes);
            context.eval("python", """
                            s.signal(s.SIGINT, s.SIG_IGN)
                            s.signal(s.SIGINT, s.SIG_IGN)
                            s.signal(s.SIGINT, lambda *_: None)
                            s.signal(s.SIGINT, lambda *_: None)
                            s.set_wakeup_fd(-1)
                            """);
            assertEquals(List.of(interrupt), host.changes);
            context.eval("python", "s.signal(s.SIGINT, s.SIG_DFL); s.signal(s.SIGINT, s.SIG_IGN)");
            assertEquals(List.of(interrupt, -interrupt, interrupt), host.changes);
        }
        assertEquals(List.of(interrupt, -interrupt, interrupt, -interrupt), host.changes);
    }

    @Test
    public void registrationRequiresPermissionAndCallbacksExpire() {
        Host host = new Host();
        SignalSink retained;
        try (Context context = ElidePosixSupport.createContext(Context.newBuilder("python").allowAllAccess(true).option("python.InstallSignalHandlers", "true"), host)) {
            retained = host.sink;
            assertNotNull(retained);
            context.eval("python", """
                            import _signal as s
                            assert s.getsignal(s.SIGINT) == s.SIG_DFL
                            try:
                                s.signal(s.SIGINT, s.SIG_IGN)
                            except PermissionError:
                                pass
                            else:
                                raise AssertionError("unexpected registration")
                            """);
        }
        assertEquals(List.of(), host.changes);
        assertNull(host.sink);
        assertEquals(SignalDelivery.CLOSED, retained.deliver(2));
    }
}
