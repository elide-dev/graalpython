# Licensed under the PYTHON SOFTWARE FOUNDATION LICENSE VERSION 2
"""Exercise the managed Japanese codecs through public and CJK interfaces."""
import codecs
import io
import unittest


class JISCodecTests(unittest.TestCase):
    # Independent CPython vectors. The chosen characters distinguish the variants.
    samples = {
        'euc_jis_2004': ('あ俱丂ｱ', b'\xa4\xa2\xae\xa1\x8f\xa1\xa2\x8e\xb1'),
        'euc_jisx0213': ('あ鬝丂ｱ', b'\xa4\xa2\x8f\xfd\xbb\x8f\xa1\xa2\x8e\xb1'),
        'iso2022_jp_1': ('あ丂¥‾', b'\x1b$B$"\x1b$(D0!\x1b(J\\~\x1b(B'),
        'iso2022_jp_2': ('あ\xad韩\u3000', b'\x1b$B$"\x1b$(C!)\x1b$(A:+\x1b$B!!\x1b(B'),
        'iso2022_jp_ext': ('あｱ丂', b'\x1b$B$"\x1b(I1\x1b$(D0!\x1b(B'),
        'iso2022_jp_3': ('あ𠀋㐆', b'\x1b$B$"\x1b$(O."\x1b$(P!-\x1b(B'),
        'iso2022_jp_2004': ('あ俱㐆', b'\x1b$B$"\x1b$(Q.!\x1b$(P!-\x1b(B'),
    }

    def test_lookup(self):
        import _codecs_jp
        import _codecs_iso2022
        # Exercise the JDK tables as well as codec registration in Native Image.
        for name in ('iso2022_jp', 'euc_jp', 'shift_jis_2004', 'shift_jisx0213', 'shift_jis', 'cp932',
                     'iso2022_kr', 'cp949', 'euc_kr', 'johab', 'gb2312', 'gbk', 'gb18030', 'hz',
                     'big5', 'big5hkscs', 'cp950'):
            with self.subTest(name=name):
                self.assertEqual('a中b'.encode(name).decode(name), 'a中b')
        for name, (text, data) in self.samples.items():
            with self.subTest(name=name):
                self.assertEqual(codecs.lookup(name.replace('_', '-')).name, name)
                module = _codecs_jp if name.startswith('euc') else _codecs_iso2022
                codec = module.getcodec(name)
                self.assertEqual(codec.encode(text), (data, len(text)))
                self.assertEqual(codec.decode(memoryview(data)), (text, len(data)))
                self.assertEqual(text.encode(name), data)
                self.assertEqual(data.decode(name), text)
        self.assertEqual(codecs.lookup('jisx0213').name, 'euc_jis_2004')
        self.assertEqual(codecs.lookup('eucjisx0213').name, 'euc_jisx0213')
        self.assertEqual(codecs.lookup('iso-2022-jp-ext').name, 'iso2022_jp_ext')

    def test_incremental_restore(self):
        for name, (text, data) in self.samples.items():
            for i in range(len(data) + 1):
                with self.subTest(name=name, offset=i):
                    reader = codecs.getincrementaldecoder(name)()
                    prefix = reader.decode(data[:i])
                    resumed = codecs.getincrementaldecoder(name)()
                    resumed.setstate(reader.getstate())
                    self.assertEqual(prefix + resumed.decode(data[i:], True), text)
            for i in range(len(text) + 1):
                with self.subTest(name=name, offset=i):
                    writer = codecs.getincrementalencoder(name)()
                    prefix = writer.encode(text[:i])
                    resumed = codecs.getincrementalencoder(name)()
                    resumed.setstate(writer.getstate())
                    self.assertEqual(prefix + resumed.encode(text[i:], True), data)

    def test_jp2_character_sets(self):
        self.assertEqual('\xad'.encode('iso-2022-jp-2'), b'\x1b$(C!)\x1b(B')
        self.assertRaises(UnicodeEncodeError, '\xad'.encode, 'iso2022_jp_1')
        self.assertEqual(b'\x1b$(C$T'.decode('iso2022_jp_2'), '\u3164')
        self.assertRaises(UnicodeEncodeError, '\u327e'.encode, 'iso2022_jp_2')
        self.assertRaises(UnicodeDecodeError, b'\x1b$(C"h'.decode, 'iso2022_jp_2')

    def test_jp2_single_shift(self):
        data = b'\x1b.A\x1bNi \x1b.F\x1bNA\x1b$B$"\x1bNB$"'
        for i in range(len(data) + 1):
            decoder = codecs.getincrementaldecoder('iso2022_jp_2')()
            prefix = decoder.decode(data[:i])
            resumed = codecs.getincrementaldecoder('iso2022_jp_2')()
            resumed.setstate(decoder.getstate())
            self.assertEqual(prefix + resumed.decode(data[i:], True), 'é ΑあΒあ')
        self.assertRaises(UnicodeDecodeError, b'\x1b.F\x1bN$'.decode, 'iso2022_jp_2')

    def test_jp2_unsupported_single_shift(self):
        name = 'iso2022_jp_2'
        designation = b'\x1b.J'
        self.assertEqual((designation + b'x').decode(name), 'x')
        self.assertEqual((designation + b'\x1b.A\x1bNx').decode(name), 'ø')
        self.assertEqual((designation + b'\x1bN').decode(name, 'replace'), '\ufffd')
        for errors in ('strict', 'replace', 'ignore'):
            data = designation + b'\x1bNx'
            with self.assertRaisesRegex(RuntimeError, 'internal codec error'):
                data.decode(name, errors)
            for split in range(len(data)):
                with self.subTest(errors=errors, split=split):
                    decoder = codecs.getincrementaldecoder(name)(errors)
                    self.assertEqual(decoder.decode(data[:split]), '')
                    with self.assertRaisesRegex(RuntimeError, 'internal codec error'):
                        decoder.decode(data[split:], True)
                    self.assertEqual(decoder.getstate(), (b'', 0x4a4242))
                    self.assertEqual(decoder.decode(b'\x1b.B\x1bNx', True), 'x')

    def test_jp2_single_shift_error_state(self):
        decoder = codecs.getincrementaldecoder('iso2022_jp_2')()
        self.assertEqual(decoder.decode(b'\x1b.F\x1bN'), '')
        self.assertRaises(UnicodeDecodeError, decoder.decode, b'', True)
        self.assertEqual(decoder.getstate(), (b'\x1bN', 0x464242))
        self.assertRaises(UnicodeDecodeError, decoder.decode, b'$', True)
        self.assertEqual(decoder.getstate(), (b'', 0x464242))
        self.assertEqual(decoder.decode(b'\x1bNA', True), 'Α')

    def test_revision_announcement(self):
        for name in self.samples:
            if not name.startswith('iso2022'):
                continue
            with self.subTest(name=name):
                decoder = codecs.getincrementaldecoder(name)('replace')
                self.assertEqual(decoder.decode(b'\x1b&@X'), '')
                self.assertEqual(decoder.decode(b'Y!', True), '\ufffd!')
                self.assertEqual(b'\x1b&@\x1b$B$"'.decode(name), 'あ')

    def test_combining_pairs(self):
        for name in ('euc_jis_2004', 'euc_jisx0213', 'iso2022_jp_2004', 'iso2022_jp_3'):
            with self.subTest(name=name):
                writer = codecs.getincrementalencoder(name)()
                prefix = writer.encode('あか')
                saved = writer.getstate()
                self.assertEqual(prefix + writer.encode('\u309a', True), 'あか\u309a'.encode(name))
                writer.setstate(saved)
                self.assertEqual(prefix + writer.encode('', True), 'あか'.encode(name))
                writer.reset()
                self.assertEqual(writer.encode('æ'), b'')
                if name.startswith('euc'):
                    with self.assertRaises(UnicodeEncodeError):
                        writer.encode('🙂')
                self.assertEqual(writer.encode('\u0300', True), 'æ\u0300'.encode(name))

    def test_distinct_repertoires(self):
        for name in ('euc_jisx0213', 'iso2022_jp_3'):
            self.assertRaises(UnicodeEncodeError, '俱'.encode, name)
        for name in ('iso2022_jp_1', 'iso2022_jp_3', 'iso2022_jp_2004'):
            self.assertRaises(UnicodeEncodeError, 'ｱ'.encode, name)
        self.assertEqual(b'\xae\xa1'.decode('euc_jisx0213', 'replace'), '\ufffd')
        self.assertEqual(b'\x8f\xfd\xbb'.decode('euc_jis_2004'), '鬜')
        self.assertEqual(b'\x8f\xfd\xbb'.decode('euc_jisx0213'), '鬝')
        self.assertEqual(b'\x1b$(P};'.decode('iso2022_jp_3'), '鬜')
        self.assertEqual(b'\x1b$B$"\x1b(B'.decode('iso2022_jp_ext'), 'あ')
        self.assertEqual(b'\x1b$(O.!'.decode('iso2022_jp_3', 'ignore'), '')
        self.assertEqual(b'\x1b$(Q.!'.decode('iso2022_jp_2004'), '俱')

    def test_streams(self):
        for name, (text, data) in self.samples.items():
            with self.subTest(name=name):
                buf = io.BytesIO()
                writer = codecs.getwriter(name)(buf)
                for c in text:
                    writer.write(c)
                writer.reset()
                self.assertEqual(buf.getvalue(), data.removesuffix(b'\x1b(B'))
                writer.write('A')
                self.assertEqual(buf.getvalue(), data + b'A')
                reader = codecs.getreader(name)(io.BytesIO(data))
                self.assertEqual(''.join(iter(lambda: reader.read(1), '')), text)

    def test_truncated_input(self):
        for name, data in (('euc_jis_2004', b'\x8f\xa1'), ('iso2022_jp_1', b'\x1b$(')):
            with self.subTest(name=name):
                decoder = codecs.getincrementaldecoder(name)()
                self.assertEqual(decoder.decode(data), '')
                with self.assertRaises(UnicodeDecodeError) as error:
                    decoder.decode(b'', True)
                self.assertEqual((error.exception.start, error.exception.end), (0, len(data)))
                self.assertEqual(data.decode(name, 'replace'), '\ufffd')
                self.assertEqual(data.decode(name, 'ignore'), '')


if __name__ == '__main__':
    unittest.main()
