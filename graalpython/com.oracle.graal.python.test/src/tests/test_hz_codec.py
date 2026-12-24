# Licensed under the PYTHON SOFTWARE FOUNDATION LICENSE VERSION 2
"""Exercise HZ shifts through the Python and CJK codec interfaces."""
import codecs
import io
import unittest


class HZCodecTests(unittest.TestCase):
    def test_ascii_and_shifts(self):
        import _codecs_cn
        codec = _codecs_cn.getcodec('hz')
        for text, data in (('abc', b'abc'), ('~', b'~~'), ('聊~聊', b'~{AD~}~~~{AD~}')):
            with self.subTest(text=text):
                self.assertEqual(codec.encode(text), (data, len(text)))
                self.assertEqual(codec.decode(memoryview(data)), (text, len(data)))
                self.assertEqual(text.encode('hz'), data)
                self.assertEqual(data.decode('hz-gb-2312'), text)
        self.assertEqual(b'a~\n~{AD~}b'.decode('hzgb'), 'a聊b')

    def test_incremental_restore(self):
        encoder = codecs.getincrementalencoder('hz')()
        self.assertEqual(encoder.getstate(), 0)
        self.assertEqual(encoder.encode('abc聊'), b'abc~{AD')
        self.assertEqual(encoder.getstate(), 0x100)
        resumed = codecs.getincrementalencoder('hz')()
        resumed.setstate(encoder.getstate())
        self.assertEqual(resumed.encode('聊', True), b'AD~}')
        self.assertEqual(resumed.encode('', True), b'')

        decoder = codecs.getincrementaldecoder('hz')()
        self.assertEqual(decoder.decode(b'abc~'), 'abc')
        self.assertEqual(decoder.getstate(), (b'~', 0))
        self.assertEqual(decoder.decode(b'{A'), '')
        self.assertEqual(decoder.getstate(), (b'A', 1))
        resumed = codecs.getincrementaldecoder('hz')()
        resumed.setstate(decoder.getstate())
        self.assertEqual(resumed.decode(b'D~}~~', True), '聊~')

    def test_errors(self):
        self.assertEqual('聊🙂聊'.encode('hz', 'replace'), b'~{AD~}?~{AD~}')
        self.assertEqual('聊🙂聊'.encode('hz', 'ignore'), b'~{ADAD~}')
        self.assertEqual(b'ab~}cd'.decode('hz', 'replace'), 'ab\ufffd}cd')
        for data in (b'~', b'~{A', b'~{AD~'):
            self.assertRaises(UnicodeDecodeError, data.decode, 'hz')

    def test_streams(self):
        buf = io.BytesIO()
        writer = codecs.getwriter('hz')(buf)
        for char in 'abc聊聊~':
            writer.write(char)
        self.assertEqual(buf.getvalue(), b'abc~{ADAD~}~~')
        reader = codecs.getreader('hz')(io.BytesIO(buf.getvalue()))
        self.assertEqual(''.join(iter(lambda: reader.read(1), '')), 'abc聊聊~')


if __name__ == '__main__':
    unittest.main()
