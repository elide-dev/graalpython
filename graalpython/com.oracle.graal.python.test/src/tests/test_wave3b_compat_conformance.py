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
import codecs
import datetime
import inspect
import io
import pickle
import socket
import sys
import time
import traceback
import unittest


class SubDate(datetime.date):
    pass


class Wave3BCompatConformanceTests(unittest.TestCase):
    def test_array_export_resize_and_reverse_pickle(self):
        a = array.array("i", [1, 2, 3, 4])
        mv = memoryview(a)
        with self.assertRaises(BufferError):
            a.append(5)
        with self.assertRaises(BufferError):
            a.pop()
        mv.release()
        a.append(5)
        self.assertEqual(list(a), [1, 2, 3, 4, 5])

        rev = reversed(a)
        self.assertEqual(next(rev), 5)
        unpickled = pickle.loads(pickle.dumps(rev))
        self.assertEqual(list(unpickled), [4, 3, 2, 1])

    def test_memoryview_uaf_guards(self):
        mv = memoryview(b"abcd")
        mv.release()
        with self.assertRaises(ValueError):
            hash(mv)

        class ReleasingIndex:
            def __init__(self, target):
                self.target = target

            def __index__(self):
                self.target.release()
                return 1

        mv2 = memoryview(b"abcd")
        with self.assertRaises(BufferError):
            mv2.hex(":", ReleasingIndex(mv2))

        ba = bytearray(b"abcd")

        class MutatingIndex:
            def __index__(self):
                ba.clear()
                return 1

        with self.assertRaises(BufferError):
            ba.hex(":", MutatingIndex())

    def test_pep688_python_buffer_protocol(self):
        events = []

        class CustomBuffer:
            def __init__(self, data):
                self._mv = memoryview(data)

            def __buffer__(self, flags):
                events.append(("acquire", flags))
                return self._mv

            def __release_buffer__(self, view):
                events.append(("release", bytes(view)))

        buf = CustomBuffer(bytearray(b"elide"))
        self.assertTrue(inspect.BufferFlags.SIMPLE == 0)
        with memoryview(buf) as view:
            self.assertEqual(bytes(view), b"elide")
            view[0] = ord("E")
        self.assertEqual(events[0][0], "acquire")
        self.assertEqual(events[1], ("release", b"Elide"))

        ro_mv = memoryview._from_flags(bytearray(b"abc"), inspect.BufferFlags.SIMPLE)
        self.assertFalse(ro_mv.readonly)
        ro_mv.release()
        with self.assertRaises(BufferError):
            memoryview._from_flags(b"abc", inspect.BufferFlags.WRITABLE)

    @unittest.skipUnless(sys.platform == "linux", "Linux-specific socket flags")
    def test_linux_socket_nonblock_and_cloexec(self):
        self.assertTrue(hasattr(socket, "SOCK_NONBLOCK"))
        self.assertTrue(hasattr(socket, "SOCK_CLOEXEC"))
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM | socket.SOCK_NONBLOCK | socket.SOCK_CLOEXEC)
        try:
            self.assertEqual(s.type, socket.SOCK_STREAM)
            self.assertFalse(s.getblocking())
        finally:
            s.close()

    def test_cjk_streamreader_and_errors_descriptor_and_long_callback_index(self):
        enc = codecs.getincrementalencoder("gbk")()
        with self.assertRaises(AttributeError):
            del enc.errors
        with self.assertRaises(TypeError):
            enc.errors = 123
        enc.errors = "ignore"
        self.assertEqual(enc.errors, "ignore")

        raw = "你好\n世界\n".encode("gbk")
        reader = codecs.getreader("gbk")(io.BytesIO(raw))
        self.assertEqual(reader.read(None), "你好\n世界\n")

        def huge_pos_handler(exc):
            return ("?", sys.maxsize + 1)

        codecs.register_error("test.wave3b_huge_pos", huge_pos_handler)
        with self.assertRaises(IndexError):
            "\U0001f40d".encode("ascii", "test.wave3b_huge_pos")
        with self.assertRaises(IndexError):
            b"\xff".decode("ascii", "test.wave3b_huge_pos")

    def test_str_getitem_huge_int_raises_index_error(self):
        with self.assertRaises(IndexError):
            _ = "hello"[1 << 100]
        with self.assertRaises(IndexError):
            _ = "hello"[-(1 << 100)]

    def test_datetime_comparisons_namespace_and_strftime(self):
        d = SubDate(2025, 1, 1)
        dt = datetime.datetime(2025, 1, 1, 0, 0)
        self.assertNotEqual(d, dt)
        self.assertNotEqual(dt, d)

        import _datetime

        self.assertFalse(hasattr(_datetime, "IsoCalendarDate"))

        surrogate_pair = "\ud83d\udc0d"
        self.assertEqual(dt.strftime(surrogate_pair), surrogate_pair)
        self.assertEqual(d.strftime(surrogate_pair), surrogate_pair)
        self.assertEqual(datetime.time(1, 2, 3).strftime(surrogate_pair), surrogate_pair)
        self.assertEqual(time.strftime(surrogate_pair, (2025, 1, 1, 0, 0, 0, 2, 1, -1)), surrogate_pair)

        class BadStr(str):
            def replace(self, *args):
                return None

        class BadTz(datetime.tzinfo):
            def utcoffset(self, dt_arg):
                return datetime.timedelta(0)

            def dst(self, dt_arg):
                return datetime.timedelta(0)

            def tzname(self, dt_arg):
                return BadStr("UTC")

        with self.assertRaises(TypeError):
            datetime.datetime(2025, 1, 1, tzinfo=BadTz()).strftime("%Z")
        with self.assertRaises(TypeError):
            datetime.time(1, 2, 3, tzinfo=BadTz()).strftime("%Z")

    def test_traceback_suggestions_import_getattr_and_varnames_order(self):
        class A:
            blech = 1

            def __getattr__(self, name):
                raise AttributeError

        try:
            getattr(A(), "bluch")
        except AttributeError as exc:
            formatted = "".join(traceback.TracebackException.from_exception(exc).format_exception_only())
            self.assertIn("blech", formatted)

        try:
            exec("from math import sinx", {})
        except ImportError as exc:
            self.assertEqual(exc.name_from, "sinx")
            formatted = "".join(traceback.TracebackException.from_exception(exc).format_exception_only())
            self.assertIn("'sin'?", formatted)

        def check_varnames_order():
            blucha = None
            bluc = None
            return (blucha, bluc)

        self.assertEqual(check_varnames_order.__code__.co_varnames, ("blucha", "bluc"))


if __name__ == "__main__":
    unittest.main()
