# Copyright (c) 2019, 2026, Oracle and/or its affiliates.
# Copyright (C) 1996-2017 Python Software Foundation
#
# Licensed under the PYTHON SOFTWARE FOUNDATION LICENSE VERSION 2

import unittest
import marshal
import array
import types
import sys

class BaseMarshalUnmarshal:
    def helper(self, sample, *extra):
        new = marshal.loads(marshal.dumps(sample, *extra))
        self.assertEqual(sample, new)     

class IntTest (unittest.TestCase, BaseMarshalUnmarshal):

    def test_ints(self):
        # Test a range of Python ints larger than the machine word size.
        n = sys.maxsize ** 20
        while n:
            for expected in (-n, n):
                self.helper(expected)
            n = n >> 1

    def test_int64(self):
        # Simulate int marshaling with TYPE_INT64.
        maxint64 = (1 << 63) - 1
        minint64 = -maxint64-1
        for base in maxint64, minint64, -maxint64, -(minint64 >> 1):
            while base:
                self.helper(base)
                if base == -1:  # a fixed-point for shifting right 1
                    base = 0
                else:
                    base >>= 1

        self.helper(0x1032547698badcfe)
        self.helper(-0x1032547698badcff)
        self.helper(0x7f6e5d4c3b2a1908)
        self.helper(-0x7f6e5d4c3b2a1909)

    def test_bool(self):
        for b in (True, False):
            self.helper(b)

class FloatTest(unittest.TestCase, BaseMarshalUnmarshal):
    def test_floats(self):
        # Test a few floats
        small = 1e-25
        n = sys.maxsize * 3.7e250
        while n > small:
            for expected in (-n, n):
                self.helper(float(expected))
            n /= 123.4567

        f = 0.0
        s = marshal.dumps(f, 2)
        got = marshal.loads(s)
        self.assertEqual(f, got)
        # and with version <= 1 (floats marshalled differently then)
        s = marshal.dumps(f, 1)
        got = marshal.loads(s)
        self.assertEqual(f, got)

        n = sys.maxsize * 3.7e-250
        while n < small:
            for expected in (-n, n):
                f = float(expected)
                self.helper(f)
                self.helper(f, 1)
            n *= 123.4567

class StringTest(unittest.TestCase, BaseMarshalUnmarshal):
    def test_unicode(self):
        for s in ["", "Andr\xe8 Previn", "abc", " "*10000]:
            self.helper(marshal.loads(marshal.dumps(s)))

    def test_string(self):
        for s in ["", "Andr\xe8 Previn", "abc", " "*10000]:
            self.helper(s)

    def test_bytes(self):
        for s in [b"", b"Andr\xe8 Previn", b"abc", b" "*10000]:
            self.helper(s)

    def test_surrogates(self):
        self.helper(chr(55296))

class ExceptionTest(unittest.TestCase):

    def test_exceptions(self):
        new = marshal.loads(marshal.dumps(StopIteration))
        self.assertEqual(StopIteration, new)

class CodeTest(unittest.TestCase):

    # TODO, currently the object created from serialized data is not equal.
    #def test_code(self):
    #    co = ExceptionTest.test_exceptions.__code__
    #    new = marshal.loads(marshal.dumps(co))
    #    self.assertEqual(co, new)

    def test_nested_code_after_replay(self):
        source = '''
def outer(x):
    class C:
        def method(self):
            self.value = x
            try:
                return lambda y: self.value + y
            finally:
                self.done = True
    return C
'''
        original = compile(source, 'nested.py', 'exec')
        for code in (original, marshal.loads(marshal.dumps(original))):
            ns = {}
            exec(code, ns)
            cls = ns['outer'](40)
            self.assertEqual(set(cls.__static_attributes__), {'value', 'done'})
            self.assertEqual(cls().method()(2), 42)

    def test_nested_positions_after_marshal(self):
        import io

        source = """\
def get(x):
    def divide(y):
        return (x + 1) // y
    return divide
"""
        code = compile(source, "pos.py", "exec")
        data = marshal.dumps(code)
        for restored in (code, marshal.loads(data), marshal.load(io.BytesIO(data))):
            ns = {}
            exec(restored, ns)
            divide = ns["get"](41)
            self.assertEqual(divide(2), 21)
            self.assertTrue(any(span[0] == 3 for span in divide.__code__.co_positions()))
            positions = list(divide.__code__.co_positions())
            lines = list(divide.__code__.co_lines())
            events = []

            def trace(frame, event, arg):
                if frame.f_code is divide.__code__:
                    events.append((event, frame.f_lineno))
                return trace

            old_trace = sys.gettrace()
            try:
                sys.settrace(trace)
                divide(0)
            except ZeroDivisionError as exc:
                self.assertEqual(exc.__traceback__.tb_next.tb_lineno, 3)
            finally:
                sys.settrace(old_trace)
            self.assertIn(("line", 3), events)
            self.assertIn(("exception", 3), events)
            if restored is code:
                original = positions, lines, events
            else:
                self.assertEqual((positions, lines, events), original)

    @unittest.skipUnless(sys.implementation.name == "graalpy", "GraalPy bytecode encoding")
    def test_compact_code_units(self):
        # Exercise multi-byte offsets, operand indices and source coordinates.
        text = "\n" * 8200 + "\n".join(f"x{i} = {i}" for i in range(256))
        text += "\nresult = (x255, -2147483648, 2147483647, 0.125, '日本語')"
        original = compile(text, "wide.py", "exec")
        data = marshal.dumps(original)
        restored = marshal.loads(data)
        self.assertEqual(list(restored.co_positions()), list(original.co_positions()))
        ns = {}
        exec(restored, ns)
        self.assertEqual(ns["result"], (255, -2147483648, 2147483647, 0.125, "日本語"))
        # Unrelated marshal integers retain CPython's little-endian wire representation.
        self.assertEqual(marshal.dumps(0x12345678, 2), b"i\x78\x56\x34\x12")

    @unittest.skipUnless(sys.implementation.name == "graalpy", "GraalPy bytecode encoding")
    def test_invalid_compact_integer(self):
        code = compile("def f(): return 1", "n.py", "exec")
        data = marshal.dumps(code)
        # A code record starts with its type, length-prefixed filename and flags. The
        # bytecode unit starts with its own tag and a length-prefixed execution stream.
        tag = 1 + 4 + len(code.co_filename) + 4
        self.assertEqual(data[tag], ord("Q"))
        self.assertRaises(ValueError, marshal.loads, data[:tag] + b"D" + data[tag + 1:])
        start = tag + 5
        self.assertRaises(EOFError, marshal.loads, data[:start + 1])
        magic = data[start:start + 5]
        child = data.index(magic, start + 5)
        self.assertEqual(data[child - 5] & 0x7f, ord("Q"))
        # Invalid high bits, unterminated integer, redundant zero, and out-of-range short.
        for offset in (start, child):
            for skip, bad in ((0, b"\xff\xff\xff\xff\x10"), (0, b"\xff" * 5), (0, b"\x80\0"),
                              (5, b"\x80\x80\x04")):
                i = offset + skip
                with self.subTest(offset=offset, bad=bad), self.assertRaises(ValueError):
                    exec(marshal.loads(data[:i] + bad + data[i + len(bad):]), {})

    def test_many_codeobjects(self):
        # Issue2957: bad recursion count on code objects
        count = 5000    # more than MAX_MARSHAL_STACK_DEPTH
        codes = (ExceptionTest.test_exceptions.__code__,) * count
        marshal.loads(marshal.dumps(codes))

    def test_different_filenames(self):
        co1 = compile("x", "f1", "exec")
        co2 = compile("y", "f2", "exec")
        co1, co2 = marshal.loads(marshal.dumps((co1, co2)))
        self.assertEqual(co1.co_filename, "f1")
        self.assertEqual(co2.co_filename, "f2")

    def test_same_filename_used(self):
        s = """def f(): pass\ndef g(): pass"""
        co = compile(s, "myfile", "exec")
        co = marshal.loads(marshal.dumps(co))
        for obj in co.co_consts:
            if isinstance(obj, types.CodeType):
                self.assertIs(co.co_filename, obj.co_filename)

class ContainerTest(unittest.TestCase, BaseMarshalUnmarshal):
    d = {'astring': 'foo@bar.baz.spam',
         'afloat': 7283.43,
         'anint': 2**20,
         'ashortlong': 2,
         'alist': ['.zyx.41'],
         'atuple': ('.zyx.41',)*10,
         'aboolean': False,
         'aunicode': "Andr\xe8 Previn"
         }

    def test_dict(self):
        self.helper(self.d)

    def test_list(self):
        self.helper(list(self.d.items()))

    def test_tuple(self):
        self.helper(tuple(self.d.keys()))

    def test_sets(self):
        for constructor in (set, frozenset):
            self.helper(constructor(self.d.keys()))

    # TODO enable this test, when GR-13961 and GR-13962 will be fixed
    #def test_empty_frozenset_singleton(self):
    #    # marshal.loads() must reuse the empty frozenset singleton
    #    obj = frozenset()
    #    obj2 = marshal.loads(marshal.dumps(obj))
    #    self.assertIs(obj2, obj)

class BufferTest(unittest.TestCase, BaseMarshalUnmarshal):

    def test_bytearray(self):
        b = bytearray(b"abc")
        self.helper(b)
        new = marshal.loads(marshal.dumps(b))
        self.assertEqual(type(new), bytes)

    def test_memoryview(self):
        b = memoryview(b"abc")
        #self.helper(b)
        new = marshal.loads(marshal.dumps(b))
        self.assertEqual(type(new), bytes)

    ## TODO currently we don't support all the variation of arrays. 
    #def test_array(self):
    #    a = array.array('b', b"abc")
    #    new = marshal.loads(marshal.dumps(a))
    #    self.assertEqual(new, b"abc")
