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

class X():
    def foo(self):
        return self


def test_method():
    x = X()
    assert x.foo() is x


def test_unbound_method():
    x = X()
    assert X.foo(x) is x


def test_call_method():
    x = X()
    assert x.foo.__call__() is x


def test_call_unbound_method():
    x = X()
    assert X.foo.__call__(x) is x


def test_call_builtin_method():
    x = {1: 2}
    assert x.__getitem__.__call__(1) == 2


def test_call_builtin_unbound_method():
    x = {1: 2}
    assert dict.__getitem__.__call__(x, 1) == 2


def test_make_method():
    method_type = type(X().foo)

    class A():
        def __init__(self, *args):
            pass

        def __call__(self, x, y):
            assert isinstance(x, str)
            assert isinstance(self, A)
            return "A" + str(x) + str(y)

    method1 = method_type(A, A)
    method2 = method_type(A(), " is ")

    assert isinstance(method1(), A)
    assert method2(1) == "A is 1", method2(1)


def test_method_qualname_uses_wrapped_callable():
    import types

    def f():
        pass

    class A:
        def g(self):
            pass

        m = classmethod(f)

    assert A().g.__qualname__ == "test_method_qualname_uses_wrapped_callable.<locals>.A.g"
    assert types.MethodType(f, A).__qualname__ == "test_method_qualname_uses_wrapped_callable.<locals>.f"
    assert A.m.__qualname__ == "test_method_qualname_uses_wrapped_callable.<locals>.f"
    assert A.__dict__["m"].__qualname__ == "test_method_qualname_uses_wrapped_callable.<locals>.f"


def test_method_getattribute_does_not_swallow_method_descriptor_attribute_error():
    import types

    class Callable:
        def __init__(self):
            self.name_calls = 0

        def __call__(self, *args):
            pass

        def __getattribute__(self, name):
            if name == "__name__":
                calls = object.__getattribute__(self, "name_calls")
                object.__setattr__(self, "name_calls", calls + 1)
                if calls == 0:
                    raise AttributeError("first lookup failure")
                return "fallback-name"
            return object.__getattribute__(self, name)

    func = Callable()
    method = types.MethodType(func, object())
    try:
        method.__name__
    except AttributeError as e:
        assert str(e) == "first lookup failure"
    else:
        assert False, "AttributeError was not raised"
    assert func.name_calls == 1
    assert method.__class__ is types.MethodType
    assert method.__name__ == "fallback-name"


def test_bound_descriptor_and_closure_dispatch():
    import math
    import time
    import types

    mod = types.ModuleType("dispatch_mod")
    mod.f0 = lambda: "m0"
    mod.f1 = lambda a: ("m1", a)
    mod.f2 = lambda a, b: ("m2", a, b)
    mod.f3 = lambda a, b, c: ("m3", a, b, c)

    class Holder:
        def __init__(self, tag):
            self.tag = tag
            self.cb0 = self._m0
            self.cb1 = self._m1
            self.cb2 = self._m2

        def _m0(self, d=10, *, kw=20):
            return (self.tag, d, kw)

        def _m1(self, a):
            return (self.tag, a)

        def _m2(self, a, b):
            return (self.tag, a, b)

        @staticmethod
        def sm0():
            return "sm0"

        @staticmethod
        def sm2(a, b):
            return ("sm2", a, b)

        @classmethod
        def cm1(cls, a):
            return (cls, a)

    # Run enough iterations to cover both uncached (1..4) and quickened/cached (5+) tiers
    for i in range(12):
        assert mod.f0() == "m0"
        assert mod.f1(i) == ("m1", i)
        assert mod.f2(i, i + 1) == ("m2", i, i + 1)
        assert mod.f3(i, i + 1, i + 2) == ("m3", i, i + 1, i + 2)
        assert time.perf_counter_ns() > 0
        assert math.sqrt(9) == 3.0

        h = Holder(i)
        assert h._m0() == (i, 10, 20)
        assert h.cb0() == (i, 10, 20)
        assert h.cb1("x") == (i, "x")
        assert h.cb2("x", "y") == (i, "x", "y")
        assert h.sm0() == "sm0"
        assert h.sm2(1, 2) == ("sm2", 1, 2)
        assert h.cm1(7) == (Holder, 7)

        # Fresh closure & bound closure instances sharing one code object (> inline cache limit)
        def closure(x, y=i):
            return x + y

        def simple_closure(x):
            return x + 1

        assert closure(5) == 5 + i
        assert simple_closure(i) == i + 1
        bm = types.MethodType(lambda self_obj, x: (self_obj.tag, x), h)
        assert bm(99) == (i, 99)

    # MethodType bound to a module keeps Python positional count in TypeError diagnostics
    mod_method = types.MethodType(lambda m: m.__name__, mod)
    assert mod_method() == "dispatch_mod"
    try:
        mod_method("extra")
    except TypeError as exc:
        assert "takes 1 positional argument but 2 were given" in str(exc), str(exc)
    else:
        assert False, "expected TypeError"

