# Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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

import array
import builtins
import cProfile
import difflib
import io
import os
import socket
import subprocess
import sys
import tempfile
import threading
import time
import tokenize
import unittest
import xml.sax
import zipimport


IS_POSIX = sys.platform != "win32"
if IS_POSIX:
    import fcntl

IS_NATIVE_POSIX = (
    IS_POSIX
    and hasattr(builtins, "__graalpython__")
    and builtins.__graalpython__.posix_module_backend() == "native"
)


class Release23RegressionTests(unittest.TestCase):
    @unittest.skipUnless(
        IS_POSIX and (not hasattr(builtins, "__graalpython__") or builtins.__graalpython__.posix_module_backend() != "java"),
        "Requires native POSIX flock",
    )
    def test_flock_releases_gil_across_threads(self):
        with tempfile.NamedTemporaryFile() as tmp:
            fd1 = os.open(tmp.name, os.O_RDWR)
            fd2 = os.open(tmp.name, os.O_RDWR)
            try:
                fcntl.flock(fd1, fcntl.LOCK_EX)
                started = threading.Event()
                acquired = threading.Event()

                def worker():
                    started.set()
                    fcntl.flock(fd2, fcntl.LOCK_EX)
                    acquired.set()
                    fcntl.flock(fd2, fcntl.LOCK_UN)

                t = threading.Thread(target=worker, daemon=True)
                t.start()
                self.assertTrue(started.wait(timeout=5.0))
                # Give worker time to enter blocking flock(); main thread must not deadlock on GIL.
                time.sleep(0.05)
                self.assertFalse(acquired.is_set())
                fcntl.flock(fd1, fcntl.LOCK_UN)
                self.assertTrue(acquired.wait(timeout=5.0))
                t.join(timeout=5.0)
            finally:
                os.close(fd1)
                os.close(fd2)

    def test_utf32_partial_replacement_decoding(self):
        self.assertEqual(b"\x01".decode("utf-32-le", "replace"), "\ufffd")
        self.assertEqual(b"\x01\x02\x03".decode("utf-32-be", "replace"), "\ufffd")
        self.assertEqual(b"\xff\xfe\x00\x00\x01".decode("utf-32", "replace"), "\ufffd")

    def test_utf7_coding_cookie_compiles(self):
        src = b"# coding: U7\nx = '+AEE-'\n"
        ns = {}
        exec(compile(src, "<u7-test>", "exec"), ns)
        self.assertEqual(ns["x"], "A")

    def test_fstring_primary_syntax_error_not_overwritten(self):
        with self.assertRaises(SyntaxError) as ctx:
            compile("f'{3:{{>10}'", "<fstring>", "eval")
        self.assertNotIn("expecting '}'", ctx.exception.msg)

    def test_tokenize_indentation_error_populates_text(self):
        bad_line = "  if True:\n    pass\n   pass\n"
        with self.assertRaises(IndentationError) as ctx:
            list(tokenize.generate_tokens(io.StringIO(bad_line).readline))
        self.assertIsNotNone(ctx.exception.text)
        self.assertIn("pass", ctx.exception.text)

    def test_pyexpat_incomplete_root_column_number(self):
        parser = xml.sax.make_parser()
        parser.setContentHandler(xml.sax.ContentHandler())
        with self.assertRaises(xml.sax.SAXParseException) as ctx:
            parser.feed("<foo>")
            parser.close()
        self.assertEqual(ctx.exception.getColumnNumber(), 5)

    def test_zipimport_spec_populated(self):
        self.assertIsNotNone(zipimport.__spec__)
        if getattr(zipimport.__spec__, "loader_state", None) is not None:
            self.assertIsNotNone(zipimport.__spec__.loader_state.filename)


class Wave4DispatchAndDictTests(unittest.TestCase):
    def test_int_and_long_dict_keys_and_rebound_builtin_methods(self):
        d = {}
        for i in range(300, 360):
            d[i] = i * 2
            big = (1 << 40) + i
            d[big] = i * 3
        for _ in range(5):
            get = d.get
            setdefault = d.setdefault
            self.assertEqual(get(325), 650)
            self.assertEqual(get((1 << 40) + 325), 975)
            self.assertEqual(setdefault(999, 42), 42)

        buf = [1, 2, 3]
        for _ in range(5):
            pop = buf.pop
            append = buf.append
            v = pop()
            append(v)
        self.assertEqual(buf, [1, 2, 3])

        sm = difflib.SequenceMatcher(None, "abxcd" * 10, "abycd" * 10)
        self.assertGreater(sm.ratio(), 0.75)


@unittest.skipUnless(IS_POSIX and hasattr(socket.socket, "sendmsg"), "Requires POSIX sendmsg/recvmsg")
class PosixSendmsgRecvmsgTests(unittest.TestCase):
    def test_cmsg_macros(self):
        import asyncio

        self.assertGreaterEqual(os.sysconf("SC_IOV_MAX"), 16)
        self.assertTrue(hasattr(asyncio, "BaseEventLoop"))
        cmsg_len = socket.CMSG_LEN(4)
        cmsg_space = socket.CMSG_SPACE(4)
        self.assertGreaterEqual(cmsg_len, 4)
        self.assertGreaterEqual(cmsg_space, cmsg_len)
        with self.assertRaises(OverflowError):
            socket.CMSG_LEN(-1)

    def test_tcp_sendmsg_recvmsg_and_recvmsg_into(self):
        s1, s2 = socket.socketpair()
        try:
            sent = s1.sendmsg([b"hel", b"lo ", b"world"])
            self.assertEqual(sent, 11)
            data, ancdata, flags, addr = s2.recvmsg(32)
            self.assertEqual(data, b"hello world")
            self.assertEqual(ancdata, [])

            s1.sendmsg([b"abcdef"])
            b1 = bytearray(3)
            b2 = bytearray(5)
            nbytes, ancdata2, flags2, addr2 = s2.recvmsg_into([b1, b2])
            self.assertEqual(nbytes, 6)
            self.assertEqual(bytes(b1), b"abc")
            self.assertEqual(bytes(b2[:3]), b"def")
        finally:
            s1.close()
            s2.close()

    @unittest.skipUnless(
        IS_NATIVE_POSIX and hasattr(socket, "AF_UNIX") and hasattr(socket, "SCM_RIGHTS"),
        "Requires native POSIX AF_UNIX and SCM_RIGHTS",
    )
    def test_unix_scm_rights_fd_passing(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            sock_path = os.path.join(tmpdir, "s")
            srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            s1 = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            s2 = None
            r_fd, w_fd = os.pipe()
            received_fd = None
            try:
                srv.bind(sock_path)
                srv.listen(1)
                s1.connect(sock_path)
                s2, _ = srv.accept()
                os.write(w_fd, b"ping")
                fds = array.array("i", [r_fd])
                s1.sendmsg([b"F"], [(socket.SOL_SOCKET, socket.SCM_RIGHTS, fds)])
                msg, ancdata, flags, _ = s2.recvmsg(16, socket.CMSG_SPACE(fds.itemsize))
                self.assertEqual(msg, b"F")
                self.assertEqual(len(ancdata), 1)
                cmsg_level, cmsg_type, cmsg_data = ancdata[0]
                self.assertEqual(cmsg_level, socket.SOL_SOCKET)
                self.assertEqual(cmsg_type, socket.SCM_RIGHTS)
                recv_fds = array.array("i")
                recv_fds.frombytes(cmsg_data[: len(cmsg_data) - (len(cmsg_data) % recv_fds.itemsize)])
                received_fd = recv_fds[0]
                self.assertEqual(os.read(received_fd, 4), b"ping")
            finally:
                srv.close()
                s1.close()
                if s2 is not None:
                    s2.close()
                os.close(r_fd)
                os.close(w_fd)
                if received_fd is not None:
                    os.close(received_fd)


class SysMonitoringTests(unittest.TestCase):
    TOOL = 2

    def tearDown(self):
        m = sys.monitoring
        if m.get_tool(self.TOOL) is not None:
            m.set_events(self.TOOL, 0)
            m.free_tool_id(self.TOOL)

    def test_basic_events_and_disable(self):
        m = sys.monitoring
        E = m.events
        self.assertNotIn("sys.monitoring", sys.builtin_module_names)
        m.use_tool_id(self.TOOL, "release23_test")
        self.assertEqual(m.get_tool(self.TOOL), "release23_test")

        seen = []

        def on_start(code, offset):
            if code is target.__code__:
                seen.append(("start", offset))

        def on_return(code, offset, retval):
            if code is target.__code__:
                seen.append(("return", retval))

        line_hits = []

        def on_line(code, line):
            if code is target.__code__:
                line_hits.append(line)
                return m.DISABLE

        def target(x):
            y = x + 1
            return y * 2

        m.register_callback(self.TOOL, E.PY_START, on_start)
        m.register_callback(self.TOOL, E.PY_RETURN, on_return)
        m.register_callback(self.TOOL, E.LINE, on_line)
        m.set_events(self.TOOL, E.PY_START | E.PY_RETURN)
        m.set_local_events(self.TOOL, target.__code__, E.LINE)

        self.assertEqual(target(3), 8)
        self.assertEqual(target(4), 10)
        self.assertEqual([k for k, _ in seen], ["start", "return", "start", "return"])
        # Each line in target disabled itself after first hit, then restart_events re-enables it.
        first_round_hits = len(line_hits)
        self.assertEqual(first_round_hits, 2)
        m.restart_events()
        self.assertEqual(target(5), 12)
        self.assertEqual(len(line_hits), 4)

    def test_cprofile_reserves_profiler_tool_id(self):
        m = sys.monitoring
        prof = cProfile.Profile()
        prof.enable()
        try:
            self.assertEqual(m.get_tool(m.PROFILER_ID), "cProfile")
            with self.assertRaises(ValueError):
                m.use_tool_id(m.PROFILER_ID, "other")
        finally:
            prof.disable()
        self.assertIsNone(m.get_tool(m.PROFILER_ID))

    def test_caught_exception_and_branch_events(self):
        m = sys.monitoring
        E = m.events
        m.use_tool_id(self.TOOL, "release23_branch_test")

        def caught():
            try:
                1 / 0
            except Exception:
                pass

        events = []
        for ev, name in (
            (E.PY_START, "start"),
            (E.PY_RETURN, "return"),
            (E.RAISE, "raise"),
            (E.EXCEPTION_HANDLED, "exception_handled"),
            (E.BRANCH, "branch"),
            (E.JUMP, "jump"),
        ):
            m.register_callback(self.TOOL, ev, lambda *args, n=name: events.append(n))

        m.set_local_events(self.TOOL, caught.__code__, E.PY_START | E.PY_RETURN | E.BRANCH | E.JUMP)
        m.set_events(self.TOOL, E.RAISE | E.EXCEPTION_HANDLED)
        caught()
        self.assertEqual(events, ["start", "raise", "exception_handled", "branch", "return"])


if __name__ == "__main__":
    unittest.main()
