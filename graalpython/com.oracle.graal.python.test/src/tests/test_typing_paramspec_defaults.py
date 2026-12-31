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

import collections.abc
import gc
import textwrap
import unittest
import weakref
from types import GenericAlias
from typing import (
    Annotated,
    Any,
    Callable,
    Generic,
    List,
    NoDefault,
    ParamSpec,
    Tuple,
    TypeVar,
    TypeVarTuple,
    Union,
    Unpack,
)


def run_code(code: str) -> dict:
    ns = {}
    exec(textwrap.dedent(code), ns, ns)
    return ns


class TestTypingDefaultsAndSpecialization(unittest.TestCase):
    def test_typevar_prepare_subst_and_empty_tuple_default_identity(self):
        T = TypeVar("T", default=())
        self.assertIs(T.__default__, ())
        self.assertTrue(T.has_default())

        T_req = TypeVar("T_req")
        self.assertIs(T_req.__default__, NoDefault)
        self.assertFalse(T_req.has_default())
        U_def = TypeVar("U_def", default=float)

        class A(Generic[T_req, U_def]):
            pass

        self.assertEqual(T_req.__typing_prepare_subst__(A, (int,)), (int,))
        self.assertEqual(U_def.__typing_prepare_subst__(A, (int,)), (int, float))
        self.assertEqual(U_def.__typing_prepare_subst__(A, (int, str)), (int, str))
        with self.assertRaisesRegex(TypeError, r"Too few arguments for .+; actual 0, expected at least 1"):
            T_req.__typing_prepare_subst__(A, ())
        with self.assertRaisesRegex(TypeError, r"Too few arguments for .+; actual 0, expected at least 2"):
            U_def.__typing_prepare_subst__(A, ())

        # Builtin types.GenericAlias substitution with TypeVar default
        alias = dict[T_req, U_def]
        self.assertEqual(alias[int], dict[int, float])
        self.assertEqual(alias[int, str], dict[int, str])

    def test_typevar_and_typevartuple_specialization(self):
        T = TypeVar("T")
        U = TypeVar("U", default=float)
        Ts = TypeVarTuple("Ts", default=Unpack[Tuple[str, int]])

        class A(Generic[T, U, Unpack[Ts]]):
            pass

        self.assertEqual(A[int].__args__, (int, float, str, int))
        self.assertEqual(A[int, str].__args__, (int, str, str, int))
        self.assertEqual(A[int, str, range].__args__, (int, str, range))
        self.assertEqual(A[int, str, *tuple[int, ...]].__args__, (int, str, *tuple[int, ...]))

    def test_typevar_and_paramspec_specializations(self):
        T = TypeVar("T")
        U = TypeVar("U", default=float)
        P = ParamSpec("P", default=[str, int])

        class A(Generic[T, U, P]):
            pass

        self.assertEqual(A[float].__args__, (float, float, (str, int)))
        self.assertEqual(A[float, int].__args__, (float, int, (str, int)))
        self.assertEqual(A[float, int, [range]].__args__, (float, int, (range,)))

        class B(Generic[T, P, U]):
            pass

        self.assertEqual(B[float].__args__, (float, (str, int), float))
        self.assertEqual(B[float, [range]].__args__, (float, (range,), float))
        self.assertEqual(B[float, [range], int].__args__, (float, (range,), int))

        P_ellipsis = ParamSpec("P_ellipsis", default=...)

        class C(Generic[T, P_ellipsis, U]):
            pass

        self.assertEqual(C[float].__args__, (float, ..., float))
        self.assertEqual(C[float, [range]].__args__, (float, (range,), float))
        self.assertEqual(C[float, [range], int].__args__, (float, (range,), int))


class TestParamSpecBoundsAndWeakrefs(unittest.TestCase):
    def test_paramspec_bound(self):
        P = ParamSpec("P", bound=[int, str])
        self.assertEqual(P.__bound__, [int, str])
        P2 = ParamSpec("P2", bound=(int, str))
        self.assertEqual(P2.__bound__, (int, str))
        obj = object()
        P3 = ParamSpec("P3", bound=obj)
        self.assertIs(P3.__bound__, obj)
        P4 = ParamSpec("P4")
        self.assertIs(P4.__bound__, None)
        P5 = ParamSpec("P5", bound=None)
        self.assertIs(P5.__bound__, None)

    def test_paramspec_args_kwargs_weakrefs(self):
        P = ParamSpec("P")
        for attr_name in ("args", "kwargs"):
            callback_fired = []
            attr = getattr(P, attr_name)
            ref = weakref.ref(attr, lambda _: callback_fired.append(True))
            del attr
            for _ in range(3):
                gc.collect()
                if callback_fired:
                    break
            self.assertEqual(callback_fired, [True])
            self.assertIsNone(ref())


class TestGenericAliasAndNotIterableEdgeCases(unittest.TestCase):
    def test_evil_repr_list_mutation(self):
        lst = []

        class X:
            def __repr__(self):
                lst.clear()
                return "x"

        lst += [X(), 1]
        ga = GenericAlias(int, lst)
        with self.assertRaises(IndexError):
            repr(ga)

        class SubList(list):
            pass

        ga_sub = GenericAlias(int, (SubList([int, str]),))
        self.assertEqual(repr(ga_sub), "int[[<class 'int'>, <class 'str'>]]")

    def test_cannot_iterate_special_typing_forms_or_iter_none(self):
        T = TypeVar("T")
        uniterable = (
            Any,
            Union,
            Union[str, int],
            Union[str, T],
            List,
            Tuple,
            Callable,
            Callable[..., T],
            Callable[[T], str],
            Annotated,
            Annotated[T, ""],
        )
        for tp in uniterable:
            self.assertNotIsInstance(tp, collections.abc.Iterable)
            with self.assertRaisesRegex(TypeError, "object is not iterable"):
                iter(tp)
            with self.assertRaisesRegex(TypeError, "object is not iterable"):
                list(tp)

        class CustomNotIterable:
            __iter__ = None

            def __getitem__(self, idx):
                return idx

        obj = CustomNotIterable()
        self.assertNotIsInstance(obj, collections.abc.Iterable)
        with self.assertRaisesRegex(TypeError, "'CustomNotIterable' object is not iterable"):
            iter(obj)


class TestPep696TypeParamSyntaxDefaultsAndMangling(unittest.TestCase):
    def test_defaults_on_func_class_and_type_alias(self):
        ns = run_code("""
            def func[T=int, **U=float, *V=None]():
                pass

            class C[T=int, **U=float, *V=None]:
                pass

            type Alias[T = int, **U = float, *V = None] = int
        """)
        for key in ("func", "C", "Alias"):
            T, U, V = ns[key].__type_params__
            self.assertIs(T.__default__, int)
            self.assertIs(U.__default__, float)
            self.assertIs(V.__default__, None)
            self.assertTrue(T.has_default())
            self.assertTrue(U.has_default())
            self.assertTrue(V.has_default())

    def test_starred_typevartuple_and_lazy_evaluation(self):
        ns = run_code("""
            default = tuple[int, str]
            type Alias[*Ts = *default] = Ts
            type Lazy[T = Undefined, *U = Undefined, **V = Undefined] = int
            type SelfRef[T = [T for T in [T]]] = T
        """)
        (Ts,) = ns["Alias"].__type_params__
        self.assertEqual(Ts.__default__, next(iter(ns["default"])))

        T, U, V = ns["Lazy"].__type_params__
        for param in (T, U, V):
            with self.assertRaises(NameError):
                _ = param.__default__
        ns["Undefined"] = "ok"
        for param in (T, U, V):
            self.assertEqual(param.__default__, "ok")
        ns["Undefined"] = "changed"
        for param in (T, U, V):
            self.assertEqual(param.__default__, "ok")

        (T_self,) = ns["SelfRef"].__type_params__
        self.assertEqual(T_self.__default__, [T_self])

    def test_nondefault_after_default_syntax_error(self):
        for snippet in (
            "def func[T=int, U](): pass",
            "class C[T=int, U]: pass",
            "type A[T=int, U] = int",
            "def func[T=int, *Ts](): pass",
            "def func[T=int, **P](): pass",
        ):
            with self.assertRaisesRegex(SyntaxError, "non-default type parameter .* follows default type parameter"):
                compile(snippet, "<test>", "exec")

    def test_no_mangling_in_nested_scopes_in_bases(self):
        ns = run_code("""
            def make_base(arg):
                class Base:
                    __arg__ = staticmethod(arg) if callable(arg) else arg
                return Base

            class __X:
                pass

            class Y[T: __X](
                make_base(lambda: __X),
                make_base(lambda: (lambda: __X)),
                make_base([__X for _ in (1,)]),
                make_base(__X for _ in (1,)),
            ):
                pass
        """)
        Y = ns["Y"]
        (T,) = Y.__type_params__
        self.assertIs(T.__bound__, ns["__X"])
        self.assertIs(Y.__bases__[0].__arg__(), ns["__X"])
        self.assertIs(Y.__bases__[1].__arg__()(), ns["__X"])
        self.assertEqual(Y.__bases__[2].__arg__, [ns["__X"]])
        self.assertEqual(list(Y.__bases__[3].__arg__), [ns["__X"]])


if __name__ == "__main__":
    unittest.main()
