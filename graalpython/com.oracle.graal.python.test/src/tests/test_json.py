# Copyright (c) 2019, 2026, Oracle and/or its affiliates. All rights reserved.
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

import json
import os
import sys
import unittest

BIGINT_JSON_DATA = """
{
  "int_values": [
    1521583201297000000,
    13,
    5,
    1521583201297000000,
    67,
    87,
    1521583201331000000,
    1521583201347000000,
    10
  ]
}
"""


class JsonTest(unittest.TestCase):
    def test_float_scanner(self):
        tokens = [
            "-0.0",
            "0.0",
            "-0e2",
            "0.125",
            "-0.0101",
            "1.23E-002",
            "3.141592653589793",
            "9.007199254740993",
            "5e-324",
            "1e309",
            "1e-999999999999",
            "1e999999999999",
            "18446744073709551617.0",
            "1.00000000000000000000000000000000000000000000001",
        ]
        for value in (
            "1",
            "9007199254740991",
            "9007199254740992",
            "9007199254740993",
            "99.99",
        ):
            for exponent in (-23, -22, -1, 0, 1, 22, 23, 24):
                tokens.append(f"{value}e{exponent:+}")
        text = "[" + ",".join(tokens) + "]"
        self.assertEqual(
            [v.hex() for v in json.loads(text)], [float(v).hex() for v in tokens]
        )
        self.assertEqual(json.loads(text, parse_float=str), tokens)
        self.assertEqual(json.loads("[1, -2, 3.50]", parse_int=str), ["1", "-2", 3.5])
        for suffix in ("e+", "E-", "E"):
            self.assertEqual(json.JSONDecoder().raw_decode("1.5" + suffix), (1.5, 3))
            self.assertEqual(json.JSONDecoder().raw_decode("12" + suffix), (12, 2))

    def test_unpaired_high_surrogates(self):
        for source, expected in [
            (r"\ud800", "\ud800"),
            (r"\ud800a", "\ud800a"),
            (r"\ud800\n", "\ud800\n"),
            (r"\ud800\ud801\udc00", "\ud800\U00010400"),
            (r"\ud800a\udc00", "\ud800a\udc00"),
        ]:
            self.assertEqual(json.loads('"' + source + '"'), expected)

    def test_load_duplicate_nested_keys(self):
        text = '{"a": {"old": 0}, "b": [{"x": 1}], "a": {"last": [{"y": 2}]}, "c": {}}'
        result = json.loads(text)
        assert list(result.items()) == [
            ("a", {"last": [{"y": 2}]}),
            ("b", [{"x": 1}]),
            ("c", {}),
        ]
        result["d"] = 3
        del result["b"]
        assert list(result) == ["a", "c", "d"]
        assert result.popitem() == ("d", 3)
        assert json.loads(json.dumps(result)) == result

    def test_load_dict_index_sizes(self):
        for size in (0, 1, 4, 8, 32, 130, 1024, 33000):
            expected = {str(i): i for i in range(size)}
            result = json.loads(json.dumps(expected))
            assert list(result.items()) == list(expected.items())
            result["extra"] = None
            for i in range(0, size, 3):
                assert result.pop(str(i)) == i
            result.update(expected)
            assert result == dict(expected, extra=None)

    def test_load_duplicate_colliding_keys(self):
        # These strings have the same Java-style string hash.
        keys = [""]
        for _ in range(8):
            keys = [key + suffix for key in keys for suffix in ("Aa", "BB")]
        pairs = [(key, i) for i, key in enumerate(keys)]
        pairs += [(key, -i) for i, key in enumerate(reversed(keys))]
        text = (
            "{"
            + ",".join(json.dumps(key) + ":" + str(value) for key, value in pairs)
            + "}"
        )
        result = json.loads(text)
        assert list(result.items()) == list(dict(pairs).items())
        assert result == json.loads(text, object_pairs_hook=dict)

    def test_callable_object_hook(self):
        called = []

        class Hook:
            def __call__(self, obj):
                called.append(True)
                return obj

        hook_instance = Hook()
        result = json.loads('{"a": 1, "b": 2}', object_hook=hook_instance)
        assert len(called) == 1
        assert result == {"a": 1, "b": 2}

    def test_invalid_object_hook(self):
        with self.assertRaises(TypeError):
            json.loads('{"a": 1}', object_hook="not_a_function")

    def test_invalid_object_pairs_hook(self):
        with self.assertRaises(TypeError):
            json.loads('{"a": 1}', object_pairs_hook=12345)

    def test_dump(self):
        cwd = os.getcwd()
        new_file_path = os.path.join(cwd, "myFile.json")
        with open(new_file_path, "w") as f:
            json.dump(["a", "b", "c"], f)
        with open(new_file_path) as f:
            assert json.load(f) == ["a", "b", "c"]
        os.remove(new_file_path)

    def test_load_bigint(self):
        data = json.loads(BIGINT_JSON_DATA)
        assert "int_values" in data
        int_values_ = data["int_values"]
        assert isinstance(int_values_, list)
        assert set(int_values_) == {
            1521583201297000000,
            13,
            5,
            1521583201297000000,
            67,
            87,
            1521583201331000000,
            1521583201347000000,
            10,
        }

    def test_encode_surrogate(self):
        s = json.dumps({"foo": "\uda6a"})
        assert s == '{"foo": "\\uda6a"}'
        s = json.dumps({"foo": "\uda6a"}, ensure_ascii=False)
        assert s == '{"foo": "\uda6a"}'

    def test_dump_skipkeys_invalid_middle_key(self):
        assert (
            json.dumps({"first": 1, b"bad": 2, "last": 3}, skipkeys=True)
            == '{"first": 1, "last": 3}'
        )

    def test_dump_skipkeys_invalid_trailing_key(self):
        assert json.dumps({"first": 1, b"bad": 2}, skipkeys=True) == '{"first": 1}'

    def test_dump_skipkeys_default_returned_dict(self):
        class InvalidKey:
            pass

        class Unsupported:
            pass

        def default(obj):
            if isinstance(obj, Unsupported):
                return {"first": 1, InvalidKey(): 2, "last": 3}
            raise TypeError

        assert (
            json.dumps(Unsupported(), default=default, skipkeys=True)
            == '{"first": 1, "last": 3}'
        )

    @unittest.skipUnless(
        sys.implementation.name == "graalpy",
        "fixed only in later CPython versions, bug gh-110941",
    )
    def test_dump_empty_storage_dict_subclass_with_items(self):
        class StaticDict(dict):
            def keys(self):
                return ["a", "b"]

            def values(self):
                return [1, 2]

            def items(self):
                return zip(self.keys(), self.values())

            def __len__(self):
                return 2

        assert json.dumps(StaticDict()) == '{"a": 1, "b": 2}'

    def test_object_hook_nested(self):
        def hook(obj):
            return "hooked"

        assert (
            json.loads('{"outer": {"inner": {"leaf": 1}}}', object_hook=hook)
            == "hooked"
        )
        assert (
            json.loads('{"outer": {"inner": {"leaf": 1}}}', object_pairs_hook=hook)
            == "hooked"
        )

    def test_object_hook_nested_list_and_object(self):
        def hook(obj):
            return obj

        payload = (
            '{"seq": 2, "type": "request", "command": "attach", '
            '"arguments": {"justMyCode": true, "name": "Test", "type": "python", '
            '"program": "/tmp/code.py", "args": [], '
            '"connect": {"host": "127.0.0.1", "port": 5681}, '
            '"debugOptions": ["ShowReturnValue"]}}'
        )
        expected = {
            "seq": 2,
            "type": "request",
            "command": "attach",
            "arguments": {
                "justMyCode": True,
                "name": "Test",
                "type": "python",
                "program": "/tmp/code.py",
                "args": [],
                "connect": {"host": "127.0.0.1", "port": 5681},
                "debugOptions": ["ShowReturnValue"],
            },
        }
        assert json.loads(payload, object_hook=hook) == expected
        assert json.loads(payload, object_pairs_hook=dict) == expected


class JsonEdgeCasesTest(unittest.TestCase):
    def test_error_positions(self):
        for doc, msg, pos in (
            ("", "Expecting value", 0),
            ("\n [0,]", "Illegal trailing comma before end of array", 4),
            ('{"a":1,}', "Illegal trailing comma before end of object", 6),
            ('{"a" 1}', "Expecting ':' delimiter", 5),
            ("[0 1]", "Expecting ',' delimiter", 3),
            ("01", "Extra data", 1),
            ("-1.2e+", "Extra data", 4),
            ("[1.0e-]", "Expecting ',' delimiter", 4),
            (' "a\\n' + "b" * 64, "Unterminated string starting at", 1),
            ('"\\n' + "a" * 37 + '\x01"', "Invalid control character at", 40),
            ('"\\n' + "a" * 37 + '\\q"', "Invalid \\escape", 40),
            ('"\\n' + "a" * 37 + '\\u02xx"', "Invalid \\uXXXX escape", 41),
            ('"\\u123"', "Invalid \\uXXXX escape", 2),
            ('["\U0001d11e",\n  ?]', "Expecting value", 8),
        ):
            with self.subTest(doc=doc):
                with self.assertRaises(json.JSONDecodeError) as caught:
                    json.loads(doc)
                exc = caught.exception
                line = doc.count("\n", 0, pos) + 1
                column = pos - doc.rfind("\n", 0, pos)
                self.assertEqual(
                    (exc.msg, exc.pos, exc.lineno, exc.colno, exc.doc),
                    (msg, pos, line, column, doc),
                )
                self.assertEqual(
                    str(exc), f"{msg}: line {line} column {column} (char {pos})"
                )

    def test_hooks(self):
        events = []

        def hook(name):
            def parse(value):
                events.append((name, value))
                return f"{name}:{value}"

            return parse

        result = json.loads(
            "[1, -0, -1.50, 3.4E+02, 1e-8, NaN, Infinity, -Infinity]",
            parse_int=hook("i"),
            parse_float=hook("f"),
            parse_constant=hook("c"),
        )
        self.assertEqual(
            events,
            [
                ("i", "1"),
                ("i", "-0"),
                ("f", "-1.50"),
                ("f", "3.4E+02"),
                ("f", "1e-8"),
                ("c", "NaN"),
                ("c", "Infinity"),
                ("c", "-Infinity"),
            ],
        )
        self.assertEqual(result, [f"{k}:{v}" for k, v in events])
        text = r'{"a": 1, "\u0061": 2, "b": {"k": 3}}'
        self.assertEqual(json.loads(text), {"a": 2, "b": {"k": 3}})
        self.assertEqual(
            json.loads(text, object_hook=lambda d: list(d.items())),
            [("a", 2), ("b", [("k", 3)])],
        )
        self.assertEqual(
            json.loads(text, object_hook=self.fail, object_pairs_hook=tuple),
            (("a", 1), ("a", 2), ("b", (("k", 3),))),
        )
        keys = json.loads('[{"some_key": 1}, {"some_key": 2}]')
        self.assertIs(next(iter(keys[0])), next(iter(keys[1])))

        def stop(token):
            raise LookupError(token)

        with self.assertRaisesRegex(LookupError, "1.25"):
            json.loads("[1.25]", parse_float=stop)

    def test_repeated_objects_are_independent(self):
        rows = json.loads(
            "["
            + ",".join(['{"id": %d, "name": "n", "tags": []}' % i for i in range(50)])
            + "]"
        )
        for i, row in enumerate(rows):
            if i % 3 == 0:
                del row["name"]
            elif i % 3 == 1:
                row["extra%d" % i] = i
        for i, row in enumerate(rows):
            expected = {"id": i, "name": "n", "tags": []}
            if i % 3 == 0:
                del expected["name"]
            elif i % 3 == 1:
                expected["extra%d" % i] = i
            self.assertEqual(row, expected)
            self.assertEqual(list(row), list(expected))
            self.assertEqual([row[k] for k in expected], list(expected.values()))
            self.assertNotIn("missing", row)

    def test_objects_with_the_same_last_key(self):
        shapes = [
            ("a", "b", "z"),
            ("b", "a", "z"),
            ("a", "c", "z"),
            ("z",),
            ("a", "z"),
            ("d", "e", "z"),
            ("f", "g", "z"),
            ("a", "a", "z"),
            ("z", "z"),
        ]
        for _ in range(3):
            for repeat in (1, 2, 3):
                rows = [shape for shape in shapes for _ in range(repeat)] * 3
                text = (
                    "["
                    + ",".join(
                        "{"
                        + ",".join('"%s":%d' % (k, n) for n, k in enumerate(row))
                        + "}"
                        for row in rows
                    )
                    + "]"
                )
                for row, value in zip(rows, json.loads(text)):
                    expected = {k: n for n, k in enumerate(row)}
                    self.assertEqual(list(value.items()), list(expected.items()))
                    for k in "abcdefgz":
                        self.assertEqual(value.get(k), expected.get(k))

    def test_many_keys_per_object(self):
        for count in (1, 5, 6, 10, 11, 63, 64, 65, 200, 300):
            row = {"key%d" % i: i for i in range(count)}
            for value in json.loads(json.dumps([row] * 5)):
                self.assertEqual(value, row)
                value["new"] = 1
                self.assertEqual(len(value), count + 1)
                self.assertEqual(value.pop("key0"), 0)
                self.assertNotIn("key0", value)
