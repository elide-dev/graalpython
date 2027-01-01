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

import _imp
import ast
import sys
import time
import unittest


class Wave3APerfConformanceTests(unittest.TestCase):

    def test_integer_formatter_max_str_digits_dos_guard(self):
        old_limit = sys.get_int_max_str_digits()
        try:
            sys.set_int_max_str_digits(640)
            over = 10 ** 640  # 641 digits
            exact = 10 ** 640 - 1  # 640 digits
            self.assertEqual(len(format(exact, "d")), 640)
            self.assertEqual(len("%d" % exact), 640)
            for fn in (
                lambda x: format(x, "d"),
                lambda x: format(x, ",d"),
                lambda x: format(x, "_d"),
                lambda x: "%d" % x,
                lambda x: "%i" % x,
                lambda x: "%u" % x,
            ):
                with self.assertRaises(ValueError):
                    fn(over)
                with self.assertRaises(ValueError):
                    fn(-over)

            # Non-decimal formats remain unrestricted
            self.assertTrue(format(over, "x"))
            self.assertTrue("%x" % over)

            # Huge int DoS guard must fail in O(1) without converting 200k digits
            huge = 1 << 700_000
            t0 = time.monotonic()
            with self.assertRaises(ValueError):
                format(huge, "d")
            with self.assertRaises(ValueError):
                "%d" % huge
            self.assertLess(time.monotonic() - t0, 0.5)
        finally:
            sys.set_int_max_str_digits(old_limit)

    def test_two_way_bloom_skip_bytes_and_str(self):
        # Periodic + non-periodic needles acrossbloom collisions (64-byte modulo aliasing)
        for prefix_len in (0, 1, 31, 32, 33, 63, 64, 65, 257):
            needle_b = b"abcab" * 8 + b"da"
            # Include bytes that alias needle[m-1] mod 64 ('a' = 97 -> 97 - 64 = 33 '!')
            filler_b = (b"!" * 17 + b"z" * 19 + b"abcab" * 3)[:prefix_len]
            hay_b = filler_b + needle_b + b"!" * 50 + needle_b + filler_b
            self.assertEqual(hay_b.find(needle_b), len(filler_b))
            self.assertEqual(hay_b.rfind(needle_b), len(filler_b) + len(needle_b) + 50)
            self.assertEqual((filler_b + b"!" * 200).find(needle_b), -1)
            self.assertEqual((filler_b + b"!" * 200).rfind(needle_b), -1)

            needle_s = "abcab" * 8 + "da"
            filler_s = ("!" * 17 + "\u0161" * 19 + "abcab" * 3)[:prefix_len]
            hay_s = filler_s + needle_s + "!" * 50 + needle_s + filler_s
            self.assertEqual(hay_s.find(needle_s), len(filler_s))
            self.assertEqual(hay_s.rfind(needle_s), len(filler_s) + len(needle_s) + 50)
            self.assertEqual((filler_s + "!" * 200).find(needle_s), -1)
            self.assertEqual((filler_s + "!" * 200).rfind(needle_s), -1)

    def test_create_instance_and_call_node_fast_paths(self):
        class Plain:
            pass

        class WithInit:
            def __init__(self, x, y=2):
                self.v = x + y

        class CustomNew:
            def __new__(cls, x):
                obj = super().__new__(cls)
                obj.x = x
                return obj

        class ForeignReturnNew:
            def __new__(cls, x):
                return x

        class Meta(type):
            def __call__(cls, *args, **kwargs):
                inst = super().__call__(*args, **kwargs)
                inst.from_meta = True
                return inst

        class WithMeta(metaclass=Meta):
            def __init__(self, a):
                self.a = a

        # Exercise megamorphic constructor dispatch (> 6 types at same call site)
        ctors = [
            (Plain, (), Plain),
            (WithInit, (10,), WithInit),
            (CustomNew, (42,), CustomNew),
            (WithMeta, (7,), WithMeta),
            (int, ("123",), int),
            (tuple, ([1, 2],), tuple),
            (object, (), object),
        ]
        results = [cls(*args) for cls, args, _ in ctors]
        for res, (_, _, expected_cls) in zip(results, ctors):
            self.assertIs(type(res), expected_cls)
        self.assertEqual(results[1].v, 12)
        self.assertEqual(results[2].x, 42)
        self.assertTrue(results[3].from_meta)
        self.assertEqual(ForeignReturnNew(99), 99)
        self.assertIs(type(123), int)

        with self.assertRaises(TypeError):
            Plain(1)
        with self.assertRaises(TypeError):
            object(1)

    def test_ast_field_types_and_frozen_code_cache(self):
        self.assertIsInstance(ast.FunctionDef._field_types, dict)
        self.assertIs(ast.FunctionDef._field_types, ast.FunctionDef.__annotations__)
        self.assertIs(ast.FunctionDef._fields, ast.FunctionDef.__match_args__)
        self.assertEqual(ast.Pass._fields, ())
        self.assertEqual(ast.Pass._field_types, {})

        c1 = _imp.get_frozen_object("_frozen_importlib")
        c2 = _imp.get_frozen_object("_frozen_importlib")
        orig_filename = c2.co_filename
        _imp._fix_co_filename(c1, "/custom/path.py")
        self.assertEqual(c1.co_filename, "/custom/path.py")
        self.assertEqual(c2.co_filename, orig_filename)


if __name__ == "__main__":
    unittest.main()
