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

import _datetime  # noqa: F401 - required so disabling _datetime falls back to pure-Python zoneinfo
import collections
import importlib.util
import weakref
from datetime import tzinfo


def _load_py_zoneinfo_helpers():
    spec = importlib.util.find_spec("zoneinfo._zoneinfo")
    if spec is None or spec.loader is None:
        raise ImportError("cannot locate zoneinfo._zoneinfo")
    helper_mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(helper_mod)
    return helper_mod


_IMPL = _load_py_zoneinfo_helpers()
_PyZoneInfo = _IMPL.ZoneInfo

_STRONG_CACHE_SIZE = 8
_STRONG_CACHE = collections.OrderedDict()
_WEAK_CACHE = weakref.WeakValueDictionary()


class ZoneInfo(tzinfo):
    __module__ = "zoneinfo"

    def __init_subclass__(cls):
        cls._strong_cache = collections.OrderedDict()
        cls._weak_cache = weakref.WeakValueDictionary()

    def __new__(cls, key):
        if cls is ZoneInfo:
            instance = _WEAK_CACHE.get(key, None)
            if instance is None:
                new_instance = cls._new_instance(key)
                new_instance._from_cache = True
                instance = _WEAK_CACHE.setdefault(key, new_instance)
            strong_cache = _STRONG_CACHE
        else:
            instance = cls._weak_cache.get(key, None)
            if instance is None:
                new_instance = cls._new_instance(key)
                new_instance._from_cache = True
                instance = cls._weak_cache.setdefault(key, new_instance)
            strong_cache = cls._strong_cache

        if not isinstance(instance, cls):
            raise RuntimeError(
                f"Unexpected instance of {type(instance).__name__} in "
                f"{cls.__name__} weak cache for key {key!r}"
            )

        strong_cache[key] = strong_cache.pop(key, instance)
        if len(strong_cache) > _STRONG_CACHE_SIZE:
            try:
                strong_cache.popitem(last=False)
            except KeyError:
                pass

        return instance

    @classmethod
    def no_cache(cls, key):
        obj = cls._new_instance(key)
        obj._from_cache = False
        return obj

    @classmethod
    def _new_instance(cls, key):
        import zoneinfo._common as _common

        obj = super().__new__(cls)
        obj._key = key
        obj._file_path = obj._find_tzfile(key)

        if obj._file_path is not None:
            file_obj = open(obj._file_path, "rb")
        else:
            file_obj = _common.load_tzdata(key)

        with file_obj as f:
            obj._load_file(f)

        return obj

    @classmethod
    def from_file(cls, file_obj, /, key=None):
        obj = super().__new__(cls)
        obj._key = key
        obj._file_path = None
        obj._load_file(file_obj)
        obj._file_repr = repr(file_obj)
        obj.__reduce__ = obj._file_reduce
        return obj

    @classmethod
    def clear_cache(cls, *, only_keys=None):
        if cls is ZoneInfo:
            weak_cache = _WEAK_CACHE
            strong_cache = _STRONG_CACHE
        else:
            weak_cache = cls._weak_cache
            strong_cache = cls._strong_cache

        if only_keys is not None:
            for key in only_keys:
                weak_cache.pop(key, None)
                strong_cache.pop(key, None)
        else:
            weak_cache.clear()
            strong_cache.clear()

    @property
    def key(self):
        return self._key

    utcoffset = _PyZoneInfo.utcoffset
    dst = _PyZoneInfo.dst
    tzname = _PyZoneInfo.tzname
    fromutc = _PyZoneInfo.fromutc
    _find_trans = _PyZoneInfo._find_trans
    _get_local_timestamp = _PyZoneInfo._get_local_timestamp
    __str__ = _PyZoneInfo.__str__
    __repr__ = _PyZoneInfo.__repr__
    __reduce__ = _PyZoneInfo.__reduce__
    _file_reduce = _PyZoneInfo._file_reduce
    _utcoff_to_dstoff = staticmethod(_PyZoneInfo._utcoff_to_dstoff)
    _ts_to_local = staticmethod(_PyZoneInfo._ts_to_local)

    @classmethod
    def _unpickle(cls, key, from_cache, /):
        if from_cache:
            return cls(key)
        else:
            return cls.no_cache(key)

    def _find_tzfile(self, key):
        import zoneinfo._tzpath as _tzpath

        return _tzpath.find_tzfile(key)

    def _load_file(self, fobj):
        import zoneinfo._common as _common

        trans_idx, trans_utc, utcoff, isdst, abbr, tz_str = _common.load_data(fobj)
        dstoff = self._utcoff_to_dstoff(trans_idx, utcoff, isdst)
        trans_local = self._ts_to_local(trans_idx, trans_utc, utcoff)

        _ttinfo_list = [
            _IMPL._ttinfo(_IMPL._load_timedelta(utcoffset), _IMPL._load_timedelta(dstoffset), tzname)
            for utcoffset, dstoffset, tzname in zip(utcoff, dstoff, abbr)
        ]

        self._trans_utc = trans_utc
        self._trans_local = trans_local
        self._ttinfos = [_ttinfo_list[idx] for idx in trans_idx]

        for i in range(len(isdst)):
            if not isdst[i]:
                self._tti_before = _ttinfo_list[i]
                break
        else:
            self._tti_before = self._ttinfos[0] if self._ttinfos else None

        if tz_str is not None and tz_str != b"":
            if not tz_str.isascii():
                raise ValueError(f"Invalid TZ string: {tz_str!r}")
            try:
                self._tz_after = _IMPL._parse_tz_str(tz_str.decode("ascii"))
            except ValueError as e:
                raise ValueError(f"Invalid TZ string: {tz_str!r}") from e
        else:
            if not self._ttinfos and not _ttinfo_list:
                raise ValueError("No time zone information found.")
            self._tz_after = self._ttinfos[-1] if self._ttinfos else _ttinfo_list[-1]

        if len(_ttinfo_list) > 1 or not isinstance(self._tz_after, _IMPL._ttinfo):
            self._fixed_offset = False
        elif not _ttinfo_list:
            self._fixed_offset = True
        else:
            self._fixed_offset = _ttinfo_list[0] == self._tz_after
