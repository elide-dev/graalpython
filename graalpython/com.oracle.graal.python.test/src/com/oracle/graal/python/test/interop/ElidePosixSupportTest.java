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

import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.io.IOAccess;
import org.junit.Test;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.graal.python.runtime.PosixConstants;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleLanguage.Env;

public class ElidePosixSupportTest {
    private static Context.Builder builder() {
        return Context.newBuilder("python").allowAllAccess(true);
    }

    @Test
    public void identityQueriesHonorHostInvalidation() {
        assumeFalse(File.separatorChar == '\\');
        int[] reads = {0};
        TestElidePosixSupport host = new TestElidePosixSupport(123) {
            @Override
            @TruffleBoundary
            public Capabilities getCapabilities() {
                return Capabilities.NATIVE;
            }

            @Override
            @TruffleBoundary
            public long getpid() {
                reads[0]++;
                return super.getpid();
            }

            @Override
            @TruffleBoundary
            public long getppid() {
                return 456;
            }
        };
        assertThrows(IllegalArgumentException.class, () -> new ElidePosixSupport.Identity(-2));
        host.setStableIdentity(new ElidePosixSupport.Identity(789));
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            context.eval("python", """
                            import os
                            def ids():
                                return os.getpid(), os.getuid(), os.geteuid(), os.getgid(), os.getegid(), os.getppid()
                            assert ids() == (789, 101, 102, 202, 203, 456)
                            """);
            assertEquals(0, reads[0]);
            host.setStableIdentity(new ElidePosixSupport.Identity(321, 0, 1, 2, 3));
            context.eval("python", "assert ids() == (321, 0, 1, 2, 3, 456)");
            assertEquals(0, reads[0]);
            host.invalidateIdentity();
            context.eval("python", "assert ids() == (123, 101, 102, 202, 203, 456)");
            assertEquals(1, reads[0]);
        }
    }

    @Test
    public void systemQueriesAndEntropyErrorsUseHost() {
        assumeFalse(File.separatorChar == '\\');
        try (Context context = ElidePosixSupport.createContext(builder(), new TestElidePosixSupport())) {
            context.eval("python", """
                            import os
                            assert os.getloadavg() == (1.25, 2.5, 3.75)
                            assert os.cpu_count() == 17
                            assert os.urandom(0) == b''
                            try:
                                os.urandom(32)
                            except PermissionError as e:
                                assert e.errno == 13
                            else:
                                raise AssertionError('host entropy failure bypassed')
                            """);
        }
        try (Context context = ElidePosixSupport.createContext(builder().option("python.CpuCount", "2"), new TestElidePosixSupport())) {
            assertEquals(2, context.eval("python", "__import__('os').cpu_count()").asInt());
        }
    }

    @Test
    public void linkAndDescriptorChownFollowSymlinksByDefault() {
        assumeFalse(File.separatorChar == '\\');
        class Host extends TestElidePosixSupport {
            int linkFlags = -1;
            int chowns;

            @Override
            @TruffleBoundary
            public void linkat(int oldDirFd, Object oldPath, int newDirFd, Object newPath, int flags) {
                linkFlags = flags;
            }

            @Override
            @TruffleBoundary
            public void fchown(int fd, long owner, long group) {
                assertEquals(411, fd);
                assertEquals(-1, owner);
                assertEquals(-1, group);
                chowns++;
            }
        }
        Host host = new Host();
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            context.eval("python", "import os; os.link('symlink', 'hard')");
            assertEquals(PosixConstants.AT_SYMLINK_FOLLOW.value, host.linkFlags);
            context.eval("python", "os.link('symlink', 'hard', follow_symlinks=False)");
            assertEquals(0, host.linkFlags);
            context.eval("python", """
                            assert os.chown(411, -1, -1) is None
                            os.chown(411, -1, -1, follow_symlinks=True)
                            try:
                                os.chown(411, -1, -1, follow_symlinks=False)
                            except ValueError:
                                pass
                            else:
                                raise AssertionError('fd with follow_symlinks=False accepted')
                            """);
            assertEquals(2, host.chowns);
        }
    }

    @Test
    public void syntheticDescriptorsAndPaths() {
        assumeFalse(File.separatorChar == '\\');
        TestElidePosixSupport host = new TestElidePosixSupport();
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            context.eval("python", """
                            import __graalpython__, os, fcntl
                            assert __graalpython__.posix_module_backend() == 'elide'
                            assert os.getcwd() == '/guest' and os.getcwdb() == b'/guest'
                            fd = os.open(b'@\\xff', os.O_RDWR)
                            assert fd == 411 and os.fstat(fd).st_size == 7
                            assert fcntl.fcntl(fd, 21, 3) == 435
                            assert os.read(fd, 8) == b'fix'
                            assert os.write(fd, b'xyz') == 2
                            with os.fdopen(fd, 'rb', buffering=0, closefd=False) as stream:
                                assert stream.read(2) == b'fi'
                            os.close(fd)
                            try:
                                os.open('/dev/null', os.O_RDONLY)
                            except PermissionError as e:
                                assert e.errno == 13 and e.strerror == 'test errno 13'
                            else:
                                raise AssertionError('host denial bypassed')
                            try:
                                os.open(b'@\\x00tail', os.O_RDONLY)
                            except ValueError:
                                pass
                            else:
                                raise AssertionError('embedded NUL reached the host')
                            """);
            assertArrayEquals(new byte[]{'@', -1}, host.lastPath);
            assertArrayEquals(new byte[]{'x', 'y', 'z'}, host.written);
            assertEquals(411, host.closed);
        }
    }

    @Test
    public void resolverSystemErrorsUseHostErrno() {
        assumeFalse(File.separatorChar == '\\');
        class Host extends TestElidePosixSupport {
            int code = PosixConstants.EAI_SYSTEM.value;
            int errno = 13;

            @Override
            @TruffleBoundary
            public byte[] inet_pton(int family, Object src) throws InvalidAddressException {
                throw new InvalidAddressException();
            }

            @Override
            @TruffleBoundary
            public AddrInfoCursor getaddrinfo(Object node, Object service, int family, int sockType, int protocol, int flags) throws GetAddrInfoException {
                if (errno == 0) {
                    throw new GetAddrInfoException(code, toTruffleStringUncached("unknown failure"));
                }
                throw new GetAddrInfoException(code, errno, toTruffleStringUncached("lookup denied"));
            }
        }
        Host host = new Host();
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            context.eval("python", """
                            import _socket as s, errno
                            for lookup, args in [(s.getaddrinfo, ('example.invalid', 80)),
                                                 (s.getnameinfo, (('127.0.0.1', 80), 0)),
                                                 (s.gethostbyname, ('example.invalid',)),
                                                 (s.gethostbyname_ex, ('example.invalid',)),
                                                 (s.getservbyname, ('http',))]:
                                try:
                                    lookup(*args)
                                except PermissionError as e:
                                    assert e.errno == errno.EACCES and e.strerror == 'lookup denied'
                                else:
                                    raise AssertionError(lookup)
                            def check_gaierror(code):
                                try:
                                    s.getaddrinfo('example.invalid', 80)
                                except s.gaierror as e:
                                    assert e.errno == code
                                else:
                                    raise AssertionError(code)
                            """);
            host.code = PosixConstants.EAI_NONAME.value;
            context.eval("python", "check_gaierror(s.EAI_NONAME)");
            host.code = PosixConstants.EAI_SYSTEM.value;
            host.errno = 0;
            context.eval("python", "check_gaierror(s.EAI_SYSTEM)");
        }
    }

    @Test
    public void usersSocketsSelectAndSleep() {
        assumeFalse(File.separatorChar == '\\');
        TestElidePosixSupport host = new TestElidePosixSupport();
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            context.eval("python", """
                            import os, pwd, _socket, select, time
                            assert os.getuid() == 101 and os.getgid() == 202
                            assert not hasattr(os, 'geteuid') and not hasattr(_socket, 'AF_UNIX')
                            pw = pwd.getpwuid(101)
                            assert (pw.pw_name, pw.pw_uid, pw.pw_dir) == ('user', 101, '/guest')
                            assert _socket.gethostname() == 'synthetic.invalid'
                            assert select.select([411, 412], [], [], 0.25) == ([412], [], [])
                            time.sleep(0.25)
                            """);
            assertEquals(250000000L, host.slept);
        }
    }

    @Test
    public void processWaitDirectoriesAndMappings() {
        assumeFalse(File.separatorChar == '\\');
        TestElidePosixSupport host = new TestElidePosixSupport();
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            context.eval("python", """
                            import os, mmap, select
                            assert os.listdir(b'/virtual/path') == [b'one', b'two']
                            assert os.get_terminal_size(1) == (123, 45)
                            assert os.pipe() == (710, 711)
                            poller = select.poll()
                            poller.register(710, select.POLLIN)
                            assert poller.poll(17) == [(710, select.POLLIN)]
                            pid, status = os.waitpid(2090001, 0)
                            assert pid == 2090001 and os.WIFEXITED(status) and os.WEXITSTATUS(status) == 41
                            with mmap.mmap(-1, 10) as region:
                                region[2] = 65
                                assert region[2] == 65 and region[:3] == bytes([0, 0, 65])
                            """);
            assertEquals(1, host.directoriesClosed);
            assertEquals(10, host.unmapped);
        }
    }

    @Test
    public void failedInitializationClosesInstalledHost() {
        int[] closures = {0};
        TestElidePosixSupport host = new TestElidePosixSupport() {
            @Override
            public void setEnv(Env env) {
                throw new IllegalStateException("failed to initialize host resources");
            }

            @Override
            @TruffleBoundary
            public void contextClosed() {
                closures[0]++;
            }
        };
        assertThrows(PolyglotException.class, () -> ElidePosixSupport.createContext(builder(), host));
        assertEquals(1, closures[0]);
    }

    @Test
    public void registrationCannotBeSilentlyDiscarded() {
        TestElidePosixSupport host = new TestElidePosixSupport();
        assertThrows(IllegalStateException.class, () -> ElidePosixSupport.createContext(builder(), host, b -> b.option("python.PosixModuleBackend", "java").build()));
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            assertEquals(112233L, context.eval("python", "__import__('os').getpid()").asLong());
        }
    }

    // A single-threaded test host with three standard streams and one spare descriptor.
    private static final class RedirectedHost extends TestElidePosixSupport {
        private InputStream input;
        private final OutputStream[] outputs = new OutputStream[4];

        @Override
        public void setEnv(Env env) {
            assertFalse(env.isPreInitialization());
            input = env.in();
            outputs[1] = env.out();
            outputs[2] = env.err();
        }

        @Override
        @TruffleBoundary
        public Buffer read(int fd, long length) {
            assertEquals(0, fd);
            try {
                return Buffer.wrap(input.readNBytes(Math.toIntExact(length)));
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        @TruffleBoundary
        public long write(int fd, Buffer data) {
            try {
                outputs[fd].write(data.data, 0, Math.toIntExact(data.length));
                return data.length;
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        @TruffleBoundary
        public int dup(int fd) {
            return dup2(fd, 3, false);
        }

        @Override
        @TruffleBoundary
        public int dup2(int fd, int fd2, boolean inheritable) {
            outputs[fd2] = outputs[fd];
            return fd2;
        }

        @Override
        @TruffleBoundary
        public int close(int fd) {
            outputs[fd] = null;
            return 0;
        }
    }

    @Test
    public void redirectedStreamsFollowDescriptorBindingsPerContext() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        ByteArrayOutputStream other = new ByteArrayOutputStream();
        ByteArrayInputStream in = new ByteArrayInputStream(new byte[]{65});
        try (Engine engine = Engine.create();
                        Context a = ElidePosixSupport.createContext(builder().engine(engine).in(in).out(out).err(err), new RedirectedHost());
                        Context b = ElidePosixSupport.createContext(builder().engine(engine).out(other), new RedirectedHost())) {
            a.eval("python", """
                            import os, sys
                            assert os.read(0, 1) == b'A'
                            assert not sys.stdout.isatty()
                            saved = os.dup(1)
                            os.dup2(2, 1)
                            print('redirected', end='', flush=True)
                            os.write(saved, b'original')
                            os.close(1)
                            os.dup2(saved, 1)
                            os.close(saved)
                            """);
            b.eval("python", "print('other', end='', flush=True)");
            a.eval("python", "print(' restored', end='', flush=True)");
        }
        assertEquals("original restored", out.toString(StandardCharsets.UTF_8));
        assertEquals("redirected", err.toString(StandardCharsets.UTF_8));
        assertEquals("other", other.toString(StandardCharsets.UTF_8));
    }

    @Test
    public void contextsKeepTheirOwnHostAndClock() {
        TestElidePosixSupport first = new TestElidePosixSupport(111);
        TestElidePosixSupport second = new TestElidePosixSupport(222) {
            @Override
            @TruffleBoundary
            public Capabilities getCapabilities() {
                return Capabilities.NATIVE;
            }
        };
        PythonClockTest.Clock clock = new PythonClockTest.Clock(42);
        try (Engine engine = Engine.create();
                        Context a = ElidePosixSupport.createContext(builder().engine(engine), first, clock::createContext);
                        Context b = ElidePosixSupport.createContext(builder().engine(engine), second)) {
            b.eval("python", "import os, time; assert os.getpid() == 222; time.sleep(0.5)");
            a.eval("python", "import os, time; assert os.getpid() == 111; time.sleep(0.25)");
            if (File.separatorChar != '\\') {
                b.eval("python", "import _socket; assert os.geteuid() == 102 and hasattr(_socket, 'AF_UNIX')");
                a.eval("python", "import _socket; assert not hasattr(os, 'geteuid') and not hasattr(_socket, 'AF_UNIX')");
            }
            assertEquals(250000042L, a.eval("python", "time.time_ns()").asLong());
            assertEquals(0L, first.slept);
            assertEquals(500000000L, second.slept);
        }
    }

    /** getpid enters the backend while holding the GIL. Deliberately make it wait once armed. */
    private static final class WaitingHost extends TestElidePosixSupport implements ElidePosixSupport.Pending {
        final CountDownLatch waiting = new CountDownLatch(1);
        final CountDownLatch ready = new CountDownLatch(1);
        volatile boolean armed;
        int submissions;
        int attempts;
        int cancellations;
        int closures;

        @Override
        @TruffleBoundary
        public void contextClosed() {
            closures++;
        }

        @Override
        @TruffleBoundary
        public long getpid() {
            if (armed) {
                submissions++;
                ElidePosixSupport.await(this);
            }
            return super.getpid();
        }

        @Override
        public void await() throws InterruptedException {
            if (++attempts == 1) {
                // A safepoint can interrupt a wait without cancelling the actual operation.
                throw new InterruptedException();
            }
            waiting.countDown();
            assertTrue("operation never resumed", ready.await(10, TimeUnit.SECONDS));
        }

        @Override
        public void cancelAndDrain() {
            cancellations++;
            ready.countDown();
        }
    }

    @Test
    public void waitingReleasesGilAndResumesSameRequest() throws Exception {
        WaitingHost host = new WaitingHost();
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            context.eval("python", "import os");
            host.armed = true;
            CompletableFuture<Long> result = CompletableFuture.supplyAsync(() -> context.eval("python", "os.getpid()").asLong());
            try {
                assertTrue(host.waiting.await(10, TimeUnit.SECONDS));
                assertEquals(42, context.eval("python", "6 * 7").asInt());
                assertFalse(result.isDone());
            } finally {
                host.ready.countDown();
            }
            assertEquals(112233L, (long) result.get(10, TimeUnit.SECONDS));
            assertEquals(1, host.submissions);
            assertTrue(host.attempts >= 2);
            assertEquals(0, host.cancellations);
        }
    }

    @Test
    public void cancellingAContextDrainsPendingOperation() throws Exception {
        WaitingHost host = new WaitingHost();
        Context context = ElidePosixSupport.createContext(builder(), host);
        CompletableFuture<PolyglotException> error;
        try {
            context.eval("python", "import os");
            host.armed = true;
            error = CompletableFuture.supplyAsync(() -> assertThrows(PolyglotException.class, () -> context.eval("python", "os.getpid()")));
            assertTrue(host.waiting.await(10, TimeUnit.SECONDS));
        } finally {
            try {
                context.close(true);
            } finally {
                host.ready.countDown();
            }
        }
        assertTrue(error.get(10, TimeUnit.SECONDS).isCancelled());
        assertEquals(1, host.submissions);
        assertEquals(1, host.cancellations);
        assertEquals(1, host.closures);
    }

    @Test
    public void restrictedHostRequiresExplicitAcceptance() {
        TestElidePosixSupport normal = new TestElidePosixSupport();
        assertThrows(PolyglotException.class, () -> ElidePosixSupport.createContext(builder().allowNativeAccess(false), normal));
        assertThrows(PolyglotException.class, () -> ElidePosixSupport.createContext(builder().allowIO(IOAccess.NONE), normal));
        assertThrows(PolyglotException.class, () -> ElidePosixSupport.createContext(builder().allowCreateProcess(false), normal));

        AtomicReference<ElidePosixSupport.Access> granted = new AtomicReference<>();
        TestElidePosixSupport sandbox = new TestElidePosixSupport(333) {
            @Override
            public boolean acceptsAccess(Access access) {
                granted.set(access);
                return true;
            }
        };
        try (Context context = ElidePosixSupport.createContext(builder().allowNativeAccess(false).allowIO(IOAccess.NONE).allowCreateProcess(false), sandbox)) {
            assertEquals(333L, context.eval("python", "__import__('os').getpid()").asLong());
            assertFalse(granted.get().nativeAccess());
            assertFalse(granted.get().fileIO());
            assertFalse(granted.get().socketIO());
            assertFalse(granted.get().createProcess());
        }
        try (Context context = builder().option("python.PosixModuleBackend", "elide").build()) {
            assertThrows(PolyglotException.class, () -> context.initialize("python"));
        }
        try (Context context = builder().build()) {
            assertEquals("java", context.eval("python", "__import__('__graalpython__').posix_module_backend()").asString());
        }
    }
}
