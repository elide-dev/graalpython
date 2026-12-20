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
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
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
    private static class Adapter implements ElidePosixBackend {
        private final CompletableFuture<Integer> pending = new CompletableFuture<>();
        private final CompletableFuture<Integer> submitted = new CompletableFuture<>();
        private int readAttempts;
        private int writeFd;
        private byte[] written;
        final Set<Integer> redirected = ConcurrentHashMap.newKeySet();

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

    private static final class ChildAdapter extends Adapter implements ElidePosixBackend.ChildProcesses {
        private final Map<Integer, byte[]> drained = new ConcurrentHashMap<>();
        private volatile boolean rejectStderr;
        private volatile String command;

        @Override
        public ChildProcesses childProcesses() {
            return this;
        }

        private static InputStream duplicate(int fd) {
            try {
                return Files.newInputStream(Path.of("/dev/fd/" + fd));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public CompletionStage<Integer> read(int fd, byte[] target) {
            // subprocess reads the exec error pipe and any explicit stdout=PIPE this way.
            return CompletableFuture.supplyAsync(() -> {
                try (InputStream in = duplicate(fd)) {
                    return Math.max(0, in.read(target));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, task -> Thread.ofPlatform().daemon().start(task));
        }

        @Override
        public Runnable capture(int sourceFd, int reader) {
            if (rejectStderr && sourceFd == 2) {
                throw new IllegalStateException("queue rejected stderr");
            }
            InputStream in = duplicate(reader);
            CompletableFuture<byte[]> pump = CompletableFuture.supplyAsync(() -> {
                try (in) {
                    return in.readAllBytes();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, task -> Thread.ofPlatform().daemon().start(task));
            // Publish only at the reap barrier so the test detects missing or early drains.
            return () -> drained.put(sourceFd, pump.orTimeout(10, TimeUnit.SECONDS).join());
        }

        @Override
        public CompletionStage<Integer> system(byte[] bytes, boolean stdout, boolean stderr) {
            assertTrue(stdout && !stderr);
            command = new String(bytes, StandardCharsets.UTF_8);
            return command.equals("exit 9") ? CompletableFuture.completedFuture(9 << 8) : CompletableFuture.failedFuture(new IOException());
        }
    }

    private static Context.Builder builder() {
        return Context.newBuilder("python").allowAllAccess(true);
    }

    @Test
    public void captureInheritedChildOutput() {
        assumeTrue(Files.isDirectory(Path.of("/dev/fd")) && Files.isExecutable(Path.of("/bin/sh")));
        ChildAdapter adapter = new ChildAdapter();
        try (Context context = adapter.createContext(builder())) {
            adapter.redirected.addAll(Set.of(1, 2));
            context.eval("python", """
                            import os, subprocess as sp
                            child = sp.Popen(['/bin/sh', '-c', 'read line; printf out; printf err >&2; exit 7'], stdin=sp.PIPE)
                            assert child.poll() is None
                            """);
            assertTrue(adapter.drained.isEmpty());
            context.eval("python", "child.stdin.close(); assert child.wait() == 7");
            assertEquals("out", new String(adapter.drained.get(1), StandardCharsets.UTF_8));
            assertEquals("err", new String(adapter.drained.get(2), StandardCharsets.UTF_8));
            adapter.drained.clear();
            context.eval("python", """
                            sp.run(['/bin/sh', '-c', 'printf one; printf two >&2'], stderr=sp.STDOUT, check=True)
                            """);
            assertEquals(Set.of(1), adapter.drained.keySet());
            assertEquals("onetwo", new String(adapter.drained.get(1), StandardCharsets.UTF_8));
            adapter.drained.clear();
            context.eval("python", """
                            result = sp.run(['/bin/sh', '-c', 'printf explicit'], stdout=sp.PIPE, stderr=sp.DEVNULL, check=True)
                            assert result.stdout == b'explicit'
                            """);
            assertTrue(adapter.drained.isEmpty());
            int alias = context.eval("python", """
                            saved = os.dup(1)
                            child = sp.Popen(['/bin/sh', '-c', 'dd if=/dev/zero bs=1024 count=256'], stdout=saved, stderr=sp.DEVNULL)
                            os.close(saved)
                            assert child.wait(timeout=15) == 0
                            saved
                            """).asInt();
            assertEquals(Set.of(alias), adapter.drained.keySet());
            assertEquals(256 * 1024, adapter.drained.get(alias).length);
        }
    }

    @Test
    public void failedChildLaunchReleasesPipes() {
        assumeTrue(Files.isDirectory(Path.of("/dev/fd")) && Files.isExecutable(Path.of("/bin/sh")));
        ChildAdapter adapter = new ChildAdapter();
        try (Context context = adapter.createContext(builder())) {
            adapter.redirected.addAll(Set.of(1, 2));
            adapter.rejectStderr = true;
            context.eval("python", """
                            import errno, subprocess as sp
                            try:
                                sp.Popen(['/bin/sh', '-c', 'exit 0'])
                                assert False
                            except OSError as e:
                                assert e.errno == errno.EIO
                            """);
            assertEquals(Set.of(1), adapter.drained.keySet());
            assertEquals(0, adapter.drained.get(1).length);
            adapter.drained.clear();
            adapter.rejectStderr = false;
            context.eval("python", """
                            try:
                                sp.Popen(['/bin/sh', '-c', 'exit 0'], stdout=2147483647)
                                assert False
                            except OSError as e:
                                assert e.errno == errno.EBADF
                            """);
            assertTrue(adapter.drained.isEmpty());
            context.eval("python", """
                            try:
                                sp.Popen(['/nonexistent/graalpy-child'])
                                assert False
                            except FileNotFoundError:
                                pass
                            """);
            assertEquals(Set.of(1, 2), adapter.drained.keySet());
        }
    }

    @Test
    public void disposalFinishesExternallyReapedChild() {
        externallyReapedChild(false);
    }

    @Test
    public void popenWaitFinishesExternallyReapedChild() {
        externallyReapedChild(true);
    }

    private static void externallyReapedChild(boolean wait) {
        assumeTrue(Files.isDirectory(Path.of("/dev/fd")) && Files.isExecutable(Path.of("/bin/sh")));
        ChildAdapter adapter = new ChildAdapter();
        try (Context context = adapter.createContext(builder()); Context reaper = new ChildAdapter().createContext(builder())) {
            adapter.redirected.add(1);
            int pid = context.eval("python", """
                            import subprocess
                            child = subprocess.Popen(['/bin/sh', '-c', 'printf external'])
                            child.pid
                            """).asInt();
            reaper.eval("python", "import os; assert os.waitpid(" + pid + ", 0)[1] == 0");
            assertTrue(adapter.drained.isEmpty());
            if (wait) {
                context.eval("python", "assert child.wait() == 0");
                assertTrue(adapter.drained.containsKey(1));
                assertEquals("external", new String(adapter.drained.get(1), StandardCharsets.UTF_8));
            }
        }
        assertEquals("external", new String(adapter.drained.get(1), StandardCharsets.UTF_8));
    }

    @Test
    public void redirectedSystemUsesHostWaitStatus() {
        assumeTrue(Files.isExecutable(Path.of("/bin/sh")));
        ChildAdapter adapter = new ChildAdapter();
        try (Context context = adapter.createContext(builder())) {
            context.eval("python", "import os; assert os.system('exit 3') == 3 << 8");
            adapter.redirected.add(1);
            context.eval("python", "assert os.system('exit 9') == 9 << 8");
            assertEquals("exit 9", adapter.command);
            context.eval("python", "assert os.system('exit 8') == -1");
            assertEquals("exit 8", adapter.command);
        }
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
            context.eval("python", """
                            os.set_inheritable(fd, False)
                            assert not os.get_inheritable(fd) and stat.S_ISFIFO(os.fstat(fd).st_mode)
                            os.set_inheritable(fd, True)
                            assert os.get_inheritable(fd) and stat.S_ISFIFO(os.fstat(fd).st_mode)
                            if os.name != 'nt':
                                import fcntl
                                if hasattr(fcntl, 'F_DUPFD_CLOEXEC'):
                                    alias = fcntl.fcntl(fd, fcntl.F_DUPFD_CLOEXEC, 3)
                                    assert not os.get_inheritable(alias)
                                    assert stat.S_ISFIFO(os.fstat(alias).st_mode)
                                    os.close(alias)
                                    try:
                                        os.dup2(alias, fd)
                                        assert False
                                    except OSError as exc:
                                        assert exc.errno == errno.EBADF
                                    assert stat.S_ISFIFO(os.fstat(fd).st_mode)
                            os.close(fd)
                            """);
            assertEquals(Set.of(1), adapter.redirected);
        }
    }

    @Test
    public void redirectedOutputPreservesBackingFlags() {
        Adapter adapter = new Adapter();
        try (Context context = adapter.createContext(builder())) {
            // Keep a real duplicate of the same open file description before redirecting it.
            context.eval("python", """
                            import errno, os
                            real, writer = os.pipe()
                            os.close(writer)
                            captured = os.dup(real)
                            if os.name != 'nt':
                                import fcntl
                                os.set_blocking(real, False)
                            """);
            adapter.redirected.add(context.eval("python", "captured").asInt());
            context.eval("python", """
                            def invalid(fn, *args):
                                try:
                                    fn(*args)
                                    assert False
                                except OSError as exc:
                                    assert exc.errno == errno.EINVAL, exc

                            alias = os.dup(captured)
                            try:
                                assert os.get_blocking(alias)
                                os.set_blocking(captured, True)
                                invalid(os.set_blocking, alias, False)
                                assert os.write(alias, b'ok') == 2
                                if os.name != 'nt':
                                    assert not os.get_blocking(real)
                                    flags = fcntl.fcntl(alias, fcntl.F_GETFL)
                                    assert flags == os.O_WRONLY
                                    assert fcntl.fcntl(captured, fcntl.F_GETFL, b'x') == b'x'
                                    assert fcntl.fcntl(alias, fcntl.F_SETFL, flags) == 0
                                    assert fcntl.fcntl(captured, fcntl.F_SETFL, 0) == 0
                                    invalid(fcntl.fcntl, alias, fcntl.F_SETFL, flags | os.O_NONBLOCK)
                                    invalid(fcntl.fcntl, captured, fcntl.F_SETFL, b'x')
                                    assert not os.get_blocking(real)
                                    os.dup2(real, alias)
                                    assert not os.get_blocking(alias)
                                    real_flags = fcntl.fcntl(alias, fcntl.F_GETFL)
                                    assert real_flags & os.O_NONBLOCK
                                    fcntl.fcntl(alias, fcntl.F_SETFL, real_flags & ~os.O_NONBLOCK)
                                    assert os.get_blocking(real)
                            finally:
                                os.close(alias)
                                os.close(captured)
                                os.close(real)
                            """);
            assertTrue(adapter.redirected.isEmpty());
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
