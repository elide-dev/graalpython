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
import math
import os
import sys
import threading
import time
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

    def test_escapes(self):
        for n in (0, 1, 13, 14, 15, 16, 17, 127, 4096):
            for middle in ("a" * n, "é" * n, "\U0001d11e" * n, "\udc00" * n):
                with self.subTest(n=n, first=ascii(middle[:1])):
                    source = r'"\n' + middle + r'\t\\\/\b\f\r\""'
                    expected = "\n" + middle + '\t\\/\b\f\r"'
                    self.assertEqual(json.loads(source), expected)
                    self.assertEqual(
                        json.decoder.scanstring(source + "more", 1),
                        (expected, len(source)),
                    )
                    if not middle.startswith("\udc00"):
                        self.assertEqual(
                            json.loads(json.dumps(expected, ensure_ascii=False)),
                            expected,
                        )
                    self.assertEqual(json.loads(json.dumps([expected])), [expected])
        self.assertEqual(
            json.loads('"\\tfoo\x00bar\\n"', strict=False), "\tfoo\x00bar\n"
        )
        self.assertEqual(
            json.loads(r'"\ud800\udc00\ud800x\udfff\udfff"'),
            "\U00010000\ud800x\udfff\udfff",
        )
        self.assertEqual(
            json.loads(r'"\ud800\ud800\udc00\ud800"'), "\ud800\U00010000\ud800"
        )
        self.assertEqual(json.loads(r'"\ud800' + '\udc00"'), "\ud800\udc00")
        self.assertEqual(
            json.loads(r'"\ud800' + "a" * 32 + r'\udc00"'),
            "\ud800" + "a" * 32 + "\udc00",
        )

    def test_characters_that_look_like_stops(self):
        # A byte of each of these equals a quote, a backslash or a control character.
        plain = "\u0122\u2222\u225c\u5c22\u5c5c\u011f\u1f01\u0100\u8022\uff5c\uffff\U0001225c\U00012222\U00015c00\U00100022\U0010ffff"
        for char in plain:
            for count in range(12):
                for stop, escaped in (
                    ('"', '\\"'),
                    ("\\", "\\\\"),
                    ("\n", "\\n"),
                    ("\x1f", "\\u001f"),
                    ("\x7f", "\x7f"),
                    ("", ""),
                ):
                    text = char * count + stop + char * 3 + stop
                    token = '"' + char * count + escaped + char * 3 + escaped + '"'
                    self.assertEqual(json.dumps(text, ensure_ascii=False), token)
                    self.assertEqual(json.loads(token), text)
                    self.assertEqual(
                        json.loads("[" + token + ',"' + char + '"]'), [text, char]
                    )
                with self.assertRaisesRegex(
                    json.JSONDecodeError, r"char %d\)" % (count + 1)
                ):
                    json.loads('"' + char * count + "\x1f" + char * 9 + '"')
                self.assertEqual(
                    json.loads(
                        '"' + char * count + "\x1f" + char * 9 + '"', strict=False
                    ),
                    char * count + "\x1f" + char * 9,
                )

    def test_unpaired_literal_after_escape(self):
        for n in (1, 13, 14, 15, 16, 17, 127, 4096):
            text = "\n" + "\udc00" * n + "\t"
            self.assertEqual(
                json.dumps(text, ensure_ascii=False), '"\\n' + "\udc00" * n + '\\t"'
            )

    def test_hex_pairs(self):
        escapes = {
            8: r"\b",
            9: r"\t",
            10: r"\n",
            12: r"\f",
            13: r"\r",
            34: r"\"",
            92: r"\\",
        }

        def escaped(cp):
            if cp in escapes:
                return escapes[cp]
            if 32 <= cp < 127:
                return chr(cp)
            if cp < 0x10000:
                return r"\u%04x" % cp
            return r"\u%04x\u%04x" % (
                0xD800 + ((cp - 0x10000) >> 10),
                0xDC00 + (cp & 1023),
            )

        points = (
            list(range(256))
            + [i * 257 for i in range(256)]
            + [0xD800, 0xDFFF, 0x10000, 0x10FFFF]
        )
        for n in (1, 15, 16, len(points)):
            for i in range(0, len(points), n):
                chunk = points[i : i + n]
                text = "".join(map(chr, chunk))
                token = '"' + "".join(map(escaped, chunk)) + '"'
                self.assertEqual(json.dumps(text), token)
                self.assertEqual(
                    json.dumps({text: text}), "{" + token + ": " + token + "}"
                )
        self.assertEqual(
            json.dumps("é\ud800\x7f\x01\n", ensure_ascii=False),
            '"é\ud800\x7f\\u0001\\n"',
        )

    def test_numbers(self):
        for digits in (1, 9, 10, 15, 16, 17, 18, 19, 20, 128):
            for sign in ("", "-"):
                token = sign + "9" * digits
                self.assertEqual(json.loads(token), int(token))
                self.assertEqual(json.dumps(int(token)), token)
                for point in range(1, digits):
                    decimal = sign + "9" * point + "." + "9" * (digits - point)
                    self.assertEqual(json.loads(decimal).hex(), float(decimal).hex())
        for token in (
            "0.0",
            "-0.0",
            "0.00000000000001",
            "0.000000000000001",
            "-0.0000000000001",
            "1.2345678901234",
            "3.141592653589793",
            "9007199254740993.0",
            "1.0e0",
            "-2E+12",
            "5e-324",
            "1e309",
            "-1e-999",
            "2.2250738585072014e-308",
            "1.7976931348623157e+308",
        ):
            with self.subTest(token=token):
                self.assertEqual(json.loads(token).hex(), float(token).hex())
        for token in (
            "-0.0",
            "1.0",
            "1e+16",
            "0.0001",
            "1e-05",
            "1.2345678901234567",
            "5e-324",
        ):
            self.assertEqual(json.dumps(float(token)), token)
        self.assertEqual(json.JSONDecoder().raw_decode("xx-1.25e+?", 2), (-1.25, 7))
        if (
            hasattr(sys, "get_int_max_str_digits")
            and 0 < sys.get_int_max_str_digits() < 10000
        ):
            oversized = "9" * (sys.get_int_max_str_digits() + 1)
            with self.assertRaises(ValueError):
                json.loads(oversized)
            self.assertEqual(json.loads(oversized, parse_int=str), oversized)

    def test_nonfinite(self):
        values = json.loads("[NaN, Infinity, -Infinity]")
        self.assertTrue(math.isnan(values[0]))
        self.assertEqual(values[1:], [math.inf, -math.inf])
        self.assertEqual(json.dumps(values), "[NaN, Infinity, -Infinity]")
        for value in values:
            with self.assertRaisesRegex(
                ValueError, "Out of range float values are not JSON compliant"
            ):
                json.dumps([value], allow_nan=False)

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

    def test_options_and_subclasses(self):
        class D(dict):
            def items(self):
                return [("z", "é"), ("a", [1])]

        class L(list):
            def __iter__(self):
                return iter(["x", "y"])

        class S(str):
            def __str__(self):
                return "not the value"

        self.assertEqual(
            json.dumps(
                D(k=0),
                sort_keys=True,
                ensure_ascii=False,
                indent="\t",
                separators=(",", ":"),
            ),
            '{\n\t"a":[\n\t\t1\n\t],\n\t"z":"é"\n}',
        )
        self.assertEqual(json.dumps(L([1])), '["x", "y"]')

        class E(dict):
            pass

        for sort_keys in (False, True):
            self.assertEqual(
                json.dumps({"a": E(), "b": [E()]}, indent=1, sort_keys=sort_keys),
                '{\n "a": {},\n "b": [\n  {}\n ]\n}',
            )
        self.assertEqual(json.dumps({S("a"): S("é")}), r'{"a": "\u00e9"}')
        self.assertEqual(json.loads(S("[1,2]")), [1, 2])
        self.assertEqual(
            json.dumps({"a": (1, 2)}, indent=2), '{\n  "a": [\n    1,\n    2\n  ]\n}'
        )
        self.assertEqual(json.dumps({(1,): 0, "k": 1}, skipkeys=True), '{"k": 1}')
        self.assertEqual(
            json.dumps({1: True, None: 2, "x": 3}, separators=(";", "=")),
            '{"1"=true;"null"=2;"x"=3}',
        )
        self.assertEqual(
            json.dumps([object()], default=lambda value: {"k": 1}), '[{"k": 1}]'
        )

    def test_separators(self):
        parts = (
            "",
            ",",
            ":",
            "?",
            ", ",
            " = ",
            "1234567",
            "12345678",
            "123456789",
            " a long separator ",
            "\x7f",
            "\x80",
            "\xe9",
            "\u6771",
            "\U0001f600",
            "1234567\xe9",
        )
        for item in parts:
            for key in parts:
                for ensure_ascii in (True, False):
                    text = json.dumps(
                        {"a": [1, "x", None], "b": {}, "c": "\u6771"},
                        separators=(item, key),
                        ensure_ascii=ensure_ascii,
                    )
                    last = r'"\u6771"' if ensure_ascii else '"\u6771"'
                    self.assertEqual(
                        text,
                        '{"a"'
                        + key
                        + "[1"
                        + item
                        + '"x"'
                        + item
                        + "null]"
                        + item
                        + '"b"'
                        + key
                        + "{}"
                        + item
                        + '"c"'
                        + key
                        + last
                        + "}",
                    )

    def test_mutation(self):
        marker = object()
        data = [marker, 2]

        def append_item(_):
            data.append(3)
            return 1

        self.assertEqual(json.dumps(data, default=append_item), "[1, 2, 3]")
        data = [marker, 2]

        def clear(_):
            data.clear()
            return 1

        with self.subTest(action="clear"):
            self.assertEqual(json.dumps(data, default=clear), "[1]")
        obj = {"a": marker, "b": 1}

        def replace(_):
            obj["b"] = 3
            return 2

        self.assertEqual(json.dumps(obj, default=replace), '{"a": 2, "b": 3}')

    def test_default_updates_instance_dict(self):
        class Record:
            pass

        record = Record()

        def update(_):
            record.b = 20
            return [42]

        def remove(_):
            del record.b
            return [42]

        record.a = object()
        record.b = 1
        self.assertEqual(json.dumps(vars(record), default=update, sort_keys=True), '{"a": [42], "b": 1}')
        record.b = 1
        self.assertEqual(json.dumps(vars(record), default=update), '{"a": [42], "b": 20}')
        self.assertEqual(json.dumps(vars(record), default=remove), '{"a": [42]}')

    @unittest.skipUnless(sys.implementation.name == 'graalpy', 'GraalPy dictionary iteration semantics')
    def test_default_replaces_dict_storage(self):
        obj = json.loads('{"drop":0,"b":0,"c":1,"d":2}')
        del obj['drop']
        obj['b'] = object()

        def grow(_):
            obj['seen'] = True
            return 1

        self.assertEqual(json.dumps(obj, default=grow), '{"b": 1, "c": 1, "d": 2}')
        obj = {'a': object(), 'b': 1}

        def clear(_):
            obj.clear()
            return 1

        self.assertEqual(json.dumps(obj, default=clear), '{"a": 1, "b": 1}')

    def test_cycles(self):
        data = []
        data.append(data)
        marker = object()
        for obj in (data, marker):
            with self.assertRaisesRegex(ValueError, "^Circular reference detected$"):
                json.dumps(obj, default=lambda value: value)
        self.assertEqual(json.dumps([[], []], check_circular=False), "[[], []]")
        shared = {"k": 1}
        self.assertEqual(json.dumps([shared, shared]), '[{"k": 1}, {"k": 1}]')
        with self.assertRaises(RecursionError):
            json.dumps(data, check_circular=False)
        with self.assertRaises(RecursionError):
            json.loads("[" * 50002 + "]" * 50002)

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

    def test_nested_calls(self):
        class Box:
            def __init__(self, value):
                self.value = value

        def default(box):
            # Each level writes its own text while the outer ones are unfinished.
            return json.loads(json.dumps(box.value, default=default))

        value = Box([1, "x" * 3000, Box({"a": Box("\xe9" * 500), "b": 2.5}), Box([])])
        self.assertEqual(
            json.loads(json.dumps([value, "end", value], default=default)),
            [
                [1, "x" * 3000, {"a": "\xe9" * 500, "b": 2.5}, []],
                "end",
                [1, "x" * 3000, {"a": "\xe9" * 500, "b": 2.5}, []],
            ],
        )
        inner = json.JSONDecoder(object_hook=lambda d: d)
        hook = lambda d: (
            inner.decode(json.dumps(d)) if "x" in d else json.loads(json.dumps(d))
        )
        text = '[{"a": {"x": 1, "b": {"a": 2}}, "b": 3}, {"x": {"x": {}}, "b": "c"}]'
        self.assertEqual(json.loads(text, object_hook=hook), json.loads(text))

    def test_result_sizes(self):
        for size in (
            0,
            1,
            1000,
            1021,
            1022,
            1023,
            1024,
            1025,
            65536,
            229376,
            262141,
            262142,
            262143,
            262144,
            262145,
            300000,
            600000,
        ):
            for char in ("a", "\x7f", "\xe9", "\u6771", "\U0001d11e"):
                text = char * (size // len(json.dumps(char)[1:-1]))
                first = json.dumps(text)
                second = json.dumps([text, 1], ensure_ascii=False)
                self.assertEqual(json.dumps("other"), '"other"')
                self.assertEqual(first, '"' + json.dumps(char)[1:-1] * len(text) + '"')
                self.assertEqual(second, '["' + char * len(text) + '", 1]')

    def test_errors_do_not_leave_text_behind(self):
        for _ in range(3):
            with self.assertRaises(TypeError):
                json.dumps(["before", object()])
            with self.assertRaises(ValueError):
                json.dumps(["before", float("nan")], allow_nan=False)
            self.assertEqual(json.dumps([1]), "[1]")

    def test_threads(self):
        shared = {"k%d" % i: [i, str(i), {"v": i / 2}] for i in range(200)}
        stop = threading.Event()
        failures = []

        def work(number):
            row = {
                "id": number,
                "name": "thread %d" % number,
                "values": [number / 4] * 20,
                "k%d" % number: {"a": "\xe9" * number},
            }
            try:
                while not stop.is_set():
                    text = json.dumps([row] * 20)
                    value = json.loads(text)
                    if value != [row] * 20:
                        raise AssertionError((number, value))
                    try:
                        if not isinstance(json.loads(json.dumps(shared)), dict):
                            raise AssertionError("shared")
                    except RuntimeError as e:
                        if "changed" not in str(e):
                            raise
            except BaseException as e:
                failures.append(repr(e)[:500])
                stop.set()

        def change():
            i = 200
            while not stop.is_set():
                shared["k%d" % i] = [i]
                del shared["k%d" % (i - 200)]
                shared["k%d" % i].append("x")
                i += 1

        threads = [threading.Thread(target=work, args=(i,)) for i in range(4)] + [
            threading.Thread(target=change)
        ]
        for t in threads:
            t.start()
        time.sleep(1)
        stop.set()
        for t in threads:
            t.join()
        self.assertEqual(failures, [])
