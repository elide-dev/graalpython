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


class TraceOpcodeTests(unittest.TestCase):
    def setUp(self):
        self.addCleanup(sys.settrace, sys.gettrace())

    def test_per_frame_events_and_offsets(self):
        def target(value):
            result = value + 1
            return result * 3

        def trace(frame, event, arg):
            if frame.f_code is not target.__code__:
                return None
            if event == 'call':
                self.assertFalse(frame.f_trace_opcodes)
                frame.f_trace_opcodes = opcodes
                frame.f_trace_lines = lines
            elif event == 'opcode':
                self.assertIsNone(arg)
                self.assertTrue(any(start <= frame.f_lasti < end and line == frame.f_lineno
                                    for start, end, line in frame.f_code.co_lines()))
            events.append((event, frame.f_lasti))
            return trace

        for opcodes, lines in [(True, True), (False, True), (True, False)]:
            events = []
            sys.settrace(trace)
            try:
                self.assertEqual(target(2), 9)
            finally:
                sys.settrace(None)
            self.assertEqual(events[0][0], 'call')
            self.assertEqual(events[-1][0], 'return')
            self.assertEqual(sum(event == 'line' for event, _ in events), 2 if lines else 0)
            offsets = [offset for event, offset in events if event == 'opcode']
            if opcodes:
                self.assertGreater(len(offsets), 2)
                self.assertEqual(offsets, sorted(set(offsets)))
                if lines:
                    self.assertEqual(events[1][0], 'line')
            else:
                self.assertEqual(offsets, [])

    def test_enable_on_running_frame_and_disable_in_callback(self):
        seen = []

        def trace(frame, event, arg):
            if frame.f_code is target.__code__ and event == 'opcode':
                seen.append(frame)
                frame.f_trace_opcodes = False
            return trace

        def target():
            sys.settrace(trace)
            frame = sys._getframe()
            frame.f_trace = trace
            frame.f_trace_opcodes = True
            return frame

        self.assertEqual([target()], seen)

    def test_callback_error_stops_tracing(self):
        error = RuntimeError('opcode callback')
        frames = []

        def target():
            return 42

        def trace(frame, event, arg):
            if frame.f_code is target.__code__:
                if event == 'opcode':
                    frames.append(frame)
                    raise error
                frame.f_trace_opcodes = True
                return trace

        sys.settrace(trace)
        with self.assertRaises(RuntimeError) as caught:
            target()
        self.assertIs(caught.exception, error)
        self.assertIsNone(sys.gettrace())
        self.assertIsNone(frames[0].f_trace)

    def test_reject_non_bool(self):
        frame = sys._getframe()
        for value in (None, 0, 1, []):
            with self.assertRaises(TypeError):
                frame.f_trace_opcodes = value
        self.assertFalse(frame.f_trace_opcodes)

    def test_yield_and_resume(self):
        def target():
            yield 1
            yield 2

        events = []

        def trace(frame, event, arg):
            if frame.f_code is target.__code__:
                frame.f_trace_opcodes = True
                events.append(event)
                return trace

        sys.settrace(trace)
        self.assertEqual(list(target()), [1, 2])
        self.assertIn('opcode', events)
        self.assertEqual(events.count('return'), 3)
        self.assertEqual(events[-1], 'return')
        for event, following in zip(events, events[1:]):
            if event == 'return':
                self.assertEqual(following, 'call')

    def test_local_trace_cleared_during_opcode(self):
        def target():
            return 1

        seen = []

        def trace(frame, event, arg):
            if frame.f_code is target.__code__:
                seen.append(event)
                if event == 'opcode':
                    frame.f_trace = None
                    return None
                frame.f_trace_opcodes = True
                return trace

        sys.settrace(trace)
        target()
        self.assertEqual(seen, ['call', 'line', 'opcode'])

    def test_opcode_tracing_with_profiler(self):
        def target():
            return 1

        events = []

        def trace(frame, event, arg):
            if frame.f_code is target.__code__:
                frame.f_trace_opcodes = True
                events.append(event)
                return trace

        self.addCleanup(sys.setprofile, sys.getprofile())
        sys.setprofile(lambda *args: None)
        sys.settrace(trace)
        target()
        self.assertIn('opcode', events)
        self.assertEqual(events[-1], 'return')

    def test_recursive_frames_are_independent(self):
        def target(depth):
            if depth:
                return target(depth - 1) + 1
            return 0

        traced = set()

        def trace(frame, event, arg):
            if frame.f_code is target.__code__:
                depth = frame.f_locals['depth']
                if event == 'call':
                    self.assertFalse(frame.f_trace_opcodes)
                    frame.f_trace_opcodes = depth != 1
                elif event == 'opcode':
                    traced.add(depth)
                return trace

        sys.settrace(trace)
        self.assertEqual(target(2), 2)
        self.assertEqual(traced, {0, 2})

    def test_line_error_precedes_opcode(self):
        def target():
            return 7

        events = []

        def trace(frame, event, arg):
            if frame.f_code is target.__code__:
                events.append(event)
                if event == 'line':
                    raise ValueError('line event')
                frame.f_trace_opcodes = True
                return trace

        sys.settrace(trace)
        with self.assertRaisesRegex(ValueError, 'line event'):
            target()
        self.assertEqual(events, ['call', 'line'])
