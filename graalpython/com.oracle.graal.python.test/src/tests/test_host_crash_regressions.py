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

from collections import deque
import io
import itertools
import unittest


class HostCrashRegressionsTest(unittest.TestCase):
    def test_function_code_and_kwdefaults_and_builtins(self):
        def func(a=1, *, b=2):
            return a, b

        with self.assertRaisesRegex(TypeError, "__code__ must be set to a code object"):
            func.__code__ = None
        with self.assertRaisesRegex(TypeError, "__code__ must be set to a code object"):
            del func.__code__

        self.assertEqual(func.__kwdefaults__, {"b": 2})
        func.__kwdefaults__ = None
        self.assertIsNone(func.__kwdefaults__)
        func.__kwdefaults__ = {"b": 4}
        self.assertEqual(func.__kwdefaults__, {"b": 4})
        with self.assertRaisesRegex(TypeError, "__kwdefaults__ must be set to a dict object"):
            func.__kwdefaults__ = [("b", 4)]
        del func.__kwdefaults__
        self.assertIsNone(func.__kwdefaults__)

        builtins_dict = __builtins__.__dict__ if not isinstance(__builtins__, dict) else __builtins__
        self.assertIs(func.__builtins__, builtins_dict)
        with self.assertRaises((AttributeError, TypeError)):
            func.__builtins__ = {}

    def test_uninitialized_staticmethod_and_classmethod(self):
        sm = staticmethod.__new__(staticmethod)
        self.assertEqual(repr(sm), "<staticmethod(None)>")
        self.assertIsNone(sm.__func__)
        self.assertIsNone(sm.__wrapped__)
        self.assertFalse(sm.__isabstractmethod__)
        with self.assertRaises(TypeError):
            sm()

        cm = classmethod.__new__(classmethod)
        self.assertEqual(repr(cm), "<classmethod(None)>")
        self.assertIsNone(cm.__func__)
        self.assertIsNone(cm.__wrapped__)
        self.assertFalse(cm.__isabstractmethod__)

    def test_lsprof_float_timeunit(self):
        try:
            import _lsprof
        except ImportError:
            self.skipTest("_lsprof not available")
        try:
            prof = _lsprof.Profiler(lambda: 0.0, 0.001)
            prof2 = _lsprof.Profiler(lambda: 0.0, 0.001, True, False)
        except NotImplementedError:
            self.skipTest("profiler instrument not available")
        self.assertIsNotNone(prof)
        self.assertIsNotNone(prof2)

    def test_deque_unbound_receiver_type_check(self):
        thing = object()
        with self.assertRaises(TypeError):
            deque.append(thing, thing)
        with self.assertRaises(TypeError):
            deque.appendleft(thing, thing)
        with self.assertRaises(TypeError):
            deque.pop(thing)
        with self.assertRaises(TypeError):
            deque.clear(thing)
        with self.assertRaises(TypeError):
            deque.extend(thing, [])

    def test_unicode_error_str_out_of_bounds(self):
        for start, end, objlen in itertools.product(range(-3, 4), range(-3, 4), range(4)):
            obj = "a" * objlen
            self.assertIsInstance(str(UnicodeEncodeError("utf-8", obj, start, end, "r")), str)
            self.assertIsInstance(str(UnicodeTranslateError(obj, start, end, "r")), str)
            self.assertIsInstance(str(UnicodeDecodeError("utf-8", obj.encode(), start, end, "r")), str)

    def test_textiowrapper_reentrant_detach_on_close(self):
        wrapper = None
        detached = False

        class ReentrantRawIO(io.RawIOBase):
            @property
            def closed(self):
                nonlocal detached
                if wrapper is not None and not detached:
                    detached = True
                    wrapper.detach()
                return False

        wrapper = io.TextIOWrapper(ReentrantRawIO())
        self.assertIsNone(wrapper.close())

    def test_memoryview_released_during_index_or_pack(self):
        m = None

        class MyIndex:
            def __index__(self):
                m.release()
                return 2

        class MyFloat:
            def __float__(self):
                m.release()
                return 1.5

        class MyBool:
            def __bool__(self):
                m.release()
                return True

        m = memoryview(bytearray(b"\xff" * 16))
        with self.assertRaises(ValueError):
            m[MyIndex()]

        m = memoryview(bytearray(b"\xff" * 16))
        self.assertEqual(list(m[:MyIndex()]), [255, 255])

        m = memoryview(bytearray(b"\xff" * 16))
        with self.assertRaises(ValueError):
            m[MyIndex()] = 1

        m = memoryview(bytearray(b"\xff" * 16))
        with self.assertRaises(ValueError):
            m[:MyIndex()] = b"ab"

        m = memoryview(bytearray(b"\xff" * 16))
        with self.assertRaises(ValueError):
            m[0] = MyIndex()

        m = memoryview(bytearray(b"\xff" * 16)).cast("d")
        with self.assertRaises(ValueError):
            m[0] = MyFloat()

        m = memoryview(bytearray(b"\xff" * 16)).cast("?")
        with self.assertRaises(ValueError):
            m[0] = MyBool()


if __name__ == "__main__":
    unittest.main()
