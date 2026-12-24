# Copyright (c) 2019, 2026, Oracle and/or its affiliates.
# Copyright (C) 1996-2017 Python Software Foundation
#
# Licensed under the PYTHON SOFTWARE FOUNDATION LICENSE VERSION 2

import unittest
import binascii
import array
import sys

class MyInt():
    def __init__(self, value):
        self.value = value

    def __index__(self):
        return self.value

    def __bool__(self):
        return bool(self.value)

class BinASCIITest(unittest.TestCase):

    type2test = bytes

    def test_b2a_base64_newline(self):
        b = self.type2test(b'hello')
        self.assertEqual(binascii.b2a_base64(b),
                         b'aGVsbG8=\n')
        if (sys.version_info.major >= 3 and sys.version_info.minor >= 6):
            self.assertEqual(binascii.b2a_base64(b, newline=True),
                         b'aGVsbG8=\n')
            self.assertEqual(binascii.b2a_base64(b, newline=False),
                         b'aGVsbG8=')

    def test_b2a_base64_int_newline(self):
        b = self.type2test(b'hello')
        if (sys.version_info.major >= 3 and sys.version_info.minor >= 6):
            self.assertEqual(binascii.b2a_base64(b, newline=125),
                         b'aGVsbG8=\n')
            self.assertEqual(binascii.b2a_base64(b, newline=-10),
                         b'aGVsbG8=\n')
            self.assertEqual(binascii.b2a_base64(b, newline=0),
                         b'aGVsbG8=')

    def test_b2a_base64_object_newline(self):
        b = self.type2test(b'hello')
        if (sys.version_info.major >= 3 and sys.version_info.minor >= 6):
            self.assertEqual(binascii.b2a_base64(b, newline=MyInt(125)),
                         b'aGVsbG8=\n')
            self.assertEqual(binascii.b2a_base64(b, newline=MyInt(-10)),
                         b'aGVsbG8=\n')
            self.assertEqual(binascii.b2a_base64(b, newline=MyInt(0)),
                         b'aGVsbG8=')

    def test_b2a_base64_str_newline(self):
        b = self.type2test(b'hello')
        if (sys.version_info.major >= 3 and sys.version_info.minor >= 6):
            self.assertEqual(binascii.b2a_base64(b, newline='ahoj'), b'aGVsbG8=\n')
            self.assertEqual(binascii.b2a_base64(b, newline=''), b'aGVsbG8=')

    def test_b2a_base64_return_type(self):
        b = self.type2test(b'hello')
        self.assertEqual(type(binascii.b2a_base64(b)), bytes)
        if (sys.version_info.major >= 3 and sys.version_info.minor >= 6):
            self.assertEqual(type(binascii.b2a_base64(b, newline=False)), bytes)
            
    def test_a2b_hex(self):
        b = self.type2test(b'68656c6c6f')
        self.assertEqual(binascii.unhexlify(b), b'hello')
        b = self.type2test(b'68656C6c6F')
        self.assertEqual(binascii.unhexlify(b), b'hello')

    def test_b2a_hex(self):
        b = self.type2test(b'helloo')
        self.assertEqual(binascii.hexlify(b), b'68656c6c6f6f')

    def test_b2a_base64_padding(self):
        b = self.type2test(b'cDXriAy/7i02kBeDkN0m2RIDz85w6pwuHkt2PZ4VmT2PQc1TZs8Ebvf6eKDFcD/S====')
        self.assertEqual(binascii.a2b_base64(b), b'p5\xeb\x88\x0c\xbf\xee-6\x90\x17\x83\x90\xdd&\xd9\x12\x03\xcf\xcep\xea\x9c.\x1eKv=\x9e\x15\x99=\x8fA\xcdSf\xcf\x04n\xf7\xfax\xa0\xc5p?\xd2')

class ArrayBinASCIITest(BinASCIITest):
    def type2test(self, s):
        return array.array('b', list(s))


class BytearrayBinASCIITest(BinASCIITest):
    type2test = bytearray


class MemoryviewBinASCIITest(BinASCIITest):
    type2test = memoryview


class BinASCIICodecTests(unittest.TestCase):
    def test_base64_padding_messages(self):
        for data, message in (
            (b'ab=c', 'Discontinuous padding not allowed'),
            (b'=abc', 'Leading padding not allowed'),
            (b'YQ==extra', 'Excess data after padding'),
            (b'abc==', 'Excess padding not allowed'),
            (b'abc=\n', 'Only base64 data is allowed'),
            (b'ab=', 'Incorrect padding'),
            (b'abcde', 'Invalid base64-encoded string: number of data characters (5) '
                       'cannot be 1 more than a multiple of 4'),
        ):
            with self.subTest(data=data):
                with self.assertRaises(binascii.Error) as caught:
                    binascii.a2b_base64(data, strict_mode=True)
                self.assertEqual(str(caught.exception), message)
        self.assertEqual(binascii.a2b_base64('ab==cd'), b'i\xb7\x1d')

    def test_hex_separators(self):
        for convert in (binascii.b2a_hex, binascii.hexlify):
            with self.subTest(name=convert.__name__):
                data = bytearray(b'\x01\x23\x45\x67\x89')
                self.assertEqual(convert(data, '.', 2), b'01.2345.6789')
                self.assertEqual(convert(data, sep=b':', bytes_per_sep=-2), b'0123:4567:89')
                self.assertEqual(convert(data, b'\xff', 4), b'01\xff23456789')
                self.assertEqual(convert(data, ':', 0), b'0123456789')
                self.assertEqual(convert(data, bytes_per_sep=2), b'0123456789')
                self.assertEqual(convert(data, ':', -2147483648), b'0123456789')
                self.assertEqual(convert(b'', ':'), b'')
                self.assertRaises(ValueError, convert, data, '::')
                self.assertRaises(ValueError, convert, data, '\u0100')
                self.assertRaises(TypeError, convert, data, bytearray(b':'))
                data.clear()  # Even failed conversions must release their input buffer.

    def test_quoted_printable(self):
        text = memoryview(b'!a b_\t\r\n.\n!')[1:-1]
        encoded = binascii.b2a_qp(text, False, True, True)
        self.assertEqual(encoded, b'a_b=5F=09\r\n=2E\r\n')
        self.assertEqual(binascii.a2b_qp(data=encoded.decode(), header=True), b'a b_\t\r\n.\r\n')
        self.assertEqual(binascii.b2a_qp(data=b'abc= \n', quotetabs=True, istext=False), b'abc=3D=20=0A')
        self.assertEqual(binascii.b2a_qp(b'x' * 74 + b'=\r\n'), b'x' * 74 + b'=\r\n=3D\r\n')
        self.assertEqual(binascii.a2b_qp(b'==A=ff=QZ=\rignored\nend='), b'=A\xff=QZend')

    def test_uu_lines(self):
        for size in range(46):
            data = bytes(range(size))
            for backtick in (True, False):
                encoded = binascii.b2a_uu(data, backtick=backtick)
                self.assertEqual(binascii.a2b_uu(encoded.decode()), data)
                self.assertEqual(encoded[-1:], b'\n')
                if backtick:
                    self.assertNotIn(b' ', encoded)
        self.assertEqual(binascii.a2b_uu(b'!'), b'\0')
        self.assertRaisesRegex(binascii.Error, 'Missing length byte', binascii.a2b_uu, b'')
        self.assertRaisesRegex(binascii.Error, 'Illegal char', binascii.a2b_uu, b'!\0')
        self.assertRaisesRegex(binascii.Error, 'Trailing garbage', binascii.a2b_uu, b'!!!!')
        self.assertRaisesRegex(binascii.Error, 'At most 45 bytes', binascii.b2a_uu, b'x' * 46)
        self.assertRaises(TypeError, binascii.b2a_uu, b'', True)


class IndependetTest(unittest.TestCase):

    def test_b2a_base64_wrong_first_arg(self):
        if (sys.version_info.major >= 3 and sys.version_info.minor >= 6):
            self.assertRaises(TypeError, binascii.b2a_base64, 'Ahoj', newline=True)
            self.assertRaises(TypeError, binascii.b2a_base64, 10, newline=True)
