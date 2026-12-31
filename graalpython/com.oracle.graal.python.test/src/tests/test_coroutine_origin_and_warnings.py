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

import contextlib
import gc
import inspect
import sys
import types
import unittest
import warnings


def _gc_collect():
    gc.collect()
    gc.collect()


class CoroutineOriginAndWarningsTest(unittest.TestCase):
    def _here(self):
        frame = inspect.currentframe().f_back
        return (frame.f_code.co_filename, frame.f_lineno)

    def test_coroutine_name_and_qualname(self):
        async def sample():
            return 42

        c = sample()
        try:
            self.assertEqual(c.__name__, "sample")
            self.assertIn(".sample", c.__qualname__)
            c.__name__ = "renamed"
            c.__qualname__ = "Custom.renamed"
            self.assertEqual(c.__name__, "renamed")
            self.assertEqual(c.__qualname__, "Custom.renamed")
            self.assertIn("Custom.renamed", repr(c))
            with self.assertRaises(TypeError):
                c.__name__ = 123
            with self.assertRaises(TypeError):
                c.__qualname__ = None
            with self.assertRaises(TypeError):
                del c.__name__
        finally:
            c.close()

    def test_origin_tracking(self):
        orig_depth = sys.get_coroutine_origin_tracking_depth()
        try:
            async def corofn():
                pass

            sys.set_coroutine_origin_tracking_depth(0)
            self.assertEqual(sys.get_coroutine_origin_tracking_depth(), 0)
            with contextlib.closing(corofn()) as coro:
                self.assertIsNone(coro.cr_origin)

            sys.set_coroutine_origin_tracking_depth(1)
            self.assertEqual(sys.get_coroutine_origin_tracking_depth(), 1)
            fname, lineno = self._here()
            with contextlib.closing(corofn()) as coro:
                self.assertEqual(coro.cr_origin, ((fname, lineno + 1, "test_origin_tracking"),))

            sys.set_coroutine_origin_tracking_depth(depth=2)
            self.assertEqual(sys.get_coroutine_origin_tracking_depth(), 2)

            def nested():
                return (self._here(), corofn())

            fname, lineno = self._here()
            (nested_fname, nested_lineno), coro = nested()
            with contextlib.closing(coro):
                self.assertEqual(
                    coro.cr_origin,
                    (
                        (nested_fname, nested_lineno, "nested"),
                        (fname, lineno + 1, "test_origin_tracking"),
                    ),
                )

            with self.assertRaises(ValueError):
                sys.set_coroutine_origin_tracking_depth(-1)
            self.assertEqual(sys.get_coroutine_origin_tracking_depth(), 2)
            with self.assertRaises(TypeError):
                sys.set_coroutine_origin_tracking_depth("bad")
        finally:
            sys.set_coroutine_origin_tracking_depth(orig_depth)

    def test_unawaited_coroutine_warning_and_origin(self):
        async def corofn():
            pass

        def make_coro():
            corofn()

        orig_depth = sys.get_coroutine_origin_tracking_depth()
        try:
            sys.set_coroutine_origin_tracking_depth(0)
            with warnings.catch_warnings(record=True) as recorded:
                warnings.simplefilter("always")
                make_coro()
                _gc_collect()
            matching = [w for w in recorded if issubclass(w.category, RuntimeWarning) and "was never awaited" in str(w.message)]
            self.assertEqual(len(matching), 1)
            self.assertIn(corofn.__qualname__, str(matching[0].message))
            self.assertIsNotNone(matching[0].source)

            # Closing an unstarted coroutine suppresses the warning.
            with warnings.catch_warnings(record=True) as recorded_closed:
                warnings.simplefilter("always")
                c = corofn()
                c.close()
                del c
                _gc_collect()
            self.assertEqual([w for w in recorded_closed if "was never awaited" in str(w.message)], [])

            sys.set_coroutine_origin_tracking_depth(2)
            with warnings.catch_warnings(record=True) as recorded_origin:
                warnings.simplefilter("always")
                make_coro()
                _gc_collect()
            matching_origin = [w for w in recorded_origin if issubclass(w.category, RuntimeWarning) and "was never awaited" in str(w.message)]
            self.assertEqual(len(matching_origin), 1)
            self.assertIn("Coroutine created at (most recent call last)", str(matching_origin[0].message))
            self.assertIn("in make_coro", str(matching_origin[0].message))
        finally:
            sys.set_coroutine_origin_tracking_depth(orig_depth)

    def test_fatal_coro_warning_and_broken_warnings_hook(self):
        async def func():
            pass

        caught = []
        orig_unraisable = sys.unraisablehook
        sys.unraisablehook = lambda args: caught.append(args)
        try:
            with warnings.catch_warnings():
                warnings.filterwarnings("error")
                coro = func()
                coro_repr = repr(coro)
                coro = None
                _gc_collect()
            self.assertEqual(len(caught), 1)
            self.assertIs(caught[0].exc_type, RuntimeWarning)
            self.assertIn("was never awaited", str(caught[0].exc_value))
            if sys.version_info < (3, 14):
                self.assertEqual(repr(caught[0].object), coro_repr)

            caught.clear()
            orig_wuc = warnings._warn_unawaited_coroutine
            try:
                warnings._warn_unawaited_coroutine = lambda c: 1 / 0
                with warnings.catch_warnings(record=True) as recorded:
                    warnings.simplefilter("always")
                    coro = func()
                    coro_repr = repr(coro)
                    del coro
                    _gc_collect()
                self.assertEqual(len(caught), 1)
                self.assertIs(caught[0].exc_type, ZeroDivisionError)
                if sys.version_info < (3, 14):
                    self.assertEqual(repr(caught[0].object), coro_repr)
                self.assertTrue(any("was never awaited" in str(w.message) for w in recorded))
            finally:
                warnings._warn_unawaited_coroutine = orig_wuc
        finally:
            sys.unraisablehook = orig_unraisable


class AsyncGeneratorFixesTest(unittest.TestCase):
    def test_async_gen_name_qualname_and_attrs(self):
        async def agen():
            yield 1

        g = agen()
        self.assertEqual(g.__name__, "agen")
        self.assertIn(".agen", g.__qualname__)
        self.assertFalse(g.ag_suspended)
        self.assertIn("<async_generator object ", repr(g))

        g.__name__ = "custom_name"
        g.__qualname__ = "Custom.qualname"
        self.assertEqual(g.__name__, "custom_name")
        self.assertEqual(g.__qualname__, "Custom.qualname")
        with self.assertRaises(TypeError):
            g.__name__ = 42
        with self.assertRaises(TypeError):
            g.__qualname__ = 42

        with self.assertRaises(StopIteration):
            g.asend(None).send(None)
        self.assertTrue(g.ag_suspended)
        with self.assertRaises(StopIteration):
            g.aclose().send(None)
        self.assertFalse(g.ag_suspended)

    def test_async_gen_unawaited_warnings(self):
        async def gen():
            yield 1

        for method, call in [
            ("asend", lambda g: g.asend(None)),
            ("athrow", lambda g: g.athrow(RuntimeError)),
            ("aclose", lambda g: g.aclose()),
        ]:
            with warnings.catch_warnings(record=True) as recorded:
                warnings.simplefilter("always")
                g = gen()
                call(g)
                _gc_collect()
            expected = f"coroutine method '{method}' of '{gen.__qualname__}' was never awaited"
            self.assertTrue(any(expected in str(w.message) for w in recorded), (method, [str(w.message) for w in recorded]))

        # Closing unawaited awaitables suppresses the warning.
        with warnings.catch_warnings(record=True) as recorded_closed:
            warnings.simplefilter("always")
            g = gen()
            g.asend(None).close()
            g.athrow(RuntimeError).close()
            g.aclose().close()
            _gc_collect()
        self.assertEqual([w for w in recorded_closed if "was never awaited" in str(w.message)], [])

    def test_async_gen_3_arg_deprecation_warning(self):
        async def gen():
            yield 123

        with self.assertWarns(DeprecationWarning) as cm:
            x = gen().athrow(GeneratorExit, GeneratorExit(), None)
        self.assertIn("athrow()", str(cm.warning))
        with self.assertRaises(GeneratorExit):
            x.send(None)

    def test_async_gen_close_runtime_error_and_concurrent_and_reuse(self):
        @types.coroutine
        def _async_yield(v):
            return (yield v)

        class MyExc(Exception):
            pass

        async def ignore_exit_asend():
            try:
                await _async_yield(None)
            except GeneratorExit:
                await _async_yield(None)
            yield

        g1 = ignore_exit_asend()
        s1 = g1.asend(None)
        s1.send(None)
        with self.assertRaisesRegex(RuntimeError, "coroutine ignored GeneratorExit"):
            s1.close()

        async def ignore_exit_athrow():
            try:
                yield
            except MyExc:
                try:
                    await _async_yield(None)
                except GeneratorExit:
                    await _async_yield(None)

        g2 = ignore_exit_athrow()
        with self.assertRaises(StopIteration):
            g2.asend(None).send(None)
        th2 = g2.athrow(MyExc)
        th2.send(None)
        with self.assertRaisesRegex(RuntimeError, "coroutine ignored GeneratorExit"):
            th2.close()

        # Concurrent asend/athrow while running
        async def running_agen():
            while True:
                await _async_yield(None)
            yield

        g3 = running_agen()
        active = g3.asend(None)
        active.send(None)
        s_conc = g3.asend(None)
        with self.assertRaisesRegex(RuntimeError, r"anext\(\): asynchronous generator is already running"):
            s_conc.throw(MyExc)
        with self.assertRaisesRegex(RuntimeError, r"cannot reuse already awaited __anext__\(\)/asend\(\)"):
            s_conc.send(None)

        th_conc = g3.athrow(MyExc)
        with self.assertRaisesRegex(RuntimeError, r"athrow\(\): asynchronous generator is already running"):
            th_conc.throw(MyExc)
        with self.assertRaisesRegex(RuntimeError, r"cannot reuse already awaited aclose\(\)/athrow\(\)"):
            th_conc.send(None)

        # Throwing into same aclose/athrow coro twice
        async def simple_agen():
            yield 1

        it = simple_agen()
        nxt = it.aclose()
        with self.assertRaises(StopIteration):
            nxt.throw(GeneratorExit)
        with self.assertRaisesRegex(RuntimeError, r"cannot reuse already awaited aclose\(\)/athrow\(\)"):
            nxt.throw(GeneratorExit)

        it2 = simple_agen()
        nxt2 = it2.athrow(MyExc)
        with self.assertRaises(MyExc):
            nxt2.throw(MyExc)
        with self.assertRaisesRegex(RuntimeError, r"cannot reuse already awaited aclose\(\)/athrow\(\)"):
            nxt2.throw(MyExc)


if __name__ == "__main__":
    unittest.main()
