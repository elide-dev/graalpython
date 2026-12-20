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
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.io.IOAccess;
import org.junit.Test;

import com.oracle.graal.python.runtime.ElidePosixBackend;

public class ElidePosixBackendTest {
    private static final class Adapter implements ElidePosixBackend {
        private final CompletableFuture<Integer> pending = new CompletableFuture<>();
        private final CompletableFuture<Integer> submitted = new CompletableFuture<>();
        private int readAttempts;
        private int writeFd;
        private byte[] written;
        private final Set<Integer> redirected = ConcurrentHashMap.newKeySet();

        @Override
        public boolean isRedirectedStream(int fd) {
            return redirected.contains(fd);
        }

        @Override
        public void onDup(int source, int target) {
            if (redirected.contains(source)) {
                redirected.add(target);
            } else {
                redirected.remove(target);
            }
        }

        @Override
        public void onClose(int fd) {
            redirected.remove(fd);
        }

        @Override
        public CompletionStage<Integer> read(int fd, byte[] target) {
            if (target.length == 4) {
                target[0] = 65;
                submitted.complete(fd);
                return pending.orTimeout(10, TimeUnit.SECONDS);
            }
            return switch (target.length) {
                case 1 -> CompletableFuture.completedFuture(-9);
                case 2 -> CompletableFuture.failedFuture(new IllegalStateException());
                case 3 -> CompletableFuture.completedFuture(4);
                case 5 -> CompletableFuture.completedFuture(++readAttempts == 1 ? -4 : 1); // EINTR
                case 6 -> throw new IllegalStateException("queue rejected submission");
                default -> CompletableFuture.completedFuture(0);
            };
        }

        @Override
        public CompletionStage<Integer> write(int fd, byte[] source) {
            writeFd = fd;
            written = source;
            pending.complete(1);
            return CompletableFuture.completedFuture(Math.min(2, source.length));
        }
    }

    private static Context.Builder builder() {
        return Context.newBuilder("python").allowAllAccess(true);
    }

    @Test
    public void redirectedStreamFollowsCopiesAndReplacement() {
        Adapter adapter = new Adapter();
        try (Context context = adapter.createContext(builder())) {
            adapter.redirected.add(1);
            context.eval("python", """
                            import os, errno, stat
                            fd = os.dup(1)
                            assert stat.S_ISFIFO(os.fstat(fd).st_mode)
                            assert not os.isatty(fd) and os.get_blocking(fd)
                            try:
                                os.get_terminal_size(fd)
                                assert False
                            except OSError as e:
                                assert e.errno == errno.ENOTTY
                            """);
            int fd = context.eval("python", "fd").asInt();
            assertTrue(adapter.redirected.contains(fd));
            context.eval("python", "os.dup2(0, fd)");
            assertEquals(Set.of(1), adapter.redirected);
            context.eval("python", "os.dup2(1, fd)");
            assertTrue(adapter.redirected.contains(fd));
            context.eval("python", "os.close(fd)");
            assertEquals(Set.of(1), adapter.redirected);
        }
    }

    @Test
    public void redirectedOutputReadinessFollowsBindings() {
        Adapter adapter = new Adapter();
        try (Context context = adapter.createContext(builder())) {
            // Use a real pipe's read end at EOF so leaking its readiness is observable.
            context.eval("python", """
                            import os, select
                            captured, writer = os.pipe()
                            os.close(writer)
                            """);
            adapter.redirected.add(context.eval("python", "captured").asInt());
            context.eval("python", """
                            try:
                                assert select.select([captured], [captured, captured], [captured], 0) == ([], [captured, captured], [])
                                assert select.select([captured], [], [captured], 0.001) == ([], [], [])
                                if os.name != 'nt':
                                    import errno, fcntl
                                    alias = fcntl.fcntl(captured, fcntl.F_DUPFD, 3)
                                    reader, writer = os.pipe()
                                    try:
                                        assert select.select([captured, reader], [alias, writer, captured], [], 0) == ([], [alias, writer, captured], [])
                                        closed = os.dup(reader)
                                        os.close(closed)
                                        try:
                                            select.select([closed], [captured], [], 0)
                                            assert False
                                        except OSError as exc:
                                            assert exc.errno == errno.EBADF
                                        if hasattr(select, 'poll'):
                                            poller = select.poll()
                                            writable = select.POLLOUT | getattr(select, 'POLLWRNORM', 0)
                                            poller.register(alias, writable | select.POLLIN)
                                            poller.register(captured, select.POLLIN)
                                            poller.register(writer, select.POLLOUT)
                                            assert dict(poller.poll(0)) == {alias: writable, writer: select.POLLOUT}
                                        os.dup2(reader, alias)
                                        assert select.select([alias], [captured], [], 0) == ([], [captured], [])
                                    finally:
                                        os.close(alias)
                                        os.close(reader)
                                        os.close(writer)
                            finally:
                                os.close(captured)
                            """);
            assertTrue(adapter.redirected.isEmpty());
        }
    }

    @Test
    public void realDescriptorsReleaseGilAndKeepBuffersPrivate() throws Exception {
        Adapter adapter = new Adapter();
        try (Context context = adapter.createContext(builder(), Context.Builder::build)) {
            context.eval("python", """
                            import os, __graalpython__
                            assert __graalpython__.posix_module_backend() == 'elide'
                            r, w = os.pipe()
                            os.fstat(r)
                            stream = os.fdopen(r, 'rb', buffering=0, closefd=False)
                            """);
            int readFd = context.eval("python", "r").asInt();
            int writeFd = context.eval("python", "w").asInt();
            CompletableFuture<String> read = CompletableFuture.supplyAsync(() -> context.eval("python", "stream.read(4).decode()").asString());
            assertEquals(readFd, (int) adapter.submitted.get(10, TimeUnit.SECONDS));
            context.eval("python", """
                            data = bytearray(b'abc')
                            assert os.write(w, data) == 2
                            data[0] = 0
                            """);
            assertEquals("A", read.get(10, TimeUnit.SECONDS));
            assertEquals(writeFd, adapter.writeFd);
            assertEquals(97, adapter.written[0]);
            context.eval("python", """
                            import errno
                            assert os.read(r, 5) == bytes(1)
                            for n, code in [(1, errno.EBADF), (2, errno.EIO), (3, errno.EIO), (6, errno.EIO)]:
                                try:
                                    os.read(r, n)
                                    assert False
                                except OSError as e:
                                    assert e.errno == code
                            assert os.read(r, 0) == b''
                            stream.close()
                            os.close(r)
                            os.close(w)
                            """);
            assertEquals(2, adapter.readAttempts);
        }
    }

    @Test
    public void composeWithClock() {
        PythonClockTest.Clock clock = new PythonClockTest.Clock(42);
        try (Context context = new Adapter().createContext(builder(), clock::createContext)) {
            assertEquals(42L, context.eval("python", "__import__('time').time_ns()").asLong());
            assertEquals("elide", context.eval("python", "__import__('__graalpython__').posix_module_backend()").asString());
        }
    }

    @Test
    public void explicitAdapterAndAccessRequired() {
        Adapter adapter = new Adapter();
        assertThrows(PolyglotException.class, () -> adapter.createContext(builder().allowNativeAccess(false)));
        assertThrows(PolyglotException.class, () -> adapter.createContext(builder().allowIO(IOAccess.NONE)));
        assertThrows(PolyglotException.class, () -> adapter.createContext(builder().allowCreateProcess(false)));
        try (Context context = builder().option("python.PosixModuleBackend", "elide").build()) {
            PolyglotException e = assertThrows(PolyglotException.class, () -> context.initialize("python"));
            assertTrue(e.getMessage(), e.getMessage().contains("ElidePosixBackend.createContext"));
        }
        try (Context context = builder().build()) {
            assertEquals("java", context.eval("python", "__import__('__graalpython__').posix_module_backend()").asString());
        }
    }
}
