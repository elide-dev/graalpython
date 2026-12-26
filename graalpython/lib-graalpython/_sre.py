# Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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

from mmap import mmap
from array import array


def _needs_parser(pattern):
    # TRegex does not report ambiguous set syntax, accepts non-ASCII byte group names,
    # and can represent repeats beyond MAXREPEAT. Only check candidates a second time.
    if isinstance(pattern, bytes):
        if type(pattern) is not bytes:
            pattern = bytes.__bytes__(pattern)
        if not pattern.isascii() and (b'(?P' in pattern or b'(?(' in pattern):
            return True
        if b'[' in pattern and (b'[[' in pattern or b'--' in pattern or b'&&' in pattern or
                                b'~~' in pattern or b'||' in pattern):
            return True
        brace, comma = b'{', b','
    elif isinstance(pattern, str):
        if type(pattern) is not str:
            pattern = str.__str__(pattern)
        if '[' in pattern and ('[[' in pattern or '--' in pattern or '&&' in pattern or
                               '~~' in pattern or '||' in pattern):
            return True
        brace, comma = '{', ','
    else:
        return False
    # MAXREPEAT is 2**32-1, so either bound needs at least ten decimal digits.
    if len(pattern) >= 12 and brace in pattern:
        for prefix in brace, comma:
            start = pattern.find(prefix)
            while 0 <= start <= len(pattern) - 11:
                if pattern[start + 1:start + 11].isdigit():
                    return True
                start = pattern.find(prefix, start + 1)
    return False


def _new_compile(p, flags=0):
    if isinstance(p, (str, bytes, bytearray, memoryview, array, mmap)):
        if _validate_pattern is not None and _needs_parser(p):
            _validate_pattern(p, flags)
        return Pattern(p, flags)
    else:
        return _sre_compile(p, flags)


def setup(sre_compiler, error_class, validate_pattern=None):
    # used to report regex syntax errors
    global error
    error = error_class

    global _validate_pattern
    _validate_pattern = validate_pattern

    global _sre_compile
    _sre_compile = sre_compiler

    return _new_compile

def compile(pattern, flags, code, groups, groupindex, indexgroup):
    import _cpython_sre
    return _cpython_sre.compile(pattern, flags, code, groups, groupindex, indexgroup)