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

from collections.abc import Mapping
import sys


def _get_proxy_type():
    def inner():
        return type(sys._getframe().f_locals)
    return inner()


def _make_frame():
    x = 1
    y = 2
    return sys._getframe()


def test_frame_locals_proxy_constructor():
    FrameLocalsProxy = _get_proxy_type()
    assert FrameLocalsProxy.__name__ == "FrameLocalsProxy"

    frame = _make_frame()
    proxy = FrameLocalsProxy(frame)
    assert proxy == {"x": 1, "y": 2}

    # Live frame acquired via sys._getframe() without prior f_locals access
    def live():
        a = 10
        p = FrameLocalsProxy(sys._getframe())
        assert p["a"] == 10
        p["a"] = 20
        return a

    assert live() == 20

    for bad_call in (
        lambda: FrameLocalsProxy(),
        lambda: FrameLocalsProxy(123),
        lambda: FrameLocalsProxy(frame, frame),
        lambda: FrameLocalsProxy(frame=frame),
    ):
        try:
            bad_call()
            assert False, "expected TypeError"
        except TypeError:
            pass


def test_frame_locals_proxy_pop():
    x = 1
    d = sys._getframe().f_locals

    for fn in (
        lambda: d.pop("non_exist"),
        lambda: d.pop(),
        lambda: d.pop("a", 1, 2),
    ):
        try:
            fn()
            assert False
        except (KeyError, TypeError):
            pass

    for fn in (
        lambda: d.pop("x"),
        lambda: d.pop("x", None),
    ):
        try:
            fn()
            assert False, "expected ValueError for fast local pop"
        except ValueError:
            pass

    d["extra1"] = 10
    d["extra2"] = 20
    assert d.pop("extra1") == 10
    assert "extra1" not in d
    assert d.pop("extra1", "fallback") == "fallback"
    assert d.pop("extra2", "fallback") == 20
    assert "extra2" not in d


def test_frame_locals_proxy_setdefault():
    def inner():
        x = 1
        d = sys._getframe().f_locals
        assert d.setdefault("x", 99) == 1
        assert x == 1
        assert d.setdefault("extra", 42) == 42
        assert d["extra"] == 42
        assert d.setdefault("extra", 100) == 42
        assert d.setdefault("none_default") is None
        assert d["none_default"] is None
        assert d.setdefault("unbound_local", 77) == 77
        assert unbound_local == 77
        return
        unbound_local = 0

    inner()


def test_frame_locals_proxy_update_and_self_update():
    def inner():
        x = 1
        d = sys._getframe().f_locals
        d.update({"x": 3, "z": 4})
        assert x == 3
        assert d["x"] == 3
        assert d["z"] == 4

        # Self-update must be safe across repeated calls
        d.update(d)
        d.update(d)
        d.update(d)
        assert d["x"] == 3
        assert d["z"] == 4

        other = _make_frame().f_locals
        d.update(other)
        assert d["x"] == 1
        assert d["y"] == 2

        if sys.implementation.name == "graalpy":
            d.update()
            d.update([("pair_k", 11)], kw_k=22)
            assert d["pair_k"] == 11
            assert d["kw_k"] == 22

        try:
            d.update([1, 2])
            assert False, "expected TypeError"
        except TypeError:
            pass

    inner()


def test_frame_locals_proxy_reversed():
    a = 1
    b = 2
    rev = None
    d = sys._getframe().f_locals
    d["extra"] = 3
    rev = reversed(d)
    assert isinstance(rev, list)
    assert rev == list(reversed(d.keys()))


def test_frame_locals_proxy_or_and_ior():
    x = 1
    y = 2
    d = sys._getframe().f_locals

    merged_right = d | {"z": 3}
    assert isinstance(merged_right, dict)
    assert merged_right["x"] == 1
    assert merged_right["z"] == 3
    assert "z" not in d

    merged_left = {"x": 99, "w": 4} | d
    assert isinstance(merged_left, dict)
    assert merged_left["x"] == 1
    assert merged_left["w"] == 4

    other = _make_frame().f_locals
    merged_proxies = d | other
    assert isinstance(merged_proxies, dict)
    assert merged_proxies["y"] == 2

    orig = d
    d |= {"z": 30, "y": 20}
    assert d is orig
    assert y == 20
    assert d["z"] == 30

    for bad in (
        lambda: d | [3],
        lambda: d | 3,
    ):
        try:
            bad()
            assert False, "expected TypeError"
        except TypeError:
            pass

    try:
        _ = [3] | d
        assert False, "expected TypeError or AttributeError"
    except (TypeError, AttributeError):
        pass

    try:
        d |= 3
        assert False, "expected TypeError"
    except TypeError:
        pass


def test_frame_locals_proxy_recursive_repr_and_unhashable():
    def empty_frame():
        return sys._getframe()

    d = empty_frame().f_locals
    assert repr(d) == "{}"
    d[1] = 2
    assert repr(d) == "{1: 2}"
    d2 = empty_frame().f_locals
    d2[1] = d2
    assert repr(d2) == "{1: {...}}"

    try:
        hash(d)
        assert False, "FrameLocalsProxy must be unhashable"
    except TypeError:
        pass


def test_frame_locals_proxy_unhashable_and_stringlike_keys():
    class UnhashableStr(str):
        __hash__ = None

    class UnhashableObj:
        __hash__ = None

    class StrSub(str):
        pass

    x = 1
    d = sys._getframe().f_locals
    for bad_key in (UnhashableStr("x"), UnhashableStr("missing"), UnhashableObj()):
        for op in (
            lambda: d[bad_key],
            lambda: d.__setitem__(bad_key, 2),
            lambda: d.__delitem__(bad_key),
            lambda: bad_key in d,
            lambda: d.get(bad_key),
            lambda: d.pop(bad_key, None),
            lambda: d.setdefault(bad_key, 1),
        ):
            try:
                op()
                assert False, "expected TypeError for unhashable key"
            except TypeError:
                pass

    d[StrSub("x")] = 55
    assert x == 55
    assert all(type(k) is str for k in d.keys())


def test_frame_locals_proxy_pattern_matching():
    x = 1
    d = sys._getframe().f_locals
    assert isinstance(d, Mapping)
    match d:
        case {"x": value}:
            matched = ("mapping", value)
        case _:
            matched = ("other", None)
    assert matched == ("mapping", 1)


def test_frame_trace_del_and_clear():
    def make_frames():
        def outer():
            a = [1, 2]

            def inner():
                b = a
                1 / 0

            return inner()

        try:
            outer()
        except ZeroDivisionError as exc:
            return exc.__traceback__.tb_next.tb_frame, exc.__traceback__.tb_next.tb_next.tb_frame

    outer_f, inner_f = make_frames()
    outer_f.f_trace_opcodes = True
    try:
        del outer_f.f_trace_opcodes
        assert False, "expected AttributeError"
    except AttributeError:
        pass
    assert outer_f.f_trace_opcodes is True

    try:
        del outer_f.f_trace_lines
        assert False, "expected TypeError"
    except TypeError:
        pass

    assert outer_f.f_locals != {}
    assert inner_f.f_locals != {}
    outer_f.clear()
    inner_f.clear()
    assert outer_f.f_locals == {}
    assert inner_f.f_locals == {}

    # Executing frame cannot be cleared
    try:
        sys._getframe().clear()
        assert False, "expected RuntimeError"
    except RuntimeError:
        pass

    # Suspended generator frame cannot be cleared
    def gen_fn():
        v = 1
        yield v

    g = gen_fn()
    next(g)
    try:
        g.gi_frame.clear()
        assert False, "expected RuntimeError"
    except RuntimeError:
        pass
