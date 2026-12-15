# Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
# DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
#
# The Universal Permissive License (UPL), Version 1.0
#
# Subject to the condition set forth below, permission is hereby granted to any
# person obtaining a copy of this software, associated documentation and/or
# data (collectively the "Software"), free of charge and under any and all
# copyright rights in the Software, and any and all patent rights owned or
# freely licensable by each licensor hereunder covering either (i) the
# unmodified Software as contributed to or provided by such licensor, or (ii)
# the Larger Works (as defined below), to deal in both
#
# (a) the Software, and
#
# (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
# one is included with the Software each a "Larger Work" to which the Software
# is contributed by such licensors),
#
# without restriction, including without limitation the rights to copy, create
# derivative works of, display, perform, and distribute the Software and make,
# use, sell, offer for sale, import, export, have made, and have sold the
# Software and the Larger Work(s), and to sublicense the foregoing rights on
# either these or other terms.
#
# This license is subject to the following condition:
#
# The above copyright notice and either this complete permission notice or at a
# minimum a reference to the UPL must be included in all copies or substantial
# portions of the Software.
#
# THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
# IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
# FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
# AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
# LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
# OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
# SOFTWARE.

try:
    __graalpython__.posix_module_backend()
except:
    class GP:
        def posix_module_backend(self):
            return 'cpython'
    __graalpython__ = GP()

import os
import subprocess
import sys
import tempfile
import time
import unittest

if sys.platform != 'win32':
    import fcntl

PREFIX = 'select_graalpython_test'
TEMP_DIR = tempfile.gettempdir()
TEST_FILENAME = f'{PREFIX}_{os.getpid()}_tmp_fcntl'
TEST_FILENAME_FULL_PATH = os.path.join(TEMP_DIR, TEST_FILENAME)

def log(msg):
    # print(msg)
    pass

def python_flock_interacts_with_sh_flock(python_flock_type, sh_flock_type, should_block):
    os.close(os.open(TEST_FILENAME_FULL_PATH, os.O_WRONLY | os.O_CREAT))
    file = os.open(TEST_FILENAME_FULL_PATH, os.O_WRONLY)
    p = None
    try:
        fcntl.flock(file, python_flock_type)
        p = subprocess.Popen("flock -%s %s -c 'exit 42'" % (sh_flock_type, TEST_FILENAME_FULL_PATH), shell=True)
        if should_block:
            log("sleeping...")
            time.sleep(0.25)
            assert p.poll() is None # the process should be still waiting for the lock
            log("unlocking the file...")
            fcntl.flock(file, fcntl.LOCK_UN) # release the lock
        log("checking the retcode...")
        retcode = p.wait(timeout=5)
        assert retcode == 42
        log(f"{retcode=}")
    finally:
        if p is not None and p.poll() is None:
            p.terminate()
            p.wait(timeout=2)
        fcntl.flock(file, fcntl.LOCK_UN)
        os.close(file)

class FcntlTests(unittest.TestCase):
    @unittest.skipIf(sys.platform == 'win32', 'Requires fcntl')
    def test_ioctl_audit(self):
        class AuditCalled(Exception):
            pass

        def hook(event, args):
            if active and event == 'fcntl.ioctl':
                raise AuditCalled(args)

        active = True
        sys.addaudithook(hook)
        try:
            with self.assertRaises(AuditCalled) as called:
                fcntl.ioctl(0, 0, 0)
            self.assertEqual(called.exception.args[0], (0, 0, 0))
        finally:
            # Audit hooks remain registered for the lifetime of the interpreter.
            active = False

    @unittest.skipIf(sys.platform == 'win32', 'Requires POSIX pipes')
    def test_pipe_blocking(self):
        reader, writer = os.pipe()
        try:
            for fd in (reader, writer):
                for blocking in (False, True):
                    os.set_blocking(fd, blocking)
                    self.assertEqual(os.get_blocking(fd), blocking)
        finally:
            os.close(reader)
            os.close(writer)

    @unittest.skipUnless(__graalpython__.posix_module_backend() != 'java', 'No support in Truffle API (GR-28740)')
    @unittest.skipUnless(sys.platform != 'darwin', 'MacOSX does not have flock utility')
    @unittest.skipUnless(sys.platform != 'win32', 'Windows does not have flock utility')
    def test_flock_x_and_x(self):
        python_flock_interacts_with_sh_flock(fcntl.LOCK_EX, 'x', should_block=True)

    @unittest.skipUnless(__graalpython__.posix_module_backend() != 'java', 'No support in Truffle API (GR-28740)')
    @unittest.skipUnless(sys.platform != 'darwin', 'MacOSX does not have flock utility')
    @unittest.skipUnless(sys.platform != 'win32', 'Windows does not have flock utility')
    def test_flock_x_and_s(self):
        python_flock_interacts_with_sh_flock(fcntl.LOCK_EX, 's', should_block=True)

    @unittest.skipUnless(__graalpython__.posix_module_backend() != 'java', 'No support in Truffle API (GR-28740)')
    @unittest.skipUnless(sys.platform != 'darwin', 'MacOSX does not have flock utility')
    @unittest.skipUnless(sys.platform != 'win32', 'Windows does not have flock utility')
    def test_flock_s_and_x(self):
        python_flock_interacts_with_sh_flock(fcntl.LOCK_SH, 'x', should_block=True)

    @unittest.skipUnless(__graalpython__.posix_module_backend() != 'java', 'No support in Truffle API (GR-28740)')
    @unittest.skipUnless(sys.platform != 'darwin', 'MacOSX does not have flock utility')
    @unittest.skipUnless(sys.platform != 'win32', 'Windows does not have flock utility')
    @unittest.skipUnless("graalpython" in os.environ.get("BITBUCKET_REPO_URL", "graalpython"), "Do not run this in auxillary CI jobs, it can be flaky")
    def test_flock_s_and_s(self):
        python_flock_interacts_with_sh_flock(fcntl.LOCK_SH, 's', should_block=False)


@unittest.skipUnless(sys.platform == 'linux', "Linux only test")
@unittest.skipUnless(__graalpython__.posix_module_backend() != 'java', "No ioctl in emulated backend")
class IoctlTests(unittest.TestCase):
    # Taken from CPython test_ioctl.py which unfortunately skips the whole file when not in a terminal
    def test_ioctl_signed_unsigned_code_param(self):
        import pty, termios, struct
        mfd, sfd = pty.openpty()
        try:
            if termios.TIOCSWINSZ < 0:
                set_winsz_opcode_maybe_neg = termios.TIOCSWINSZ
                set_winsz_opcode_pos = termios.TIOCSWINSZ & 0xffffffff
            else:
                set_winsz_opcode_pos = termios.TIOCSWINSZ
                set_winsz_opcode_maybe_neg, = struct.unpack("i",
                                                            struct.pack("I", termios.TIOCSWINSZ))

            our_winsz = struct.pack("HHHH",80,25,0,0)
            # test both with a positive and potentially negative ioctl code
            new_winsz = fcntl.ioctl(mfd, set_winsz_opcode_pos, our_winsz)
            new_winsz = fcntl.ioctl(mfd, set_winsz_opcode_maybe_neg, our_winsz)
        finally:
            os.close(mfd)
            os.close(sfd)


@unittest.skipIf(sys.platform == 'win32', 'Requires fcntl')
class DescriptorControlTests(unittest.TestCase):
    def test_descriptor_and_status_flags(self):
        reader, writer = os.pipe()
        try:
            for fd, mode in ((reader, os.O_RDONLY), (writer, os.O_WRONLY)):
                flags = fcntl.fcntl(fd, fcntl.F_GETFL)
                self.assertEqual(flags & os.O_ACCMODE, mode)
                self.assertEqual(fcntl.fcntl(fd, fcntl.F_SETFL, flags | os.O_NONBLOCK), 0)
                self.assertFalse(os.get_blocking(fd))
                self.assertTrue(fcntl.fcntl(fd, fcntl.F_GETFL) & os.O_NONBLOCK)
                fcntl.fcntl(fd, fcntl.F_SETFL, flags)
                self.assertTrue(os.get_blocking(fd))
                self.assertEqual(fcntl.fcntl(fd, fcntl.F_GETFD), fcntl.FD_CLOEXEC)
                self.assertEqual(fcntl.fcntl(fd, fcntl.F_SETFD, fcntl.FD_CLOEXEC), 0)
                self.assertFalse(os.get_inheritable(fd))
        finally:
            os.close(reader)
            os.close(writer)

    def test_fcntl_audit(self):
        class AuditCalled(Exception):
            pass

        def hook(event, args):
            if active and event == 'fcntl.fcntl':
                raise AuditCalled(args)

        active = True
        sys.addaudithook(hook)
        try:
            with self.assertRaises(AuditCalled) as called:
                fcntl.fcntl(0, fcntl.F_GETFD)
            self.assertEqual(called.exception.args[0], (0, fcntl.F_GETFD, None))
        finally:
            active = False

    def test_regular_file_status_after_dup(self):
        with tempfile.TemporaryDirectory() as directory:
            path = os.path.join(directory, 'flags')
            for mode, expected in (('w', os.O_WRONLY), ('r', os.O_RDONLY), ('a', os.O_WRONLY | os.O_APPEND)):
                with open(path, mode) as f:
                    duplicate = os.dup(f.fileno())
                    try:
                        flags = fcntl.fcntl(duplicate, fcntl.F_GETFL)
                        self.assertEqual(flags & (os.O_ACCMODE | os.O_APPEND), expected)
                    finally:
                        os.close(duplicate)

    def test_arguments(self):
        with tempfile.TemporaryFile() as f:
            fd = f.fileno()
            self.assertEqual(fcntl.fcntl(f, fcntl.F_GETFD), fcntl.fcntl(fd, fcntl.F_GETFD))
            with self.assertRaises(ValueError):
                fcntl.fcntl(f, fcntl.F_GETLK, b'x' * 1025)
            with self.assertRaises(ValueError):
                fcntl.fcntl(f, fcntl.F_GETLK, 'é' * 513)
            with self.assertRaises(TypeError):
                fcntl.fcntl(f, fcntl.F_SETFL, None)
        with self.assertRaises(OSError):
            fcntl.fcntl(fd, fcntl.F_GETFD)

    @unittest.skipIf(__graalpython__.posix_module_backend() == 'java', 'Requires native record locks')
    def test_getlk_returns_updated_bytes(self):
        import struct
        if sys.platform == 'darwin':
            fmt = 'qqihh'
            index = 3
        else:
            fmt = 'hhqqi'
            index = 0
        fields = [0] * 5
        fields[index] = fcntl.F_WRLCK
        query = struct.pack(fmt, *fields)
        with tempfile.TemporaryFile() as f:
            result = fcntl.fcntl(f, fcntl.F_GETLK, query)
        self.assertIsInstance(result, bytes)
        self.assertEqual(len(result), len(query))
        self.assertEqual(struct.unpack(fmt, result)[index], fcntl.F_UNLCK)

    @unittest.skipIf(__graalpython__.posix_module_backend() == 'java', 'Java descriptors are never inherited')
    def test_setfd_accepts_unsigned_mask(self):
        with tempfile.TemporaryFile() as f:
            self.assertEqual(fcntl.fcntl(f, fcntl.F_SETFD, 1 << 32), 0)
            self.assertTrue(os.get_inheritable(f.fileno()))
            self.assertEqual(fcntl.fcntl(f, fcntl.F_SETFD, (1 << 32) | fcntl.FD_CLOEXEC), 0)
            self.assertFalse(os.get_inheritable(f.fileno()))
