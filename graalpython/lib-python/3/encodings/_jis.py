# GraalPy change: managed JIS codecs for variants without a matching JDK charset.
"""Shared EUC-JIS, ISO-2022-JP and HZ codec machinery.

Cells use JIS coordinates (0x21..0x7e) independent of wire encoding.
The ISO-2022 state uses the designation's final byte, with bit 7 set
for two-byte character sets, just like CPython's incremental codecs.
"""
import codecs

from ._jis_tables import ADDED_2004, JIS0208, JIS0212, JIS0213_EXTRA, JIS0213_PLANE2, PAIRS

_ASCII, _ROMAN, _KANA = 0x42, 0x4a, 0x49
_1978, _0208, _0212, _2000, _PLANE2, _2004 = 0xc0, 0xc2, 0xc4, 0xcf, 0xd0, 0xd1
_GB, _KS = 0xc1, 0xc3
_LATIN1, _GREEK = 0x41, 0x46
_ESCAPE = {
    _GB: b'\x1b$(A', _KS: b'\x1b$(C',
    _ASCII: b'\x1b(B', _ROMAN: b'\x1b(J', _KANA: b'\x1b(I',
    _0208: b'\x1b$B', _0212: b'\x1b$(D', _2000: b'\x1b$(O',
    _PLANE2: b'\x1b$(P', _2004: b'\x1b$(Q',
}
_PAIR_START = frozenset(s[0] for s in PAIRS.values())
_PAIR_CELLS = {s: cell for cell, s in PAIRS.items()}
_TABLES = {_0208: JIS0208, _0212: JIS0212, _2004: JIS0213_EXTRA, _PLANE2: JIS0213_PLANE2}
_REVERSE = {}


def _lookup(table, row, col):
    line = table.get(row)
    if line and 0x21 <= col <= 0x7e:
        char = line[col - 0x21]
        if char != '.':
            return char
    return None


def _cell(plane, char):
    # Share reverse maps across variants. Readers never need to allocate them.
    if plane not in _REVERSE:
        _REVERSE[plane] = {c: (row, col) for row, line in _TABLES[plane].items()
                           for col, c in enumerate(line, 0x21) if c != '.'}
    return _REVERSE[plane].get(char)


def _error(errors, exc):
    if errors == 'strict':
        raise exc
    result = codecs.lookup_error(errors)(exc)
    if not isinstance(result, tuple) or len(result) != 2:
        raise TypeError('error handler must return a (replacement, position) tuple')
    replacement, pos = result
    if not isinstance(pos, int):
        raise TypeError('error handler position must be an integer')
    if pos < 0:
        pos += len(exc.object)
    if not 0 <= pos <= len(exc.object):
        raise IndexError('position from error handler out of bounds')
    return replacement, pos


def _errors(errors):
    if errors is None:
        return 'strict'
    if not isinstance(errors, str):
        raise TypeError('errors must be a string')
    return errors


def _bytes(data):
    return data if isinstance(data, bytes) else memoryview(data).tobytes()


def _double_cell(char, encoding):
    data = char.encode(encoding, 'ignore')
    if len(data) == 2:
        return data[0] & 0x7f, data[1] & 0x7f
    return None


def _double_char(row, col, encoding):
    if 0x21 <= row <= 0x7e and 0x21 <= col <= 0x7e:
        return bytes((row | 0x80, col | 0x80)).decode(encoding, 'ignore') or None
    return None


class _JISCodec:
    escapes = _ESCAPE
    initial_state = 0x424242

    def __init__(self, name, plane=None):
        self.name = name
        self.euc = name.startswith('euc')
        self.jp2 = name == 'iso2022_jp_2'
        self.plane = plane
        self.modes = {_ASCII, _0208}
        if plane:
            self.modes.update((plane, _PLANE2))
        else:
            self.modes.update((_1978, _0212, _ROMAN))
            if name == 'iso2022_jp_ext':
                self.modes.add(_KANA)
            elif self.jp2:
                self.modes.update((_KS, _GB))

    def _mapping(self, char):
        if len(char) == 2:
            return self.plane, _PAIR_CELLS[char]
        cp = ord(char)
        if cp < 0x80:
            return _ASCII, (cp,)
        if self.euc or _KANA in self.modes:
            if 0xff61 <= cp <= 0xff9f:
                return _KANA, (cp - 0xff40,)
        if _ROMAN in self.modes and char in '¥‾':
            return _ROMAN, (0x5c if char == '¥' else 0x7e,)
        cell = _cell(_0208, char)
        if cell:
            return _0208, cell
        if self.plane:
            if self.euc and char == '～':
                return self.plane, (0x22, 0x32)
            cell = _cell(_2004, char)
            if cell:
                if self.plane == _2000 and cell in ADDED_2004:
                    # Reject these even where JIS X 0212 has a duplicate.
                    return None
                return self.plane, cell
            # JIS X 0213:2004 corrected the mapping for plane 2, row 93, cell 27.
            if self.plane == _2000 and char in '鬜鬝':
                return (_PLANE2, (0x7d, 0x3b)) if char == '鬝' else None
            cell = _cell(_PLANE2, char)
            if cell:
                return _PLANE2, cell
        if self.euc or _0212 in self.modes:
            cell = _cell(_0212, char)
            if cell:
                return _0212, cell
        if self.jp2:
            # JP-2 prefers JIS, then KS X 1001, then GB 2312. The JDK EUC-KR
            # repertoire also includes U+327E, which CPython leaves unassigned.
            if char != '\u327e':
                cell = _double_cell(char, 'euc_kr')
                if cell:
                    return _KS, cell
            cell = _double_cell(char, 'gb2312')
            if cell:
                return _GB, cell
        return None

    def _encode(self, text, errors, mode, final, reset):
        if not isinstance(text, str):
            raise TypeError('expected str')
        out = bytearray()
        i = 0
        while i < len(text):
            char = text[i]
            if self.plane and char in _PAIR_START:
                if not final and i + 1 == len(text):
                    break
                if text[i:i+2] in _PAIR_CELLS:
                    char = text[i:i+2]
            mapping = self._mapping(char)
            if mapping is None:
                exc = UnicodeEncodeError(self.name, text, i, i+1, 'illegal multibyte sequence')
                replacement, i = _error(errors, exc)
                if isinstance(replacement, str):
                    replacement, _, mode = self._encode(replacement, 'strict', mode, True, False)
                elif not isinstance(replacement, bytes):
                    raise TypeError('encoding error handler must return str or bytes')
                out.extend(replacement)
                continue
            new_mode, cell = mapping
            if self.euc and new_mode != _ASCII:
                if new_mode == _KANA:
                    out.append(0x8e)
                elif new_mode in (_PLANE2, _0212):
                    out.append(0x8f)
                for byte in cell:
                    out.append(byte | 0x80)
            else:
                if new_mode != mode:
                    out.extend(self.escapes[new_mode])
                    mode = new_mode
                out.extend(cell)
            i += len(char)
        if reset and mode != _ASCII:
            out.extend(self.escapes[_ASCII])
            mode = _ASCII
        return bytes(out), i, mode

    def _plane1(self, row, col):
        if self.plane == _2000 and (row, col) in ADDED_2004:
            return None
        if self.euc and (row, col) == (0x22, 0x32):
            return '～'
        return (_lookup(JIS0208, row, col) or _lookup(JIS0213_EXTRA, row, col)
                or PAIRS.get((row, col)))

    def _euc_char(self, data, i):
        lead = data[i]
        if lead < 0x80:
            return chr(lead), 1
        size = 3 if lead == 0x8f else 2
        if i + size > len(data):
            return None, 0
        if lead == 0x8e:
            if 0xa1 <= data[i+1] <= 0xdf:
                return chr(data[i+1] + 0xfec0), 2
            return None, 1
        row, col = data[i+size-2] - 0x80, data[i+size-1] - 0x80
        if size == 2:
            if self.plane == _2000 and (row, col) in ADDED_2004:
                return None, 2
            char = self._plane1(row, col)
        elif self.plane == _2000 and (row, col) == (0x7d, 0x3b):
            char = '鬝'
        else:
            char = _lookup(JIS0213_PLANE2, row, col) or _lookup(JIS0212, row, col)
        return char, size if char else 1

    def _escape(self, data, i, state):
        if i + 1 == len(data):
            return None, 0, state
        if self.jp2 and data[i+1] == 0x4e:
            # SS2 invokes the G2 set for a single following byte.
            if i + 2 == len(data):
                return None, 0, state
            byte = data[i+2]
            mode = state >> 16 & 0xff
            if mode == _GREEK:
                # JP-2 predates the three additions in ISO 8859-7:2003.
                if byte in (0x24, 0x25, 0x2a):
                    return None, 3, state
                char = bytes((byte ^ 0x80,)).decode('iso8859_7', 'ignore') or None
            elif mode not in (_ASCII, _LATIN1):
                # CPython accepts ESC . J as a designation but cannot invoke it
                # through SS2. Report an internal error only once SS2 is complete.
                return None, -1, state
            elif byte >= 0x80:
                char = None
            else:
                char = chr(byte + 0x80 if mode == _LATIN1 else byte)
            return char, 3, state
        if data[i+1] not in b'$().&':
            # Preserve uninterpreted escape sequences up to their final byte.
            return '\x1b', 1, state | (2 << 32)
        j = i + 2
        while j < len(data) and not 0x40 <= data[j] <= 0x5a:
            j += 1
            if j - i >= 16:
                return None, 1, state
        if j == len(data):
            return None, 0, state
        prefix = data[i+1:j]
        length = j + 1 - i
        if prefix == b'&' and data[j] == 0x40:
            # The revision announcement for JIS X 0208:1990 expects another
            # escape. Its first byte cannot also terminate the designation.
            j += 2
            while j < len(data) and not 0x40 <= data[j] <= 0x5a:
                j += 1
                if j - i >= 16:
                    return None, 1, state
            if j >= len(data):
                return None, 0, state
            if data[i+3:j+1] == b'\x1b$B':
                return '', 6, state & ~0xff | _0208
            return None, j + 1 - i, state
        if self.jp2 and prefix == b'.' and data[j] in (_ASCII, _LATIN1, _GREEK, _ROMAN):
            return '', length, state & ~0xff0000 | (data[j] << 16)
        if prefix in (b'(', b')', b'$', b'$(', b'$)'):
            mode = data[j] | (0x80 if prefix.startswith(b'$') else 0)
            if mode in self.modes or (self.jp2 and mode in (_LATIN1, _GREEK)):
                shift = 8 if prefix.endswith(b')') else 0
                return '', length, state & ~(0xff << shift) | (mode << shift)
        return None, length, state

    def _stateful_char(self, data, i, state):
        lead = data[i]
        mode = state & 0xff
        if state >> 32:
            if 0x40 <= lead <= 0x5a:
                state &= 0xffffffff
            return chr(lead), 1, state
        if lead == 0x1b:
            return self._escape(data, i, state)
        if lead >= 0x80:
            return None, 1, state
        if lead < 0x20 or mode == _ASCII:
            return chr(lead), 1, state
        if mode not in self.modes:
            return None, 1, state
        if mode == _ROMAN:
            return {0x5c: '¥', 0x7e: '‾'}.get(lead, chr(lead)), 1, state
        if mode == _KANA:
            char = chr(lead + 0xff40) if 0x21 <= lead <= 0x5f else None
            return char, 1, state
        if i + 1 == len(data):
            return None, 0, state
        col = data[i+1]
        if mode == self.plane:
            char = self._plane1(lead, col)
        elif mode == _KS:
            char = None if (lead, col) == (0x22, 0x68) else _double_char(lead, col, 'euc_kr')
        elif mode == _GB:
            char = _double_char(lead, col, 'gb2312')
        else:
            table = JIS0208 if mode == _1978 else _TABLES[mode]
            char = _lookup(table, lead, col)
        return char, 2, state

    def _decode(self, data, errors, state, final, decoder=None):
        out = []
        i = 0
        while i < len(data):
            if self.euc:
                char, size = self._euc_char(data, i)
            else:
                char, size, state = self._stateful_char(data, i, state)
            if char is None:
                if not size and not final:
                    break
                if decoder is not None:
                    # Keep completed designations on error. Only a truncated
                    # final sequence retains the previous pending bytes.
                    decoder._state = state
                    if size:
                        decoder._pending = b''
                if size < 0:
                    raise RuntimeError('internal codec error')
                end = i + size if size else len(data)
                reason = 'illegal multibyte sequence' if size else 'incomplete multibyte sequence'
                char, i = _error(errors, UnicodeDecodeError(self.name, data, i, end, reason))
                if not isinstance(char, str):
                    raise TypeError('decoding error handler must return str')
            else:
                i += size
            out.append(char)
        return ''.join(out), i, state

    def encode(self, input, errors='strict'):
        return self._encode(input, _errors(errors), _ASCII, True, True)[:2]

    def decode(self, input, errors='strict'):
        return self._decode(_bytes(input), _errors(errors), self.initial_state, True)[:2]


class _Incremental:
    @property
    def errors(self):
        return self._errors

    @errors.setter
    def errors(self, errors):
        self._errors = _errors(errors)


class MultibyteIncrementalEncoder(_Incremental):
    _pending = ''
    _mode = _ASCII

    def encode(self, input, final=False):
        text = self._pending + input
        data, consumed, self._mode = self.codec._encode(text, self.errors, self._mode, final, final)
        self._pending = text[consumed:]
        return data

    def reset(self):
        self._pending = ''
        self._mode = _ASCII

    def _pack_mode(self):
        return b'' if self.codec.euc else bytes((self._mode, _ASCII))

    def _unpack_mode(self, value):
        mode = _ASCII if self.codec.euc else value
        if mode not in self.codec.modes or mode == _1978:
            raise UnicodeError('invalid JIS designation')
        return mode

    def getstate(self):
        pending = self._pending.encode('utf-8')
        return int.from_bytes(bytes((len(pending),)) + pending + self._pack_mode(), 'little')

    def setstate(self, state):
        raw = state.to_bytes(17, 'little')
        size = raw[0]
        if size > 8:
            raise UnicodeError('invalid pending buffer size')
        mode = self._unpack_mode(raw[size+1])
        self._pending = raw[1:size+1].decode('utf-8')
        self._mode = mode


class MultibyteIncrementalDecoder(_Incremental):
    def __init__(self, errors='strict'):
        super().__init__(errors)
        self.reset()

    def decode(self, input, final=False):
        data = self._pending + _bytes(input)
        text, consumed, state = self.codec._decode(data, self.errors, self._state, final, decoder=self)
        self.setstate((data[consumed:], state))
        return text

    def reset(self):
        self._pending = b''
        self._state = 0 if self.codec.euc else self.codec.initial_state

    def getstate(self):
        return self._pending, self._state

    def setstate(self, state):
        if not isinstance(state, tuple) or len(state) != 2:
            raise TypeError('invalid decoder state')
        data, mode = state
        if not isinstance(data, bytes) or not isinstance(mode, int):
            raise TypeError('invalid decoder state')
        if len(data) > 8:
            raise UnicodeDecodeError(self.codec.name, data, 0, len(data), 'pending buffer overflow')
        self._pending, self._state = data, mode


class MultibyteStreamReader:
    def __init__(self, stream, errors='strict'):
        super().__init__(stream, errors)
        self._state = self.codec.initial_state

    def decode(self, input, errors='strict'):
        text, consumed, self._state = self.codec._decode(input, errors, self._state, False)
        return text, consumed

    def read(self, size=-1, chars=-1, firstline=False):
        size = -1 if size is None else size
        text = super().read(size, chars, firstline)
        limit = chars if chars >= 0 else size
        if self.bytebuffer and (limit < 0 or len(text) < limit):
            tail, _, self._state = self.codec._decode(self.bytebuffer, self.errors, self._state, True)
            self.bytebuffer = b''
            text += tail
        return text

    def reset(self):
        self._state = self.codec.initial_state
        super().reset()


class MultibyteStreamWriter:
    _pending = ''
    _mode = _ASCII

    def encode(self, input, errors='strict'):
        text = self._pending + input
        data, consumed, self._mode = self.codec._encode(text, errors, self._mode, False, False)
        self._pending = text[consumed:]
        return data, len(input)

    def reset(self):
        # CPython only flushes a stream writer if a pair starter is buffered.
        if self._pending:
            data, _, self._mode = self.codec._encode(self._pending, self.errors, self._mode, True, True)
            self._pending = ''
            self.stream.write(data)


euc_jis_2004 = _JISCodec('euc_jis_2004', _2004)
euc_jisx0213 = _JISCodec('euc_jisx0213', _2000)
iso2022_jp_1 = _JISCodec('iso2022_jp_1')
iso2022_jp_2 = _JISCodec('iso2022_jp_2')
iso2022_jp_ext = _JISCodec('iso2022_jp_ext')
iso2022_jp_3 = _JISCodec('iso2022_jp_3', _2000)
iso2022_jp_2004 = _JISCodec('iso2022_jp_2004', _2004)
