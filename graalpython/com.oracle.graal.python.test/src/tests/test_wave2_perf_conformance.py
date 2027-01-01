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

import codecs
from collections import deque
import copy
import encodings
import pickle
import sys
import unittest
import zipimport


class TestIntFromUnicodeFastPaths(unittest.TestCase):
    def test_power_of_two_bases_and_boundaries(self):
        self.assertEqual(int("17", 32), 39)
        self.assertEqual(int("-17", 32), -39)
        for base, digits in ((2, "01"), (4, "0123"), (8, "01234567"), (16, "0123456789abcdef"), (32, "0123456789abcdefghijklmnopqrstuv")):
            bits = (base - 1).bit_length()
            for length in (1, 2, 3, 7, 8, 9, 15, 16, 17, 31, 32, 33, 64, 65, 257):
                s = "".join(digits[(i * 7 + 1) % base] for i in range(length))
                expected = 0
                for ch in s:
                    expected = (expected << bits) | digits.index(ch)
                self.assertEqual(int(s, base), expected)
                self.assertEqual(int("-" + s, base), -expected)
                with_underscores = "_".join(s[i:i + 3] for i in range(0, len(s), 3))
                self.assertEqual(int("  000_" + with_underscores + "  ", base), expected)

        big_hex = "deadbeefcafebabe" * 2000
        self.assertEqual(hex(int(big_hex, 16))[2:], big_hex)

    def test_divide_and_conquer_bases(self):
        for length in (1, 17, 18, 19, 35, 36, 37, 71, 72, 73, 500):
            s = "".join(str((i * 3 + 1) % 10) for i in range(length))
            expected = 0
            for ch in s:
                expected = expected * 10 + (ord(ch) - ord("0"))
            self.assertEqual(int(s), expected)
            self.assertEqual(int("-" + s), -expected)

        sparse = "1" + ("0" * 200) + "5"
        self.assertEqual(int(sparse), 10 ** 201 + 5)
        self.assertEqual(int("-" + sparse), -(10 ** 201 + 5))

        prev_limit = sys.get_int_max_str_digits()
        try:
            sys.set_int_max_str_digits(0)
            huge = ("9876543210123456789" * 2000)
            val = int(huge)
            self.assertEqual(val % (10 ** 19), 9876543210123456789)
            self.assertEqual(val // (10 ** (19 * 1999)), 9876543210123456789)

            b36 = "z0y1x2w3v4u5t6s7r8q9" * 400
            expected36 = 0
            for ch in b36:
                d = ord(ch) - ord("0") if ch.isdigit() else ord(ch) - ord("a") + 10
                expected36 = expected36 * 36 + d
            self.assertEqual(int(b36, 36), expected36)
        finally:
            sys.set_int_max_str_digits(prev_limit)

    def test_max_digits_and_obsolete_octal(self):
        self.assertEqual(int("000_000", 0), 0)
        with self.assertRaises(ValueError):
            int("012", 0)
        with self.assertRaises(ValueError):
            int("0x_", 16)
        with self.assertRaises(ValueError):
            int("_1", 10)
        with self.assertRaises(ValueError):
            int("1_", 10)
        with self.assertRaises(ValueError):
            int("1__2", 10)
        prev_limit = sys.get_int_max_str_digits()
        try:
            sys.set_int_max_str_digits(700)
            with self.assertRaises(ValueError):
                int("0" * 701)
        finally:
            sys.set_int_max_str_digits(prev_limit)


class TestDequeRingBuffer(unittest.TestCase):
    def test_wraparound_index_set_del_reverse(self):
        d = deque()
        ref = []
        for i in range(40):
            d.append(i)
            ref.append(i)
        for _ in range(25):
            self.assertEqual(d.popleft(), ref.pop(0))
        for i in range(100, 130):
            d.append(i)
            ref.append(i)
        for i in range(200, 215):
            d.appendleft(i)
            ref.insert(0, i)

        self.assertEqual(list(d), ref)
        self.assertEqual(list(reversed(d)), list(reversed(ref)))

        for idx in range(len(ref)):
            self.assertEqual(d[idx], ref[idx])

        for idx in (0, 3, len(ref) // 2, len(ref) - 2, len(ref) - 1):
            d[idx] = -idx - 500
            ref[idx] = -idx - 500
        self.assertEqual(list(d), ref)

        # Exercise deletion from both halves across physical ring wraparound
        for selector in (
            lambda n: 1,
            lambda n: n - 3,
            lambda n: 0,
            lambda n: n - 2,
            lambda n: n // 3,
            lambda n: (2 * n) // 3,
        ):
            idx = selector(len(ref))
            del d[idx]
            del ref[idx]
            self.assertEqual(list(d), ref)

        d.reverse()
        ref.reverse()
        self.assertEqual(list(d), ref)

    def test_maxlen_exact_capacity_and_zero(self):
        d0 = deque([1, 2, 3], maxlen=0)
        self.assertEqual(len(d0), 0)
        d0.append(4)
        d0.appendleft(5)
        self.assertEqual(list(d0), [])

        d16 = deque(range(16), maxlen=16)
        for i in range(16, 48):
            d16.append(i)
        self.assertEqual(list(d16), list(range(32, 48)))
        for i in range(100, 120):
            d16.appendleft(i)
        expected = list(reversed(range(104, 120)))
        self.assertEqual(list(d16), expected)

    def test_mutation_detection(self):
        d = deque([1, 2, 3, 4])
        it = iter(d)
        self.assertEqual(next(it), 1)
        d.append(5)
        with self.assertRaises(RuntimeError):
            next(it)


class TestWave2Conformance(unittest.TestCase):
    def test_frozen_module_spec_fixup(self):
        import _frozen_importlib
        if getattr(sys, "_stdlib_dir", None):
            _frozen_importlib.FrozenImporter._fix_up_module(zipimport)
            _frozen_importlib.FrozenImporter._fix_up_module(encodings)

    def test_keywords_in_builtin_subclasses(self):
        for base, sample, expected in (
            (list, [1, 2], [1, 2]),
            (tuple, [1, 2], (1, 2)),
            (frozenset, [1, 2], {1, 2}),
            (float, 2.5, 2.5),
        ):
            class PlainSub(base):
                pass

            with self.assertRaises(TypeError):
                PlainSub(sample, unexpected=1)

            class SubWithInit(base):
                def __init__(self, arg, newarg=None):
                    if base is list:
                        super().__init__(arg)
                    self.newarg = newarg

            u1 = SubWithInit(sample, newarg=3)
            self.assertIs(type(u1), SubWithInit)
            self.assertEqual(u1, expected)
            self.assertEqual(u1.newarg, 3)

            class SubWithNew(base):
                def __new__(cls, arg, newarg=None):
                    self = super().__new__(cls, arg)
                    self.newarg = newarg
                    return self

            u2 = SubWithNew(sample, newarg=7)
            self.assertIs(type(u2), SubWithNew)
            self.assertEqual(u2, expected)
            self.assertEqual(u2.newarg, 7)

    def test_codecs_charmap_latin1_and_codecinfo_equality(self):
        self.assertEqual(codecs.charmap_encode("abc\xff", "strict"), (b"abc\xff", 4))
        self.assertEqual(codecs.charmap_encode("a\u0100b", "replace"), (b"a?b", 3))
        with self.assertRaises(UnicodeEncodeError):
            codecs.charmap_encode("a\u0100b", "strict")

        ci = codecs.lookup("utf-8")
        self.assertEqual(copy.copy(ci), ci)
        dup_deep = copy.deepcopy(ci)
        self.assertEqual(dup_deep, ci)
        self.assertEqual(dup_deep.encode("hi"), (b"hi", 2))
        for proto in range(pickle.HIGHEST_PROTOCOL + 1):
            dup_pkl = pickle.loads(pickle.dumps(ci, protocol=proto))
            self.assertEqual(dup_pkl, ci)
            self.assertEqual(dup_pkl.encode("hi"), (b"hi", 2))
            self.assertEqual(dup_pkl.incrementalencoder().encode("hi"), b"hi")

        # UTF-32 slow-path decoder must not crash with CharsetDecoder IllegalArgumentException
        self.assertEqual(b"\xff\xfe\x00\x00A\x00\x00\x00\x00".decode("utf-32", "replace"), "A\ufffd")
        with self.assertRaises(UnicodeDecodeError):
            b"\x00\xd8\x00\x00".decode("utf-32-le", "strict")


if __name__ == "__main__":
    unittest.main()
