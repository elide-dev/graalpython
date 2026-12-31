# Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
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

import unittest
import weakref
from collections import OrderedDict


def test_allows_ref():
    o = OrderedDict()
    weakref.ref(o)


def test_popitem_uses_stored_hash():
    class Key:
        clear_on_hash = False

        def __hash__(self):
            if self.clear_on_hash:
                mapping.clear()
            return 42

    for last in (False, True):
        key = Key()
        entries = [(key, 1), ("other", 2)]
        mapping = OrderedDict(reversed(entries) if last else entries)
        key.clear_on_hash = True

        assert mapping.popitem(last=last) == (key, 1)
        assert list(mapping.items()) == [("other", 2)]


def test_popitem_missing_dict_entry():
    mapping = OrderedDict([("key", None)])
    dict.__delitem__(mapping, "key")

    with unittest.TestCase().assertRaises(KeyError) as raised:
        mapping.popitem()
    assert raised.exception.args == ("key",)


def test_mutation_during_iteration():
    tc = unittest.TestCase()

    class SubOD(OrderedDict):
        pass

    for cls in (OrderedDict, SubOD):
        od = cls.fromkeys("abcde")
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            for i, k in enumerate(od):
                od.move_to_end(k)
                assert i < 5
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            for _ in od:
                od["f"] = None
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            for _ in od:
                del od["c"]
        assert list(od) == list("bdeaf")

        # Updating existing values or no-op move_to_end must not raise
        od2 = cls([("a", 1), ("b", 2), ("c", 3)])
        for k in od2:
            od2[k] = od2[k] * 10
            od2.move_to_end("c", last=True)
            od2.move_to_end("a", last=False)
        assert list(od2.items()) == [("a", 10), ("b", 20), ("c", 30)]

        # clear() and pop() during iteration raise mutated error
        for mutator in (lambda d: d.clear(), lambda d: d.pop("b"), lambda d: d.popitem()):
            d = cls([("a", 1), ("b", 2), ("c", 3)])
            it = iter(d)
            assert next(it) == "a"
            mutator(d)
            with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
                next(it)

        # Direct dict size change without linked-list mutation raises changed-size error
        for dict_mutator in (
            lambda d: dict.__setitem__(d, "z", 9),
            lambda d: dict.__delitem__(d, "b"),
            lambda d: dict.clear(d),
        ):
            d = cls([("a", 1), ("b", 2), ("c", 3)])
            it = iter(d)
            assert next(it) == "a"
            dict_mutator(d)
            with tc.assertRaisesRegex(RuntimeError, "^OrderedDict changed size during iteration$"):
                next(it)

        # Iterator __reduce__ preserves original state check
        d = cls([("a", 1), ("b", 2), ("c", 3)])
        it = iter(d)
        assert next(it) == "a"
        d["x"] = 99
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            it.__reduce__()


def test_eq_mutation_issue119004():
    tc = unittest.TestCase()

    class SubOD(OrderedDict):
        pass

    for cls in (OrderedDict, SubOD):
        # 1. Change size by clear in second phase
        class KeyClear(_TriggerOnEq):
            def side_effect(self):
                d1.clear()

        d1 = cls(dict.fromkeys((0, KeyClear(), 4.2)))
        d2 = cls(dict.fromkeys((0, KeyClear(), 4.2)))
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            _ = d1 == d2
        assert KeyClear.count == 2
        assert dict(d1) == {}

        # 2. Change size by delete key in second phase
        class KeyDel(_TriggerOnEq):
            def side_effect(self):
                del d1[todel]

        todel = KeyDel()
        d1 = cls(dict.fromkeys((0, todel, 4.2)))
        d2 = cls(dict.fromkeys((0, KeyDel(), 4.2)))
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            _ = d1 == d2
        assert KeyDel.count == 2
        assert dict(d1) == dict.fromkeys((0, 4.2))

        # 3. Change linked list by clear + reinsert
        class KeyClearReinsert(_TriggerOnEq):
            def side_effect(self):
                d1.clear()
                d1["a"] = d1["b"] = "c"

        d1 = cls(dict.fromkeys((0, KeyClearReinsert(), 4.2)))
        d2 = cls(dict.fromkeys((0, KeyClearReinsert(), 4.2)))
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            _ = d1 == d2
        assert KeyClearReinsert.count == 2
        assert dict(d1) == {"a": "c", "b": "c"}

        # 4. Change linked list by delete + insert (same size)
        class KeyDelInsert(_TriggerOnEq):
            def side_effect(self):
                del d1[todel2]
                d1["a"] = "c"

        todel2 = KeyDelInsert()
        d1 = cls(dict.fromkeys((0, todel2, 4.2)))
        d2 = cls(dict.fromkeys((0, KeyDelInsert(), 4.2)))
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            _ = d1 == d2
        assert KeyDelInsert.count == 2
        assert dict(d1) == {0: None, "a": "c", 4.2: None}

        # 5. Side effect during dict.__eq__ phase (trigger = 0)
        class KeyInDictEq(_TriggerOnEq):
            trigger = 0

            def side_effect(self):
                del d1[todel3]

        todel3 = KeyInDictEq()
        d1 = cls(dict.fromkeys((0, todel3, 4.2)))
        d2 = cls(dict.fromkeys((0, KeyInDictEq(), 4.2)))
        assert d1 != d2
        assert KeyInDictEq.count == 2
        assert dict(d1) == dict.fromkeys((0, 4.2))


class _TriggerOnEq:
    count = 0
    trigger = 1

    def __eq__(self, other):
        if self.__class__.count == self.__class__.trigger:
            self.side_effect()
        self.__class__.count += 1
        return True

    def __hash__(self):
        return -1

    def side_effect(self):
        raise NotImplementedError


def test_copy_mutation_issue148660():
    tc = unittest.TestCase()

    class SubOD(OrderedDict):
        pass

    for cls in (OrderedDict, SubOD):
        armed = False
        calls = 0

        class Key:
            def __hash__(self):
                return 1

            def __eq__(self, other):
                nonlocal calls
                if armed:
                    calls += 1
                    if calls == 2:
                        od.clear()
                return self is other

        od = cls()
        od[Key()] = "v1"
        od[Key()] = "v2"
        armed = True
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            od.copy()

        class SubGetClear(cls):
            def __getitem__(self, key):
                od2.clear()
                return "v"

        od2 = SubGetClear([(1, "v1"), (2, "v2")])
        with tc.assertRaisesRegex(RuntimeError, "^OrderedDict mutated during iteration$"):
            od2.copy()

    class ZeroArgInitOD(OrderedDict):
        def __init__(self):
            pass

    z = ZeroArgInitOD()
    z["a"] = 1
    z["b"] = 2
    zc = z.copy()
    assert isinstance(zc, ZeroArgInitOD)
    assert list(zc.items()) == [("a", 1), ("b", 2)]


def test_dict_clear_and_unstable_hash_and_subclass_pop():
    tc = unittest.TestCase()

    class SubOD(OrderedDict):
        pass

    # test_dict_clear
    for cls in (OrderedDict, SubOD):
        od = cls([("spam", 1), ("ham", 2)])
        dict.clear(od)
        assert repr(od) == f"{cls.__name__}()"

    # test_issue24347: unstable key __hash__ raises KeyError on values, items, repr, copy
    for cls in (OrderedDict, SubOD):
        counter = 0

        class UnstableKey:
            def __hash__(self):
                nonlocal counter
                counter += 1
                return counter

        od = cls()
        for i in range(10):
            od[UnstableKey()] = i

        with tc.assertRaises(KeyError):
            list(od.values())
        with tc.assertRaises(KeyError):
            list(od.items())
        with tc.assertRaises(KeyError):
            repr(od)
        with tc.assertRaises(KeyError):
            od.copy()

    # CSimpleLRUCacheTests.test_pop: OrderedDict.pop bypasses overridden __getitem__/__delitem__/__contains__
    class TrackedOD(OrderedDict):
        def __init__(self):
            super().__init__()
            self.counts = {"get": 0, "set": 0, "del": 0, "contains": 0}

        def __contains__(self, key):
            self.counts["contains"] += 1
            return super().__contains__(key)

        def __getitem__(self, key):
            self.counts["get"] += 1
            return super().__getitem__(key)

        def __setitem__(self, key, value):
            self.counts["set"] += 1
            super().__setitem__(key, value)

        def __delitem__(self, key):
            self.counts["del"] += 1
            super().__delitem__(key)

    c = TrackedOD()
    for i in range(1, 4):
        c[i] = i * 10
    assert c.counts == {"get": 0, "set": 3, "del": 0, "contains": 0}
    assert c.pop(2) == 20
    assert c.counts == {"get": 0, "set": 3, "del": 0, "contains": 0}
    assert c.pop(4, 0) == 0
    assert c.pop(4, default=99) == 99
    assert c.counts == {"get": 0, "set": 3, "del": 0, "contains": 0}
    with tc.assertRaises(KeyError):
        c.pop(4)
    assert c.counts == {"get": 0, "set": 3, "del": 0, "contains": 0}
    assert list(c.items()) == [(1, 10), (3, 30)]

    with tc.assertRaises(TypeError):
        OrderedDict().pop([], 42)

