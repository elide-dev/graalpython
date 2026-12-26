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

import sys
import unittest
import warnings


class TraceJumpLocalsTests(unittest.TestCase):
    def run_jump(self, func, source, target, on_jump=None):
        output = []
        jumped = False

        def trace(frame, event, arg):
            nonlocal jumped
            if not jumped and event == "line" and frame.f_code is func.__code__:
                first = frame.f_code.co_firstlineno
                if frame.f_lineno == first + source:
                    jumped = True
                    if on_jump is None:
                        frame.f_lineno = first + target
                    else:
                        on_jump(frame, first + target)
            return trace

        previous = sys.gettrace()
        try:
            sys.settrace(trace)
            func(output)
        finally:
            sys.settrace(previous)
        self.assertTrue(jumped)
        return output

    def test_initialize_unbound_fast_locals(self):
        def target(output):
            keep = 42
            x = 1
            output.append((keep, x, y))
            y = 2

        def jump(frame, line):
            frame.f_lineno = line
            self.assertEqual((frame.f_locals['x'], frame.f_locals['y']), (None, None))

        with self.assertWarnsRegex(RuntimeWarning, r"^assigning None to 2 unbound locals$"):
            self.assertEqual(self.run_jump(target, 2, 3, jump), [(42, None, None)])

    def test_deleted_local(self):
        def target(output):
            x = 1
            del x
            x = 2
            output.append(x)

        with self.assertWarnsRegex(RuntimeWarning, r"^assigning None to 1 unbound local$"):
            self.assertEqual(self.run_jump(target, 3, 4), [None])

    def test_warning_as_error_cancels_jump(self):
        def target(output):
            x = 1
            output.append(x)

        def jump(frame, line):
            with self.assertRaises(RuntimeWarning):
                frame.f_lineno = line
            self.assertNotIn('x', frame.f_locals)
            self.assertEqual(frame.f_lineno, line - 1)

        with warnings.catch_warnings():
            warnings.simplefilter('error')
            self.assertEqual(self.run_jump(target, 1, 2, jump), [1])

    def test_warning_handler_can_bind_local(self):
        def target(output):
            x = 1
            output.append(x)

        def jump(frame, line):
            def bind(*args, **kwargs):
                frame.f_locals['x'] = 37
            warnings.showwarning = bind
            frame.f_lineno = line

        with warnings.catch_warnings():
            warnings.simplefilter('always')
            self.assertEqual(self.run_jump(target, 1, 2, jump), [37])

    def test_captured_parameter_and_empty_cell(self):
        def target(output):
            def read():
                output.append(x)
            x = 1
            read()

        with warnings.catch_warnings():
            warnings.simplefilter('error')
            with self.assertRaises(NameError):
                self.run_jump(target, 3, 4)

    def test_empty_free_variable(self):
        def target(output):
            output.append(1)
            output.append(x)

        with warnings.catch_warnings():
            warnings.simplefilter('error')
            with self.assertRaises(NameError):
                self.run_jump(target, 1, 2)
        x = 42

    def test_leave_nested_handler_restores_exception(self):
        def target(output):
            try:
                raise KeyError
            except KeyError:
                try:
                    raise IndexError
                except IndexError:
                    output.append("skipped")
                output.append(type(sys.exception()))
            output.append(sys.exception())

        self.assertEqual(self.run_jump(target, 7, 8), [KeyError, None])

    def test_exit_skips_finally(self):
        def target(output):
            try:
                output.append(1)
                output.append(2)
            finally:
                output.append(3)
            output.append(4)

        self.assertEqual(self.run_jump(target, 3, 6), [1, 4])

    def test_jump_is_cancelled_on_trace_error(self):
        def target(output):
            output.append(1)
            output.append(2)

        def jump(frame, line):
            frame.f_lineno = line
            self.assertEqual(frame.f_lineno, line)
            raise LookupError("cancelled")

        with self.assertRaisesRegex(LookupError, "cancelled"):
            self.run_jump(target, 1, 2, jump)

    @unittest.skipUnless(sys.implementation.name == "graalpy", "GraalPy keeps the match subject on the operand stack")
    def test_jump_into_match_with_live_subject(self):
        def target(output):
            output.append(1)
            match len(output):
                case 1:
                    output.append(2)
                case _:
                    output.append(3)

        def jump(frame, line):
            with self.assertRaisesRegex(ValueError, "stack"):
                frame.f_lineno = line

        self.assertEqual(self.run_jump(target, 1, 4, jump), [1, 2])

    def test_trace_jump_does_not_intercept_generator_close(self):
        def target():
            try:
                yield 1
                yield 2
            finally:
                events.append("closed")

        def trace(frame, event, arg):
            if frame.f_code is target.__code__ and event == "return" and arg == 1:
                frame.f_lineno = target.__code__.co_firstlineno + 3
            return trace

        events = []
        previous = sys.gettrace()
        try:
            sys.settrace(trace)
            gen = target()
            self.assertEqual(next(gen), 1)
            gen.close()
        finally:
            sys.settrace(previous)
        self.assertEqual(events, ["closed"])


if __name__ == '__main__':
    unittest.main()
