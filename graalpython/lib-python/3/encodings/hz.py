#
# hz.py: Python Unicode Codec for HZ
#
# Written by Hye-Shik Chang <perky@FreeBSD.org>
#

import codecs
# GraalPy change: reuse the managed stateful codec loops with HZ shifts.
from . import _jis as mbc


class _HZCodec(mbc._JISCodec):
    escapes = {mbc._ASCII: b'~}', mbc._GB: b'~{'}
    initial_state = 0

    def _mapping(self, char):
        if char == '~':
            return mbc._ASCII, b'~~'
        if ord(char) < 0x80:
            return mbc._ASCII, (ord(char),)
        cell = mbc._double_cell(char, 'gb2312')
        return (mbc._GB, cell) if cell else None

    def _stateful_char(self, data, i, state):
        lead = data[i]
        if lead >= 0x80:
            return None, 1, state
        if not state and lead != 0x7e:
            return chr(lead), 1, state
        if i + 1 == len(data):
            return None, 0, state
        trail = data[i+1]
        if lead == 0x7e:
            if state and trail == 0x7d:
                return '', 2, 0
            if not state:
                if trail == 0x7b:
                    return '', 2, 1
                if trail == 0x7e:
                    return '~', 2, 0
                if trail == 0x0a:
                    return '', 2, 0
            return None, 1, state
        char = mbc._double_char(lead, trail, 'gb2312')
        return char, 2 if char else 1, state


codec = _HZCodec('hz')


class Codec(codecs.Codec):
    encode = codec.encode
    decode = codec.decode

class IncrementalEncoder(mbc.MultibyteIncrementalEncoder,
                         codecs.IncrementalEncoder):
    codec = codec

    def _pack_mode(self):
        return bytes((self._mode == mbc._GB,))

    def _unpack_mode(self, value):
        return mbc._GB if value else mbc._ASCII

class IncrementalDecoder(mbc.MultibyteIncrementalDecoder,
                         codecs.IncrementalDecoder):
    codec = codec

class StreamReader(mbc.MultibyteStreamReader, Codec, codecs.StreamReader):
    codec = codec

class StreamWriter(mbc.MultibyteStreamWriter, Codec, codecs.StreamWriter):
    codec = codec

def getregentry():
    return codecs.CodecInfo(
        name='hz',
        encode=Codec().encode,
        decode=Codec().decode,
        incrementalencoder=IncrementalEncoder,
        incrementaldecoder=IncrementalDecoder,
        streamreader=StreamReader,
        streamwriter=StreamWriter,
    )
