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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

/**
 * An in-memory host outside the runtime package. Its descriptor numbers, paths and process IDs are
 * synthetic. Unimplemented operations fail the test instead of reaching the local operating system.
 */
public class TestElidePosixSupport extends ElidePosixSupport {
    private final long pid;
    long slept;
    byte[] lastPath;
    byte[] written;
    int closed = -1;
    int directoriesClosed;
    long unmapped;

    public TestElidePosixSupport() {
        this(112233);
    }

    public TestElidePosixSupport(long pid) {
        this.pid = pid;
    }

    @Override
    @TruffleBoundary
    public Capabilities getCapabilities() {
        return Capabilities.EMULATED;
    }

    @Override
    @TruffleBoundary
    public void sleepNanos(long nanos) {
        slept += nanos;
    }

    @Override
    @TruffleBoundary
    public ResourceLimit getrlimit(int resource) throws PosixException {
        return new ResourceLimit(23, 42);
    }

    @Override
    @TruffleBoundary
    public int getPageSize() {
        return 8192;
    }

    @Override
    @TruffleBoundary
    public LoadAverage getloadavg() throws PosixException {
        return new LoadAverage(1.25, 2.5, 3.75);
    }

    @Override
    @TruffleBoundary
    public int cpuCount() {
        return 17;
    }

    @Override
    @TruffleBoundary
    public void urandom(byte[] target) throws PosixException {
        throw new PosixErrnoException(13, toTruffleStringUncached("test entropy denial"));
    }

    @Override
    @TruffleBoundary
    public int writeSignalWakeupByte(int fd, byte value) {
        throw new AssertionError("unexpected signal");
    }

    private static byte[] bytes(String name) {
        return name.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    @TruffleBoundary
    public long getpid() {
        return pid;
    }

    @Override
    @TruffleBoundary
    public Object getcwd() {
        return createRawPath(bytes("/guest"), false);
    }

    @Override
    @TruffleBoundary
    public Object gethostname() {
        return createCStringFromBytes(bytes("synthetic.invalid"));
    }

    @Override
    @TruffleBoundary
    public boolean hasGetpwentries() {
        return false;
    }

    @Override
    @TruffleBoundary
    public PwdResult getpwuid(long uid) {
        return new EncodedPwdResult(Buffer.wrap(bytes("user")), uid, 202, Buffer.wrap(bytes("/guest")), Buffer.wrap(bytes("/bin/test")));
    }

    @Override
    @TruffleBoundary
    public TruffleString strerror(int errorCode) {
        return toTruffleStringUncached("test errno " + errorCode);
    }

    @Override
    @TruffleBoundary
    public int openat(int dirFd, Object pathname, int flags, int mode) throws PosixException {
        byte[] path = getRawPathData(pathname);
        if (Arrays.equals(path, bytes("/dev/null"))) {
            throw new PosixErrnoException(13, strerror(13));
        }
        if (path.length == 0 || path[0] != '@') {
            throw new PosixErrnoException(2, strerror(2));
        }
        lastPath = path.clone();
        return 411;
    }

    @Override
    @TruffleBoundary
    public long[] fstatat(int dirFd, Object pathname, boolean followSymlinks) throws PosixException {
        throw new PosixErrnoException(2, strerror(2));
    }

    @Override
    @TruffleBoundary
    public long[] fstat(int fd) {
        long[] stat = new long[13];
        stat[ST_MODE] = fd == 411 ? 0100644 : 0020600;
        stat[ST_SIZE] = fd == 411 ? 7 : 0;
        return stat;
    }

    @Override
    @TruffleBoundary
    public long lseek(int fd, long offset, int how) throws PosixException {
        if (fd == 411) {
            return offset;
        }
        throw new PosixErrnoException(29, strerror(29));
    }

    @Override
    @TruffleBoundary
    public void setInheritable(int fd, boolean inheritable) {
        if (fd != 411 || inheritable) {
            throw new AssertionError("unexpected descriptor inheritance");
        }
    }

    @Override
    @TruffleBoundary
    public Buffer read(int fd, long length) throws PosixException {
        if (fd != 411) {
            throw new PosixErrnoException(9, strerror(9));
        }
        return Buffer.wrap(bytes("fixture")).withLength(Math.min(length, 3));
    }

    @Override
    @TruffleBoundary
    public long write(int fd, Buffer data) {
        if (fd == 411) {
            written = Arrays.copyOf(data.data, (int) data.length);
            return Math.min(2, data.length);
        }
        if (fd == 1 || fd == 2) {
            return data.length;
        }
        throw new AssertionError("unexpected write");
    }

    @Override
    @TruffleBoundary
    public int close(int fd) {
        closed = fd;
        return 0;
    }

    @Override
    @TruffleBoundary
    public SelectResult select(int[] readfds, int[] writefds, int[] errorfds, Timeval timeout) {
        if (!Arrays.equals(readfds, new int[]{411, 412}) || writefds.length != 0 || errorfds.length != 0 || timeout.getSeconds() != 0 || timeout.getMicroseconds() != 250000) {
            throw new AssertionError("unexpected select arguments");
        }
        return new SelectResult(new boolean[]{false, true}, new boolean[0], new boolean[0]);
    }

    @Override
    @TruffleBoundary
    public int fcntlInt(int fd, int cmd, int arg) {
        return fd + cmd + arg;
    }

    @Override
    @TruffleBoundary
    public int[] pipe() throws PosixException {
        return new int[]{710, 711};
    }

    @Override
    @TruffleBoundary
    public void poll(int[] fds, int[] events, int[] revents, int timeout) throws PosixException {
        if (fds.length != 1 || fds[0] != 710 || timeout != 17) {
            throw new AssertionError("unexpected poll arguments");
        }
        revents[0] = events[0];
    }

    @Override
    @TruffleBoundary
    public long[] waitpid(Node location, long pid, int options) throws PosixException {
        if (pid != 2090001 || options != 0) {
            throw new AssertionError("unexpected waitpid arguments");
        }
        return new long[]{pid, 0x1357};
    }

    @Override
    @TruffleBoundary
    public boolean wifexited(int status) {
        return status == 0x1357;
    }

    @Override
    @TruffleBoundary
    public int wexitstatus(int status) {
        return status == 0x1357 ? 41 : 0;
    }

    @Override
    @TruffleBoundary
    public int[] getTerminalSize(int fd) throws PosixException {
        return new int[]{123, 45};
    }

    @Override
    @TruffleBoundary
    public Object opendir(Object path) throws PosixException {
        return Arrays.asList(bytes("one"), bytes("two")).iterator();
    }

    @Override
    @TruffleBoundary
    public Object readdir(Object dirStream) throws PosixException {
        Iterator<?> entries = (Iterator<?>) dirStream;
        return entries.hasNext() ? entries.next() : null;
    }

    @Override
    @TruffleBoundary
    public Object dirEntryGetName(Object dirEntry) throws PosixException {
        return createRawPath((byte[]) dirEntry, false);
    }

    @Override
    @TruffleBoundary
    public void closedir(Object dirStream) throws PosixException {
        directoriesClosed++;
    }

    @Override
    @TruffleBoundary
    public Object mmap(Node location, long length, int prot, int flags, int fd, long offset, Object tagname) throws PosixException {
        if (fd != -1 || length != 10) {
            throw new AssertionError("expected an anonymous mapping");
        }
        return new byte[(int) length];
    }

    @Override
    @TruffleBoundary
    public byte mmapReadByte(Object mmap, long index) throws PosixException {
        return ((byte[]) mmap)[(int) index];
    }

    @Override
    @TruffleBoundary
    public void mmapWriteByte(Object mmap, long index, byte value) throws PosixException {
        ((byte[]) mmap)[(int) index] = value;
    }

    @Override
    @TruffleBoundary
    public int mmapReadBytes(Object mmap, long index, byte[] bytes, int length) throws PosixException {
        System.arraycopy(mmap, (int) index, bytes, 0, length);
        return length;
    }

    @Override
    @TruffleBoundary
    public void mmapWriteBytes(Object mmap, long index, byte[] bytes, int length) throws PosixException {
        System.arraycopy(bytes, 0, mmap, (int) index, length);
    }

    @Override
    @TruffleBoundary
    public void mmapUnmap(Object mmap, long length) throws PosixException {
        unmapped = length;
    }

    // Generated from the remaining abstract PosixSupport declarations. Keeping the signatures here
    // makes adding or changing an operation a compile-time check of this external implementation.
    // @formatter:off
    @Override @TruffleBoundary public long semOpen(Object name, int openFlags, int mode, int value) throws PosixException {
        throw new AssertionError("unexpected semOpen");
    }
    @Override @TruffleBoundary public void semClose(long handle) throws PosixException {
        throw new AssertionError("unexpected semClose");
    }
    @Override @TruffleBoundary public void semUnlink(Object name) throws PosixException {
        throw new AssertionError("unexpected semUnlink");
    }
    @Override @TruffleBoundary public int shmOpen(Object name, int openFlags, int mode) throws PosixException {
        throw new AssertionError("unexpected shmOpen");
    }
    @Override @TruffleBoundary public void shmUnlink(Object name) throws PosixException {
        throw new AssertionError("unexpected shmUnlink");
    }
    @Override @TruffleBoundary public int semGetValue(long handle) throws PosixException {
        throw new AssertionError("unexpected semGetValue");
    }
    @Override @TruffleBoundary public void semPost(long handle) throws PosixException {
        throw new AssertionError("unexpected semPost");
    }
    @Override @TruffleBoundary public void semWait(long handle) throws PosixException {
        throw new AssertionError("unexpected semWait");
    }
    @Override @TruffleBoundary public boolean semTryWait(long handle) throws PosixException {
        throw new AssertionError("unexpected semTryWait");
    }
    @Override @TruffleBoundary public boolean semTimedWait(Node location, long handle, long deadlineNs) throws PosixException {
        throw new AssertionError("unexpected semTimedWait");
    }
    @Override @TruffleBoundary public PwdResult getpwnam(Object name) throws PosixException {
        throw new AssertionError("unexpected getpwnam");
    }
    @Override @TruffleBoundary public PwdResult[] getpwentries() throws PosixException {
        throw new AssertionError("unexpected getpwentries");
    }
    @Override @TruffleBoundary public int socket(int domain, int type, int protocol) throws PosixException {
        throw new AssertionError("unexpected socket");
    }
    @Override @TruffleBoundary public int[] socketpair(int domain, int type, int protocol) throws PosixException {
        throw new AssertionError("unexpected socketpair");
    }
    @Override @TruffleBoundary public AcceptResult accept(int sockfd) throws PosixException {
        throw new AssertionError("unexpected accept");
    }
    @Override @TruffleBoundary public void bind(int sockfd, UniversalSockAddr addr) throws PosixException {
        throw new AssertionError("unexpected bind");
    }
    @Override @TruffleBoundary public void connect(int sockfd, UniversalSockAddr addr) throws PosixException {
        throw new AssertionError("unexpected connect");
    }
    @Override @TruffleBoundary public void listen(int sockfd, int backlog) throws PosixException {
        throw new AssertionError("unexpected listen");
    }
    @Override @TruffleBoundary public UniversalSockAddr getpeername(int sockfd) throws PosixException {
        throw new AssertionError("unexpected getpeername");
    }
    @Override @TruffleBoundary public UniversalSockAddr getsockname(int sockfd) throws PosixException {
        throw new AssertionError("unexpected getsockname");
    }
    @Override @TruffleBoundary public int send(int sockfd, byte[] buf, int offset, int len, int flags) throws PosixException {
        throw new AssertionError("unexpected send");
    }
    @Override @TruffleBoundary public int sendto(int sockfd, byte[] buf, int offset, int len, int flags, UniversalSockAddr destAddr) throws PosixException {
        throw new AssertionError("unexpected sendto");
    }
    @Override @TruffleBoundary public int recv(int sockfd, byte[] buf, int offset, int len, int flags) throws PosixException {
        throw new AssertionError("unexpected recv");
    }
    @Override @TruffleBoundary public RecvfromResult recvfrom(int sockfd, byte[] buf, int offset, int len, int flags) throws PosixException {
        throw new AssertionError("unexpected recvfrom");
    }
    @Override @TruffleBoundary public void shutdown(int sockfd, int how) throws PosixException {
        throw new AssertionError("unexpected shutdown");
    }
    @Override @TruffleBoundary public int getsockopt(int sockfd, int level, int optname, byte[] optval, int optlen) throws PosixException {
        throw new AssertionError("unexpected getsockopt");
    }
    @Override @TruffleBoundary public void setsockopt(int sockfd, int level, int optname, byte[] optval, int optlen) throws PosixException {
        throw new AssertionError("unexpected setsockopt");
    }
    @Override @TruffleBoundary public int inet_addr(Object src) {
        throw new AssertionError("unexpected inet_addr");
    }
    @Override @TruffleBoundary public int inet_aton(Object src) throws InvalidAddressException {
        throw new AssertionError("unexpected inet_aton");
    }
    @Override @TruffleBoundary public Object inet_ntoa(int address) {
        throw new AssertionError("unexpected inet_ntoa");
    }
    @Override @TruffleBoundary public byte[] inet_pton(int family, Object src) throws PosixException, InvalidAddressException {
        throw new AssertionError("unexpected inet_pton");
    }
    @Override @TruffleBoundary public Object inet_ntop(int family, byte[] src) throws PosixException {
        throw new AssertionError("unexpected inet_ntop");
    }
    @Override @TruffleBoundary public Object[] getnameinfo(UniversalSockAddr addr, int flags) throws UnsupportedPosixFeatureException, GetAddrInfoException {
        throw new AssertionError("unexpected getnameinfo");
    }
    @Override @TruffleBoundary public AddrInfoCursor getaddrinfo(Object node, Object service, int family, int sockType, int protocol, int flags) throws UnsupportedPosixFeatureException, GetAddrInfoException {
        throw new AssertionError("unexpected getaddrinfo");
    }
    @Override @TruffleBoundary public int fcntlBytes(int fd, int cmd, byte[] arg) throws PosixException {
        throw new AssertionError("unexpected fcntlBytes");
    }
    @Override @TruffleBoundary public int ioctlBytes(int fd, long request, byte[] arg) throws PosixException {
        throw new AssertionError("unexpected ioctlBytes");
    }
    @Override @TruffleBoundary public int ioctlInt(int fd, long request, int arg) throws PosixException {
        throw new AssertionError("unexpected ioctlInt");
    }
    @Override @TruffleBoundary public UniversalSockAddr createUniversalSockAddrInet4(Inet4SockAddr src) {
        throw new AssertionError("unexpected createUniversalSockAddrInet4");
    }
    @Override @TruffleBoundary public UniversalSockAddr createUniversalSockAddrInet6(Inet6SockAddr src) {
        throw new AssertionError("unexpected createUniversalSockAddrInet6");
    }
    @Override @TruffleBoundary public UniversalSockAddr createUniversalSockAddrUnix(UnixSockAddr src) throws UnsupportedPosixFeatureException, InvalidUnixSocketPathException {
        throw new AssertionError("unexpected createUniversalSockAddrUnix");
    }
    @Override @TruffleBoundary public void raise(int signal) throws PosixException {
        throw new AssertionError("unexpected raise");
    }
    @Override @TruffleBoundary public int alarm(int seconds) throws PosixException {
        throw new AssertionError("unexpected alarm");
    }
    @Override @TruffleBoundary public Timeval[] getitimer(int which) throws PosixException {
        throw new AssertionError("unexpected getitimer");
    }
    @Override @TruffleBoundary public Timeval[] setitimer(int which, Timeval delay, Timeval interval) throws PosixException {
        throw new AssertionError("unexpected setitimer");
    }
    @Override @TruffleBoundary public void signalSelf(int signal) throws PosixException {
        throw new AssertionError("unexpected signalSelf");
    }
    @Override @TruffleBoundary public void kill(long pid, int signal) throws PosixException {
        throw new AssertionError("unexpected kill");
    }
    @Override @TruffleBoundary public void killpg(long pid, int signal) throws PosixException {
        throw new AssertionError("unexpected killpg");
    }
    @Override @TruffleBoundary public boolean wcoredump(int status) {
        throw new AssertionError("unexpected wcoredump");
    }
    @Override @TruffleBoundary public boolean wifcontinued(int status) {
        throw new AssertionError("unexpected wifcontinued");
    }
    @Override @TruffleBoundary public boolean wifstopped(int status) {
        throw new AssertionError("unexpected wifstopped");
    }
    @Override @TruffleBoundary public boolean wifsignaled(int status) {
        throw new AssertionError("unexpected wifsignaled");
    }
    @Override @TruffleBoundary public int wtermsig(int status) {
        throw new AssertionError("unexpected wtermsig");
    }
    @Override @TruffleBoundary public int wstopsig(int status) {
        throw new AssertionError("unexpected wstopsig");
    }
    @Override @TruffleBoundary public long getuid() {
        return 101;
    }
    @Override @TruffleBoundary public long geteuid() throws UnsupportedPosixFeatureException {
        return 102;
    }
    @Override @TruffleBoundary public long getgid() {
        return 202;
    }
    @Override @TruffleBoundary public long getegid() throws UnsupportedPosixFeatureException {
        return 203;
    }
    @Override @TruffleBoundary public long getppid() throws UnsupportedPosixFeatureException {
        throw new AssertionError("unexpected getppid");
    }
    @Override @TruffleBoundary public long getpgid(long pid) throws PosixException {
        throw new AssertionError("unexpected getpgid");
    }
    @Override @TruffleBoundary public void setpgid(long pid, long pgid) throws PosixException {
        throw new AssertionError("unexpected setpgid");
    }
    @Override @TruffleBoundary public long getpgrp() throws UnsupportedPosixFeatureException {
        throw new AssertionError("unexpected getpgrp");
    }
    @Override @TruffleBoundary public long getsid(long pid) throws PosixException {
        throw new AssertionError("unexpected getsid");
    }
    @Override @TruffleBoundary public long setsid() throws PosixException {
        throw new AssertionError("unexpected setsid");
    }
    @Override @TruffleBoundary public long[] getgroups() throws PosixException {
        throw new AssertionError("unexpected getgroups");
    }
    @Override @TruffleBoundary public RusageResult getrusage(int who) throws PosixException {
        throw new AssertionError("unexpected getrusage");
    }
    @Override @TruffleBoundary public OpenPtyResult openpty() throws PosixException {
        throw new AssertionError("unexpected openpty");
    }
    @Override @TruffleBoundary public Object ctermid() throws PosixException {
        throw new AssertionError("unexpected ctermid");
    }
    @Override @TruffleBoundary public void setenv(Object name, Object value, boolean overwrite) throws PosixException {
        throw new AssertionError("unexpected setenv");
    }
    @Override @TruffleBoundary public void unsetenv(Object name) throws PosixException {
        throw new AssertionError("unexpected unsetenv");
    }
    @Override @TruffleBoundary public int forkExec(Object[] executables, Object[] args, Object cwd, Object[] env, int stdinReadFd, int stdinWriteFd, int stdoutReadFd, int stdoutWriteFd,
                    int stderrReadFd, int stderrWriteFd, int errPipeReadFd, int errPipeWriteFd, boolean closeFds, boolean restoreSignals, boolean callSetsid, int pgidToSet, int[] fdsToKeep,
                    boolean allowVFork) throws PosixException {
        throw new AssertionError("unexpected forkExec");
    }
    @Override @TruffleBoundary public void execv(Object pathname, Object[] args) throws PosixException {
        throw new AssertionError("unexpected execv");
    }
    @Override @TruffleBoundary public int system(Object command) {
        throw new AssertionError("unexpected system");
    }
    @Override @TruffleBoundary public void mmapFlush(Object mmap, long offset, long length) throws PosixException {
        throw new AssertionError("unexpected mmapFlush");
    }
    @Override @TruffleBoundary public long mmapGetPointer(Object mmap) throws UnsupportedPosixFeatureException {
        throw new AssertionError("unexpected mmapGetPointer");
    }
    @Override @TruffleBoundary public TruffleString winerror(int errorCode) {
        throw new AssertionError("unexpected winerror");
    }
    @Override @TruffleBoundary public int umask(int mask) throws PosixException {
        throw new AssertionError("unexpected umask");
    }
    @Override @TruffleBoundary public long getOsfHandle(int fd) throws PosixException {
        throw new AssertionError("unexpected getOsfHandle");
    }
    @Override @TruffleBoundary public int openOsfHandle(long handle, int flags) throws PosixException {
        throw new AssertionError("unexpected openOsfHandle");
    }
    @Override @TruffleBoundary public int setMode(int fd, int mode) throws PosixException {
        throw new AssertionError("unexpected setMode");
    }
    @Override @TruffleBoundary public void msvcrtLocking(int fd, int mode, long nbytes) throws PosixException {
        throw new AssertionError("unexpected msvcrtLocking");
    }
    @Override @TruffleBoundary public int msvcrtKbhit() throws PosixException {
        throw new AssertionError("unexpected msvcrtKbhit");
    }
    @Override @TruffleBoundary public boolean supportsVirtualTerminal() {
        return false;
    }
    @Override @TruffleBoundary public void ftruncate(int fd, long length) throws PosixException {
        throw new AssertionError("unexpected ftruncate");
    }
    @Override @TruffleBoundary public void truncate(Object path, long length) throws PosixException {
        throw new AssertionError("unexpected truncate");
    }
    @Override @TruffleBoundary public void fsync(int fd) throws PosixException {
        throw new AssertionError("unexpected fsync");
    }
    @Override @TruffleBoundary public void flock(int fd, int operation) throws PosixException {
        throw new AssertionError("unexpected flock");
    }
    @Override @TruffleBoundary public void fcntlLock(int fd, boolean blocking, int lockType, int whence, long start, long length) throws PosixException {
        throw new AssertionError("unexpected fcntlLock");
    }
    @Override @TruffleBoundary public boolean getBlocking(int fd) throws PosixException {
        return true;
    }
    @Override @TruffleBoundary public void setBlocking(int fd, boolean blocking) throws PosixException {
        throw new AssertionError("unexpected setBlocking");
    }
    @Override @TruffleBoundary public long sysconf(int name) throws PosixException {
        return 4096;
    }
    @Override @TruffleBoundary public int getWindowsConsoleType(int fd) {
        return 0;
    }
    @Override @TruffleBoundary public long writeWindowsConsole(int fd, Buffer data) throws PosixException {
        throw new AssertionError("unexpected writeWindowsConsole");
    }
    @Override @TruffleBoundary public int dup(int fd) throws PosixException {
        throw new AssertionError("unexpected dup");
    }
    @Override @TruffleBoundary public int dup2(int fd, int fd2, boolean inheritable) throws PosixException {
        throw new AssertionError("unexpected dup2");
    }
    @Override @TruffleBoundary public boolean getInheritable(int fd) throws PosixException {
        return false;
    }
    @Override @TruffleBoundary public long[] statvfs(Object path) throws PosixException {
        throw new AssertionError("unexpected statvfs");
    }
    @Override @TruffleBoundary public long[] fstatvfs(int fd) throws PosixException {
        throw new AssertionError("unexpected fstatvfs");
    }
    @Override @TruffleBoundary public Object[] uname() throws PosixException {
        throw new AssertionError("unexpected uname");
    }
    @Override @TruffleBoundary public WindowsVersion getWindowsVersion() throws PosixException {
        throw new AssertionError("unexpected getWindowsVersion");
    }
    @Override @TruffleBoundary public void unlinkat(int dirFd, Object pathname, boolean rmdir) throws PosixException {
        throw new AssertionError("unexpected unlinkat");
    }
    @Override @TruffleBoundary public void linkat(int oldFdDir, Object oldPath, int newFdDir, Object newPath, int flags) throws PosixException {
        throw new AssertionError("unexpected linkat");
    }
    @Override @TruffleBoundary public void symlinkat(Object target, int linkpathDirFd, Object linkpath, boolean targetIsDirectory) throws PosixException {
        throw new AssertionError("unexpected symlinkat");
    }
    @Override @TruffleBoundary public void mkdirat(int dirFd, Object pathname, int mode) throws PosixException {
        throw new AssertionError("unexpected mkdirat");
    }
    @Override @TruffleBoundary public void chdir(Object path) throws PosixException {
        throw new AssertionError("unexpected chdir");
    }
    @Override @TruffleBoundary public void fchdir(int fd) throws PosixException {
        throw new AssertionError("unexpected fchdir");
    }
    @Override @TruffleBoundary public boolean isatty(int fd) {
        return false;
    }
    @Override @TruffleBoundary public Object fdopendir(int fd) throws PosixException {
        throw new AssertionError("unexpected fdopendir");
    }
    @Override @TruffleBoundary public void rewinddir(Object dirStream) {
        throw new AssertionError("unexpected rewinddir");
    }
    @Override @TruffleBoundary public Object dirEntryGetPath(Object dirEntry, Object scandirPath) throws PosixException {
        throw new AssertionError("unexpected dirEntryGetPath");
    }
    @Override @TruffleBoundary public long dirEntryGetInode(Object dirEntry) throws PosixException {
        throw new AssertionError("unexpected dirEntryGetInode");
    }
    @Override @TruffleBoundary public int dirEntryGetType(Object dirEntry) {
        throw new AssertionError("unexpected dirEntryGetType");
    }
    @Override @TruffleBoundary public void utimensat(int dirFd, Object pathname, long[] timespec, boolean followSymlinks) throws PosixException {
        throw new AssertionError("unexpected utimensat");
    }
    @Override @TruffleBoundary public void futimens(int fd, long[] timespec) throws PosixException {
        throw new AssertionError("unexpected futimens");
    }
    @Override @TruffleBoundary public void futimes(int fd, Timeval[] timeval) throws PosixException {
        throw new AssertionError("unexpected futimes");
    }
    @Override @TruffleBoundary public void lutimes(Object filename, Timeval[] timeval) throws PosixException {
        throw new AssertionError("unexpected lutimes");
    }
    @Override @TruffleBoundary public void utimes(Object filename, Timeval[] timeval) throws PosixException {
        throw new AssertionError("unexpected utimes");
    }
    @Override @TruffleBoundary public void renameat(int oldDirFd, Object oldPath, int newDirFd, Object newPath) throws PosixException {
        throw new AssertionError("unexpected renameat");
    }
    @Override @TruffleBoundary public void replaceat(int oldDirFd, Object oldPath, int newDirFd, Object newPath) throws PosixException {
        throw new AssertionError("unexpected replaceat");
    }
    @Override @TruffleBoundary public boolean faccessat(int dirFd, Object path, int mode, boolean effectiveIds, boolean followSymlinks) throws UnsupportedPosixFeatureException {
        throw new AssertionError("unexpected faccessat");
    }
    @Override @TruffleBoundary public void fchmodat(int dirFd, Object path, int mode, boolean followSymlinks) throws PosixException {
        throw new AssertionError("unexpected fchmodat");
    }
    @Override @TruffleBoundary public void fchmod(int fd, int mode) throws PosixException {
        throw new AssertionError("unexpected fchmod");
    }
    @Override @TruffleBoundary public void fchownat(int dirFd, Object pathname, long owner, long group, boolean followSymlinks) throws PosixException {
        throw new AssertionError("unexpected fchownat");
    }
    @Override @TruffleBoundary public void fchown(int fd, long owner, long group) throws PosixException {
        throw new AssertionError("unexpected fchown");
    }
    @Override @TruffleBoundary public Object readlinkat(int dirFd, Object path) throws PosixException {
        throw new AssertionError("unexpected readlinkat");
    }
    @Override @TruffleBoundary public Object getFinalPathName(Object path) throws PosixException {
        throw new AssertionError("unexpected getFinalPathName");
    }
    @Override @TruffleBoundary public Object findFirstFile(Object path) throws PosixException {
        throw new AssertionError("unexpected findFirstFile");
    }
    // @formatter:on
}
