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
import importlib.util
import marshal
import math
import os
import py_compile
import sys
import tempfile
import types
import unittest
from pathlib import Path


class RaisingIter:
    def __init__(self, items, fail_at):
        self._items = list(items)
        self._idx = 0
        self._fail_at = fail_at

    def __iter__(self):
        return self

    def __next__(self):
        if self._idx == self._fail_at:
            raise RuntimeError("boom")
        if self._idx >= len(self._items):
            raise StopIteration
        val = self._items[self._idx]
        self._idx += 1
        return val


class LoopAccountingBuiltinTests(unittest.TestCase):
    def test_generic_iterators_and_short_circuiting(self):
        consumed = 0

        def gen_all():
            nonlocal consumed
            for v in (True, True, False, True, True):
                consumed += 1
                yield v

        self.assertFalse(all(gen_all()))
        self.assertEqual(consumed, 3)

        consumed = 0

        def gen_any():
            nonlocal consumed
            for v in (0, "", None, "hit", 99):
                consumed += 1
                yield v

        self.assertTrue(any(gen_any()))
        self.assertEqual(consumed, 4)

        self.assertEqual(min(iter([9, 3, 7, 1, 5])), 1)
        self.assertEqual(max(iter(["a", "ccc", "bb"]), key=len), "ccc")
        self.assertEqual(math.fsum(iter([0.1] * 10)), 1.0)

    def test_empty_inputs_and_defaults(self):
        self.assertTrue(all(iter(())))
        self.assertFalse(any(iter(())))
        self.assertTrue(all({}))
        self.assertFalse(any(set()))
        self.assertEqual(math.fsum(iter(())), 0.0)
        self.assertEqual(min(iter(()), default="empty"), "empty")
        self.assertEqual(max(iter(()), default=42), 42)
        with self.assertRaises(ValueError):
            min(iter(()))
        with self.assertRaises(ValueError):
            max(iter(()))

    def test_hashing_and_sequence_storages(self):
        self.assertFalse(all([True, True, False, True]))
        self.assertTrue(any([0, 0, 1, 0]))
        self.assertFalse(all({1: "a", 0: "b"}))
        self.assertTrue(any({0, 2}))

    def test_exceptions_during_iteration_and_key(self):
        with self.assertRaises(RuntimeError):
            all(RaisingIter([True, True, True], 2))
        with self.assertRaises(RuntimeError):
            any(RaisingIter([False, False, False], 2))
        with self.assertRaises(RuntimeError):
            min(RaisingIter([5, 4, 3], 2))
        with self.assertRaises(RuntimeError):
            max(RaisingIter([1, 2, 3], 2))
        with self.assertRaises(RuntimeError):
            math.fsum(RaisingIter([1.0, 2.0, 3.0], 2))

        def bad_key(x):
            if x == 3:
                raise KeyError("bad key")
            return x

        with self.assertRaises(KeyError):
            max(iter([1, 2, 3, 4]), key=bad_key)

    def test_hot_workloads(self):
        self.assertEqual(max(range(15000)), 14999)
        self.assertEqual(min(range(15000)), 0)
        self.assertTrue(all(iter([True] * 12000)))
        self.assertFalse(any(iter([False] * 12000)))
        self.assertEqual(math.fsum(iter([1.0] * 12000)), 12000.0)


@unittest.skipUnless(sys.implementation.name == "graalpy", "GraalPy bytecode cache tests")
class StreamingPycLoadTests(unittest.TestCase):
    @staticmethod
    def _stat_dict(path):
        st = path.stat()
        return {"mtime": st.st_mtime, "size": st.st_size}

    def test_streaming_source_hash_across_chunk_boundaries(self):
        original_mode = _imp.check_hash_based_pycs
        self.addCleanup(setattr, _imp, "check_hash_based_pycs", original_mode)
        _imp.check_hash_based_pycs = "always"

        # Exercise multi-chunk (> 16 KiB) sources and every 0..8 tail alignment.
        for pad_len in (0, 1, 3, 7, 8, 8185, 8191, 8192, 8193, 16384 + 5):
            with self.subTest(pad_len=pad_len), tempfile.TemporaryDirectory() as tmp:
                src = Path(tmp) / f"mod_{pad_len}.py"
                comment = "#" + ("x" * pad_len) + "\n"
                body = (
                    comment
                    + "def uncalled_helper(a, b=10, *, kw='ok'):\n"
                    + "    '''helper doc'''\n"
                    + "    return (a + b, kw)\n"
                    + "\n"
                    + "def called_fn(v):\n"
                    + "    return v * 3\n"
                    + "\n"
                    + "RESULT = called_fn(7)\n"
                )
                raw = body.encode("utf-8")
                src.write_bytes(raw)
                pyc = Path(
                    py_compile.compile(
                        src,
                        doraise=True,
                        invalidation_mode=py_compile.PycInvalidationMode.CHECKED_HASH,
                    )
                )
                # Verify pyc header hash matches _imp.source_hash
                raw_magic = int.from_bytes(importlib.util.MAGIC_NUMBER, "little")
                self.assertEqual(pyc.read_bytes()[8:16], _imp.source_hash(raw_magic, raw))

                code = __graalpython__.load_bytecode_file(pyc, src, self._stat_dict(src))
                self.assertIsInstance(code, types.CodeType)

                # Delete .pyc before executing module to verify lazy child functions still run
                # from their bounded in-memory execution bytecode without needing the .pyc file.
                pyc.unlink()
                ns = {}
                exec(code, ns)
                self.assertEqual(ns["RESULT"], 21)
                fn = ns["uncalled_helper"]
                self.assertEqual(fn.__doc__, "helper doc")
                self.assertEqual(fn.__code__.co_name, "uncalled_helper")
                self.assertEqual(fn.__code__.co_argcount, 2)
                self.assertEqual(fn.__code__.co_kwonlyargcount, 1)
                self.assertEqual(fn.__code__.co_varnames, ("a", "b", "kw"))
                # First call lazily materializes the child root node even after pyc deletion.
                self.assertEqual(fn(5), (15, "ok"))

    def test_truncated_pyc_payload_raises_eof(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "trunc.py"
            src.write_bytes(b"def f(x):\n    return x + 1\n")
            os.utime(src, (100, 100))
            pyc = Path(py_compile.compile(src, doraise=True))
            full = pyc.read_bytes()
            self.assertGreater(len(full), 32)
            pyc.write_bytes(full[:24])
            with self.assertRaises(EOFError):
                __graalpython__.load_bytecode_file(pyc, src, self._stat_dict(src))

    def test_marshal_roundtrip_lazy_child_code(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "roundtrip.py"
            src.write_bytes(b"def inner(x, y=2):\n    return x * y\n")
            os.utime(src, (100, 100))
            pyc = Path(py_compile.compile(src, doraise=True))
            code = __graalpython__.load_bytecode_file(pyc, src, self._stat_dict(src))
            ns = {}
            exec(code, ns)
            dumped = marshal.dumps(ns["inner"].__code__)
            reloaded = marshal.loads(dumped)
            fn = types.FunctionType(reloaded, {}, argdefs=(2,))
            self.assertEqual(fn(6), 12)


if __name__ == "__main__":
    unittest.main()
