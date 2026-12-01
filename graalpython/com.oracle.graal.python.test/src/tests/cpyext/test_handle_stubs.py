# Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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


# Native stubs of managed objects as C sees them: lifetime of borrowed pointers, identity, cycles
# held from C, cell reuse and a thread in C without the GIL, each across collections of the Java
# heap that the tests force and check (they are skipped where the counts are not available).

import gc
import sys
import threading
import time
import unittest
import weakref

from . import compile_module_from_string, GRAALPYTHON

if GRAALPYTHON:
    import __graalpython__


def _gc_counts():
    if GRAALPYTHON and hasattr(__graalpython__, "java_gc_counts"):
        return __graalpython__.java_gc_counts()
    return None


def _young_collection():
    """Allocates until an incremental collection of the Java heap happened (GraalPy)."""
    before = _gc_counts()
    if before is None:
        gc.collect()
        return
    for _ in range(200):
        junk = [[i] for i in range(100_000)]
        del junk
        if _gc_counts()[0] > before[0]:
            return
    raise AssertionError("no young collection happened")


def _full_collection():
    before = _gc_counts()
    gc.collect()
    if before is not None:
        assert _gc_counts()[1] > before[1], "no complete collection happened"


def _collect_both(rounds=2):
    for _ in range(rounds):
        _young_collection()
        _full_collection()


def _handle_stub_id(o):
    """The id of o's stub for is_strong_handle_table_ref, and whether it is a handle stub (GraalPy)."""
    MODULE.address(o)
    hid = __graalpython__.get_handle_table_id(o)
    # a handle stub's id is its address, above every index of the handle table
    return hid, hid > 0x7fffffff


def _uses_handle_stubs():
    """GraalPy gives managed objects handle stubs (native image), not stubs of the handle table."""
    return GRAALPYTHON and hasattr(__graalpython__, "get_handle_table_id") and _handle_stub_id(Item("probe"))[1]


def _skip_unless_cycles_collected(test):
    if GRAALPYTHON and not _uses_handle_stubs():
        test.skipTest("with stubs of the handle table the C collector keeps an instance -> C object -> instance cycle alive")


MODULE = compile_module_from_string(
    r"""
    #define PY_SSIZE_T_CLEAN
    #include <Python.h>
    #include <stdatomic.h>
    #include <stdint.h>

    static PyObject *borrowed = NULL;
    static PyTypeObject *borrowed_type = NULL;

    /* keeps a borrowed pointer to lst[0] */
    static PyObject* borrow_first(PyObject *self, PyObject *lst) {
        borrowed = PyList_GetItem(lst, 0);
        if (borrowed == NULL) {
            return NULL;
        }
        borrowed_type = Py_TYPE(borrowed);
        Py_RETURN_NONE;
    }

    /* the borrowed pointer is still lst[0], has its type and resolves to the object */
    static PyObject* check_borrowed(PyObject *self, PyObject *lst) {
        PyObject *now = PyList_GetItem(lst, 0);
        if (now == NULL) {
            return NULL;
        }
        if (now != borrowed) {
            PyErr_SetString(PyExc_AssertionError, "the borrowed pointer changed");
            return NULL;
        }
        if (Py_TYPE(borrowed) != borrowed_type) {
            PyErr_SetString(PyExc_AssertionError, "the type of the borrowed pointer changed");
            return NULL;
        }
        return PyObject_Repr(borrowed);
    }

    static PyObject* address(PyObject *self, PyObject *o) {
        return PyLong_FromVoidPtr(o);
    }

    static PyObject* take_and_give_back(PyObject *self, PyObject *o) {
        /* an owned reference that goes back to Java as the result */
        Py_INCREF(o);
        return o;
    }

    /* an owned reference held only by C */
    static PyObject *held = NULL;
    static PyObject* hold(PyObject *self, PyObject *o) {
        Py_XSETREF(held, Py_NewRef(o));
        Py_RETURN_NONE;
    }
    /* the result of calling c (a new reference handed over by Java) becomes the owned reference */
    static PyObject* hold_result(PyObject *self, PyObject *c) {
        PyObject *r = PyObject_CallNoArgs(c);
        if (r == NULL) {
            return NULL;
        }
        Py_XSETREF(held, r);
        Py_RETURN_NONE;
    }
    static PyObject* held_repr(PyObject *self, PyObject *unused) {
        if (held == NULL) {
            Py_RETURN_NONE;
        }
        return PyObject_Repr(held);
    }
    static PyObject* held_address(PyObject *self, PyObject *unused) {
        return PyLong_FromVoidPtr(held);
    }
    static PyObject* release(PyObject *self, PyObject *unused) {
        Py_CLEAR(held);
        Py_RETURN_NONE;
    }

    /* A GC type that holds one counted reference; checks at clear time that the referent's cell
       still belongs to the referent (its type did not change). */
    typedef struct { PyObject_HEAD PyObject *ref; PyTypeObject *ref_type; } Holder;
    static long holder_bad = 0;
    static long holder_cleared = 0;
    static void holder_check(Holder *self) {
        if (self->ref != NULL) {
            holder_cleared++;
            if (Py_TYPE(self->ref) != self->ref_type) {
                holder_bad++;
            }
        }
    }
    static int holder_traverse(Holder *self, visitproc visit, void *arg) { Py_VISIT(self->ref); return 0; }
    static int holder_clear(Holder *self) { holder_check(self); Py_CLEAR(self->ref); return 0; }
    static void holder_dealloc(Holder *self) {
        PyObject_GC_UnTrack(self);
        holder_clear(self);
        Py_TYPE(self)->tp_free((PyObject *) self);
    }
    static PyObject* holder_set(Holder *self, PyObject *o) {
        Py_XSETREF(self->ref, Py_NewRef(o));
        self->ref_type = Py_TYPE(o);
        Py_RETURN_NONE;
    }
    /* a borrowed pointer (from this holder) becomes an owned reference held only by C */
    static PyObject* holder_give_to_held(Holder *self, PyObject *unused) {
        if (self->ref == NULL) {
            Py_RETURN_NONE;
        }
        PyObject *b = self->ref;
        Py_INCREF(b);
        Py_XSETREF(held, b);
        Py_RETURN_NONE;
    }
    static PyMethodDef holder_methods[] = {
        {"set", (PyCFunction) holder_set, METH_O, NULL},
        {"give_to_held", (PyCFunction) holder_give_to_held, METH_NOARGS, NULL},
        {NULL, NULL, 0, NULL}
    };
    static PyTypeObject HolderType = {
        PyVarObject_HEAD_INIT(NULL, 0)
        .tp_name = "test_handle_stubs.Holder",
        .tp_basicsize = sizeof(Holder),
        .tp_flags = Py_TPFLAGS_DEFAULT | Py_TPFLAGS_HAVE_GC,
        .tp_new = PyType_GenericNew,
        .tp_traverse = (traverseproc) holder_traverse,
        .tp_clear = (inquiry) holder_clear,
        .tp_dealloc = (destructor) holder_dealloc,
        .tp_methods = holder_methods,
    };
    static PyObject* holder_stats(PyObject *self, PyObject *unused) {
        return Py_BuildValue("ll", holder_cleared, holder_bad);
    }
    /* no tuple: creating one could process the reference queue */
    static PyObject* holder_cleared_count(PyObject *self, PyObject *unused) {
        return PyLong_FromLong(holder_cleared);
    }

    /* A pointer kept without a counted reference; the functions below read its stub without
       resolving the object and take no arguments (converting one could allocate a stub, which
       processes the reference queue and drains dead stubs first). */
    static PyObject *watched = NULL;
    static PyObject* watch(PyObject *self, PyObject *o) {
        watched = o;
        Py_RETURN_NONE;
    }
    static PyObject* is_watched(PyObject *self, PyObject *o) {
        return PyBool_FromLong(o == watched);
    }
    static PyObject* watched_refcnt(PyObject *self, PyObject *unused) {
        return PyLong_FromSsize_t(Py_REFCNT(watched));
    }
    static PyObject* watched_type(PyObject *self, PyObject *unused) {
        PyTypeObject *t = Py_TYPE(watched);
        if (t == NULL) {
            Py_RETURN_NONE;
        }
        return Py_NewRef((PyObject *) t);
    }
    /* how often PyUnstable_GC_VisitObjects hands the watched pointer to its callback */
    static int count_visits(PyObject *op, void *arg) {
        if (op == watched) {
            (*(long *) arg)++;
        }
        return 1;
    }
    static PyObject* watched_visits(PyObject *self, PyObject *unused) {
        long n = 0;
        PyUnstable_GC_VisitObjects(count_visits, &n);
        return PyLong_FromLong(n);
    }
    static PyObject* touch(PyObject *self, PyObject *o) {
        Py_RETURN_NONE;
    }

    /* A thread that holds an owned reference while it runs C code without the GIL. */
    static atomic_int wait_started = 0;
    static atomic_int wait_stop = 0;
    static PyObject* hold_without_gil(PyObject *self, PyObject *lst) {
        PyObject *o = PyList_GetItem(lst, 0);
        if (o == NULL) {
            return NULL;
        }
        Py_INCREF(o);
        /* the list no longer holds it: only this reference keeps it alive */
        Py_INCREF(Py_None);
        if (PyList_SetItem(lst, 0, Py_None) < 0) {
            Py_DECREF(o);
            return NULL;
        }
        PyTypeObject *t = Py_TYPE(o);
        long changed = 0;
        Py_BEGIN_ALLOW_THREADS
        atomic_store(&wait_started, 1);
        while (!atomic_load(&wait_stop)) {
            /* reads that need no GIL: the pointer's type must stay */
            if (Py_TYPE(o) != t) {
                changed++;
            }
        }
        Py_END_ALLOW_THREADS
        PyObject *r = PyObject_Repr(o);
        Py_DECREF(o);
        if (r == NULL) {
            return NULL;
        }
        return Py_BuildValue("Nl", r, changed);
    }
    static PyObject* wait_is_started(PyObject *self, PyObject *unused) {
        return PyBool_FromLong(atomic_load(&wait_started));
    }
    static PyObject* wait_finish(PyObject *self, PyObject *unused) {
        atomic_store(&wait_stop, 1);
        Py_RETURN_NONE;
    }

    /* The word at offset 16 of a stub (see HandleStubs.java): negative for a handle stub, exactly
       INT64_MIN once its object died. */
    static int64_t handle_word(PyObject *o) {
        uint64_t bits = (uint64_t)(uintptr_t)o;
        if ((bits >> 61) != 4) {
            return 0;
        }
        return ((const int64_t *)(uintptr_t)(bits & ~((uint64_t)1 << 63)))[2];
    }

    /* Ownership moves between the two objects of each pair (each holds the other in Java) in C,
       with the GIL held: C always owns one of them. */
    static PyObject **pair_a = NULL;
    static PyObject **pair_b = NULL;
    static char *pair_holds_b = NULL;
    static Py_ssize_t pair_n = 0;
    static PyObject* pairs_setup(PyObject *self, PyObject *args) {
        PyObject *la, *lb;
        if (!PyArg_ParseTuple(args, "OO", &la, &lb)) {
            return NULL;
        }
        Py_ssize_t n = PyList_Size(la);
        pair_a = calloc(n, sizeof(PyObject *));
        pair_b = calloc(n, sizeof(PyObject *));
        pair_holds_b = calloc(n, 1);
        /* all a's get their stubs before all b's: a collection reads them far apart */
        for (Py_ssize_t i = 0; i < n; i++) {
            pair_a[i] = PyList_GetItem(la, i);
        }
        for (Py_ssize_t i = 0; i < n; i++) {
            pair_b[i] = PyList_GetItem(lb, i);
            /* the first counted reference leaves the untracked state (out of line); later ones are inline */
            Py_INCREF(pair_b[i]);
            Py_DECREF(pair_b[i]);
            Py_INCREF(pair_a[i]);
        }
        pair_n = n;
        Py_RETURN_NONE;
    }
    /* Shared with __graalpython__.java_collect_without_gil on another thread: the state of the
       loop in pairs_swap (0 before, 1 while it runs, 2 after), the number of collections that
       thread completed while the state was 1, and whether it runs without the GIL. */
    static struct { atomic_llong state; atomic_llong inside; atomic_llong ready; } swap_markers;
    static PyObject* swap_markers_address(PyObject *self, PyObject *unused) {
        atomic_store(&swap_markers.state, 0);
        atomic_store(&swap_markers.inside, 0);
        atomic_store(&swap_markers.ready, 0);
        return PyLong_FromVoidPtr(&swap_markers);
    }
    static PyObject* swap_collector_ready(PyObject *self, PyObject *unused) {
        return PyBool_FromLong(atomic_load(&swap_markers.ready) != 0);
    }
    /* Moves ownership a -> b -> a ... for each pair, without calling Python, until the other
       thread completed 'collections' collections during the loop, an owned object was found dead,
       or 'max_seconds' passed. Returns (dead, sweeps, collections during the loop). */
    static PyObject* pairs_swap(PyObject *self, PyObject *args) {
        long collections;
        double max_seconds;
        if (!PyArg_ParseTuple(args, "ld", &collections, &max_seconds)) {
            return NULL;
        }
        PyTime_t t0, t;
        if (PyTime_MonotonicRaw(&t0) < 0) {
            PyErr_SetString(PyExc_OSError, "no monotonic clock");
            return NULL;
        }
        long dead = 0;
        long sweeps = 0;
        int clock_failed = 0;
        atomic_store(&swap_markers.state, 1);
        do {
            for (Py_ssize_t i = 0; i < pair_n; i++) {
                PyObject *from = pair_holds_b[i] ? pair_b[i] : pair_a[i];
                PyObject *to = pair_holds_b[i] ? pair_a[i] : pair_b[i];
                if (handle_word(from) == INT64_MIN || handle_word(to) == INT64_MIN) {
                    dead++;
                    continue;
                }
                Py_INCREF(to);
                Py_DECREF(from);
                pair_holds_b[i] = !pair_holds_b[i];
            }
            sweeps++;
            if (PyTime_MonotonicRaw(&t) < 0) {
                clock_failed = 1;
                break;
            }
        } while (dead == 0 && atomic_load(&swap_markers.inside) < collections && PyTime_AsSecondsDouble(t - t0) < max_seconds);
        atomic_store(&swap_markers.state, 2);
        if (clock_failed) {
            PyErr_SetString(PyExc_OSError, "no monotonic clock");
            return NULL;
        }
        return Py_BuildValue("lll", dead, sweeps, (long) atomic_load(&swap_markers.inside));
    }
    /* After the loop and the other thread's last collection: the number of pairs whose owned
       object or its partner is dead. */
    static PyObject* pairs_dead(PyObject *self, PyObject *unused) {
        long dead = 0;
        for (Py_ssize_t i = 0; i < pair_n; i++) {
            if (handle_word(pair_a[i]) == INT64_MIN || handle_word(pair_b[i]) == INT64_MIN) {
                dead++;
            }
        }
        return PyLong_FromLong(dead);
    }
    static PyObject* pairs_release(PyObject *self, PyObject *unused) {
        for (Py_ssize_t i = 0; i < pair_n; i++) {
            Py_DECREF(pair_holds_b[i] ? pair_b[i] : pair_a[i]);
        }
        free(pair_a);
        free(pair_b);
        free(pair_holds_b);
        pair_n = 0;
        Py_RETURN_NONE;
    }

    /* Count changes through each way C has: inline, exported, Py_SET_REFCNT. */
    static PyObject* refcnt_parity(PyObject *self, PyObject *o) {
        Py_ssize_t r0 = Py_REFCNT(o);
        Py_ssize_t d[6];
        Py_INCREF(o);
        d[0] = Py_REFCNT(o) - r0;
        _Py_IncRef(o);
        d[1] = Py_REFCNT(o) - r0;
        _Py_DecRef(o);
        d[2] = Py_REFCNT(o) - r0;
        Py_DECREF(o);
        d[3] = Py_REFCNT(o) - r0;
        Py_SET_REFCNT(o, r0 + 1);
        d[4] = Py_REFCNT(o) - r0;
        Py_SET_REFCNT(o, r0);
        d[5] = Py_REFCNT(o) - r0;
        return Py_BuildValue("nnnnnn", d[0], d[1], d[2], d[3], d[4], d[5]);
    }
    /* FLAG_WEAK of a handle stub (see HandleStubs.java: the flags word at offset 40) */
    static int is_weak_handle_stub(PyObject *o) {
        if (handle_word(o) >= 0) {
            return 0;
        }
        return (((const uint64_t *)(uintptr_t)((uint64_t)(uintptr_t)o & ~((uint64_t)1 << 63)))[5] & 1) != 0;
    }
    /* One counted reference to a weak handle stub (checked right before), taken by 'how' (0
       inline, 1 exported, 2 Py_SET_REFCNT) and kept in 'held'. The object arrives as a borrowed
       argument (METH_O), so nothing has taken a counted reference before. */
    static PyObject* hold_by(PyObject *o, int how) {
        if (!is_weak_handle_stub(o)) {
            PyErr_SetString(PyExc_AssertionError, "not a weak handle stub before the operation");
            return NULL;
        }
        if (how == 0) {
            Py_INCREF(o);
        } else if (how == 1) {
            _Py_IncRef(o);
        } else {
            Py_SET_REFCNT(o, Py_REFCNT(o) + 1);
        }
        Py_XSETREF(held, o);
        Py_RETURN_NONE;
    }
    static PyObject* hold_by_inline(PyObject *self, PyObject *o) {
        return hold_by(o, 0);
    }
    static PyObject* hold_by_exported(PyObject *self, PyObject *o) {
        return hold_by(o, 1);
    }
    static PyObject* hold_by_set_refcnt(PyObject *self, PyObject *o) {
        return hold_by(o, 2);
    }
    /* Another pointer kept without a counted reference: a weak handle stub that C never takes. */
    static PyObject *control = NULL;
    static PyObject* watch_control(PyObject *self, PyObject *o) {
        control = o;
        Py_RETURN_NONE;
    }
    /* Takes a counted reference to the watched pointer, a weak handle stub (checked right before),
       and keeps it in 'held'. Returns (state, control dead before, control dead after): state 0 if
       its object had died before, 1 if it died during the increment, 2 if it lives. The control's
       object dies during the increment only if a precise complete collection ran there. */
    static PyObject* hold_watched(PyObject *self, PyObject *unused) {
        int control_before = handle_word(control) == INT64_MIN;
        if (handle_word(watched) == INT64_MIN) {
            return Py_BuildValue("iii", 0, control_before, control_before);
        }
        if (!is_weak_handle_stub(watched)) {
            PyErr_SetString(PyExc_AssertionError, "not a weak handle stub before the increment");
            return NULL;
        }
        Py_INCREF(watched);
        int control_after = handle_word(control) == INT64_MIN;
        Py_XSETREF(held, watched);
        return Py_BuildValue("iii", handle_word(held) == INT64_MIN ? 1 : 2, control_before, control_after);
    }
    static PyMethodDef methods[] = {
        {"borrow_first", borrow_first, METH_O, NULL},
        {"check_borrowed", check_borrowed, METH_O, NULL},
        {"address", address, METH_O, NULL},
        {"take_and_give_back", take_and_give_back, METH_O, NULL},
        {"hold", hold, METH_O, NULL},
        {"hold_result", hold_result, METH_O, NULL},
        {"held_repr", held_repr, METH_NOARGS, NULL},
        {"held_address", held_address, METH_NOARGS, NULL},
        {"release", release, METH_NOARGS, NULL},
        {"holder_stats", holder_stats, METH_NOARGS, NULL},
        {"holder_cleared_count", holder_cleared_count, METH_NOARGS, NULL},
        {"watch", watch, METH_O, NULL},
        {"is_watched", is_watched, METH_O, NULL},
        {"watched_refcnt", watched_refcnt, METH_NOARGS, NULL},
        {"watched_type", watched_type, METH_NOARGS, NULL},
        {"watched_visits", watched_visits, METH_NOARGS, NULL},
        {"touch", touch, METH_O, NULL},
        {"hold_without_gil", hold_without_gil, METH_O, NULL},
        {"wait_is_started", wait_is_started, METH_NOARGS, NULL},
        {"wait_finish", wait_finish, METH_NOARGS, NULL},
        {"pairs_setup", pairs_setup, METH_VARARGS, NULL},
        {"swap_markers_address", swap_markers_address, METH_NOARGS, NULL},
        {"swap_collector_ready", swap_collector_ready, METH_NOARGS, NULL},
        {"pairs_swap", pairs_swap, METH_VARARGS, NULL},
        {"pairs_dead", pairs_dead, METH_NOARGS, NULL},
        {"pairs_release", pairs_release, METH_NOARGS, NULL},
        {"refcnt_parity", refcnt_parity, METH_O, NULL},
        {"hold_by_inline", hold_by_inline, METH_O, NULL},
        {"hold_by_exported", hold_by_exported, METH_O, NULL},
        {"hold_by_set_refcnt", hold_by_set_refcnt, METH_O, NULL},
        {"watch_control", watch_control, METH_O, NULL},
        {"hold_watched", hold_watched, METH_NOARGS, NULL},
        {NULL, NULL, 0, NULL}
    };
    static struct PyModuleDef moduledef = {PyModuleDef_HEAD_INIT, "test_handle_stubs", NULL, -1, methods};
    PyMODINIT_FUNC PyInit_test_handle_stubs(void) {
        if (PyType_Ready(&HolderType) < 0) {
            return NULL;
        }
        PyObject *m = PyModule_Create(&moduledef);
        if (m == NULL) {
            return NULL;
        }
        Py_INCREF(&HolderType);
        if (PyModule_AddObject(m, "Holder", (PyObject *) &HolderType) < 0) {
            Py_DECREF(&HolderType);
            Py_DECREF(m);
            return NULL;
        }
        return m;
    }
    """,
    "test_handle_stubs",
)


class Item:
    def __init__(self, value):
        self.value = value

    def __repr__(self):
        return "Item(%r)" % (self.value,)


class TestHandleStubs(unittest.TestCase):

    def test_borrowed_pointer_valid_while_owner_lives(self):
        # Items of a managed list: an instance, a tuple, a dict and a float that is not a float32.
        for item, expected in ((Item(42), "Item(42)"), ((1, 2, 3), "(1, 2, 3)"), ({"k": 1}, "{'k': 1}"), (1e300, "1e+300")):
            lst = [item]
            del item
            MODULE.borrow_first(lst)
            _collect_both()
            self.assertEqual(MODULE.check_borrowed(lst), expected)
            # still the same after more allocation and collections
            junk = [Item(i) for i in range(10_000)]
            _collect_both()
            del junk
            self.assertEqual(MODULE.check_borrowed(lst), expected)

    def test_pointer_identity_across_exposures(self):
        o = Item("same")
        first = MODULE.address(o)
        _collect_both()
        self.assertEqual(MODULE.address(o), first)
        # C takes an owned reference and gives it back as a result, which ends its ownership
        self.assertIs(MODULE.take_and_give_back(o), o)
        _collect_both()
        self.assertEqual(MODULE.address(o), first)
        # C holds the only counted reference for a while, then releases it
        MODULE.hold(o)
        _collect_both()
        self.assertEqual(MODULE.held_address(), first)
        MODULE.release()
        _collect_both()
        self.assertEqual(MODULE.address(o), first)

    def test_cycle_held_only_from_c_is_collected(self):
        # instance -> C object -> instance; the instance's only counted reference is in C
        _skip_unless_cycles_collected(self)
        def make():
            a = Item("cycle")
            h = MODULE.Holder()
            a.h = h
            h.set(a)
            return weakref.ref(a)

        refs = [make() for _ in range(2000)]
        for _ in range(6):
            _collect_both(1)
            if all(r() is None for r in refs):
                break
        alive = sum(r() is not None for r in refs)
        self.assertEqual(alive, 0, "%d of %d cycles not collected" % (alive, len(refs)))

    def test_weak_object_owned_again_by_c(self):
        # The cycle collector decides that the instance's only counted reference comes from the C
        # object (with a handle stub, the instance becomes weak). Then C turns a borrowed pointer
        # into an owned reference kept in a C static, and Python drops everything: the owned
        # reference must keep it alive.
        a = Item("weak then owned")
        h = MODULE.Holder()
        a.h = h
        h.set(a)
        keep = [h]
        gc.collect()
        if GRAALPYTHON and hasattr(__graalpython__, "is_strong_handle_table_ref"):
            hid, handle_stub = _handle_stub_id(a)
            if handle_stub:
                # C's next Py_INCREF makes it strong again
                self.assertFalse(__graalpython__.is_strong_handle_table_ref(hid), "the cycle collector did not make the instance weak")
            else:
                # A stub of the handle table must stay strong: C's increment above MANAGED_REFCNT + 1
                # below is not notified, a weak one would be collected while C owns it.
                self.assertTrue(__graalpython__.is_strong_handle_table_ref(hid), "the cycle collector made a stub of the handle table weak")
        r = weakref.ref(a)
        h.give_to_held()
        del a, h, keep
        _collect_both(3)
        self.assertIsNotNone(r(), "an object owned by C was collected")
        self.assertEqual(MODULE.held_repr(), "Item('weak then owned')")
        MODULE.release()

    def test_object_reachable_from_c_through_native_objects(self):
        # Java holds n1 only; n1 [-> n2] -> instance, all C references. The cycle collector may decide
        # that the instance's count comes from the C objects alone. Then C takes ownership of n1,
        # with Py_INCREF or as the result of a call (Java hands over a new reference), and Python
        # drops everything: the instance, still reachable from C, must live. Both orders of the C
        # collector's list (instance tracked after or before the C objects).
        for depth in (1, 2):
            for instance_first in (False, True):
                for by_result in (False, True):
                    with self.subTest(depth=depth, instance_first=instance_first, by_result=by_result):
                        def make():
                            a = Item("chain")
                            if instance_first:
                                MODULE.hold(a)
                                MODULE.release()
                            n1 = MODULE.Holder()
                            if depth == 2:
                                n2 = MODULE.Holder()
                                n1.set(n2)
                                n2.set(a)
                            else:
                                n1.set(a)
                            return n1, weakref.ref(a)

                        n1, r = make()
                        gc.collect()
                        if by_result:
                            box = [n1]
                            del n1
                            MODULE.hold_result(box.pop)
                            del box
                        else:
                            MODULE.hold(n1)
                            del n1
                        _collect_both(3)
                        alive = r() is not None
                        MODULE.release()
                        self.assertTrue(alive, "an object reachable from C through C objects was collected")

    def test_refcount_changes_agree(self):
        # Inline Py_INCREF/Py_DECREF, the exported _Py_IncRef/_Py_DecRef and Py_SET_REFCNT change
        # the count alike, on an ordinary and on a weak handle stub, and each way of taking a
        # reference makes a weak one a root again.
        self.assertEqual(MODULE.refcnt_parity(Item("plain")), (1, 2, 1, 0, 1, 0))
        if not _uses_handle_stubs():
            return

        def make_weak():
            a = Item("weak")
            h = MODULE.Holder()
            a.h = h
            h.set(a)
            gc.collect()
            hid, _ = _handle_stub_id(a)
            self.assertFalse(__graalpython__.is_strong_handle_table_ref(hid), "the cycle collector did not make the instance weak")
            return a, h, hid

        a, h, hid = make_weak()
        self.assertEqual(MODULE.refcnt_parity(a), (1, 2, 1, 0, 1, 0))
        self.assertTrue(__graalpython__.is_strong_handle_table_ref(hid))
        for hold in (MODULE.hold_by_inline, MODULE.hold_by_exported, MODULE.hold_by_set_refcnt):
            with self.subTest(how=hold.__name__):
                a, h, hid = make_weak()
                # checks in C that the object is still weak right before taking the reference
                hold(a)
                self.assertTrue(__graalpython__.is_strong_handle_table_ref(hid), "a counted reference did not make the object a root")
                r = weakref.ref(a)
                del a, h
                _collect_both(2)
                self.assertIsNotNone(r(), "an object owned by C was collected")
                MODULE.release()

    def test_weak_object_taken_by_c_survives_a_collection_on_entering_java(self):
        # C increments the count of a weak handle stub, then calls into Java, which tracks it again.
        # The thread can stop for a collection as soon as it enters Java (forced here by a test hook
        # at that point); C's reference must already keep the object alive then.
        # A second weak cycle that C never takes (the control) dies in that collection only if it
        # was complete and precise.
        if not (_uses_handle_stubs() and hasattr(__graalpython__, "handle_stubs_collect_on_incref")):
            self.skipTest("handle stubs only")

        def make_weak_cycle(name):
            a = Item(name)
            h = MODULE.Holder()
            a.h = h
            h.set(a)
            return a, h

        try:
            for _ in range(5):
                a, h = make_weak_cycle("weak, taken by C")
                c, ch = make_weak_cycle("weak, control")
                gc.collect()
                hid, _ = _handle_stub_id(a)
                for i in (hid, _handle_stub_id(c)[0]):
                    self.assertFalse(__graalpython__.is_strong_handle_table_ref(i), "the cycle collector did not make the instance weak")
                MODULE.watch(a)
                MODULE.watch_control(c)
                __graalpython__.handle_stubs_collect_on_incref(hid)
                # nothing in Java reaches the instances or the C objects now; only the C objects
                # count references to the instances
                del a, h, c, ch
                state, control_before, control_after = MODULE.hold_watched()
                pending = __graalpython__.handle_stubs_collect_on_incref(0)
                # an attempt counts once the collection on entering Java found both objects alive
                if state == 1 or (state == 2 and not control_before):
                    break
            if state == 0 or (state == 2 and control_before):
                self.skipTest("a collection took the objects before C took its reference, in every attempt")
            self.assertEqual(pending, 0, "the collection on entering Java did not run")
            if state == 2 and not control_after:
                self.skipTest("the collection on entering Java was not a precise complete collection")
            self.assertEqual(state, 2, "an object owned by C was collected")
            self.assertEqual(MODULE.held_repr(), "Item('weak, taken by C')")
        finally:
            __graalpython__.handle_stubs_collect_on_incref(0)
            MODULE.release()

    def test_ownership_moves_in_c_while_another_thread_collects(self):
        # C code that holds the GIL moves its counted reference back and forth between two objects
        # (each holds the other in Java) while another thread collects the Java heap without the
        # GIL. The collector reads the counts one after the other, so it can find each object
        # without C's reference; it must still not collect them while C owns one.
        # A stress test: whether a collection catches C between two moves depends on timing. Only
        # collections that start and end while the C loop runs count; the test is skipped if none
        # did (a loaded machine), it does not fail for that.
        if not (_uses_handle_stubs() and hasattr(__graalpython__, "java_collect_without_gil")):
            self.skipTest("handle stubs only")
        n = 20_000
        la = [Item(i) for i in range(n)]
        lb = [Item(-i) for i in range(n)]
        for i in range(n):
            la[i].other = lb[i]
            lb[i].other = la[i]
        MODULE.pairs_setup(la, lb)
        del la, lb
        markers = MODULE.swap_markers_address()
        t = threading.Thread(target=__graalpython__.java_collect_without_gil, args=(markers,))
        t.start()
        try:
            try:
                # the collecting thread runs without the GIL before the C loop takes it
                deadline = time.time() + 60
                while not MODULE.swap_collector_ready() and time.time() < deadline:
                    time.sleep(0.001)
                dead, sweeps, during = MODULE.pairs_swap(20, 30.0)
            finally:
                t.join()
            # a collection that ended after the loop had checked some pairs in its last sweep
            dead_after = MODULE.pairs_dead()
        finally:
            MODULE.pairs_release()
        self.assertEqual(dead, 0, "an object owned by C was collected while C moved its reference (%d sweeps, %d collections)" % (sweeps, during))
        self.assertEqual(dead_after, 0, "an object owned by C or its partner was collected while C moved its reference (%d collections)" % during)
        if during == 0:
            self.skipTest("no collection ran while C moved references")

    def test_owned_object_cell_not_reused(self):
        o = Item("owned")
        r = weakref.ref(o)
        MODULE.hold(o)
        address = MODULE.held_address()
        del o
        # many new objects get stubs (cells of dead objects are reused) while C owns 'o'
        for _ in range(3):
            exposed = [MODULE.address(Item(i)) for i in range(20_000)]
            self.assertNotIn(address, exposed)
            del exposed
            _collect_both(1)
        self.assertIsNotNone(r(), "the object C owns was collected")
        self.assertEqual(MODULE.held_repr(), "Item('owned')")
        MODULE.release()

    def test_cell_not_reused_while_c_object_of_a_cycle_holds_it(self):
        # Each collected cycle's C object holds a counted reference to the instance until it is
        # cleared; until then the instance's cell must not get another object, also while new
        # exposures reuse cells. (Whether the instance's Java object dies before or after the C
        # object is cleared depends on the order of the reference queue and the drain.)
        _skip_unless_cycles_collected(self)
        cleared_before, bad_before = MODULE.holder_stats()

        def make():
            a = Item("cycle")
            h = MODULE.Holder()
            a.h = h
            h.set(a)

        for _ in range(4):
            for _ in range(2000):
                make()
            _collect_both(1)
            # new exposures reuse free cells
            exposed = [MODULE.address((i, i)) for i in range(20_000)]
            del exposed
        for _ in range(4):
            _collect_both(1)
        cleared, bad = MODULE.holder_stats()
        self.assertGreater(cleared - cleared_before, 0)
        self.assertEqual(bad - bad_before, 0, "a cell was reused while C still counted a reference to it")

    def test_visit_objects_skips_dead_objects(self):
        # A list that C owned once stays in the C collector's lists after C released it. When its
        # Java object dies, PyUnstable_GC_VisitObjects must not hand the dead stub to its callback
        # (the next drain unlinks it; none runs in between here).
        if not (_uses_handle_stubs() and hasattr(__graalpython__, "handle_stubs_collect")):
            self.skipTest("handle stubs only")

        def make():
            lst = [1, 2]
            MODULE.hold(lst)
            MODULE.release()
            MODULE.watch(lst)
            self.assertEqual(MODULE.watched_visits(), 1, "the list is not tracked")

        make()
        __graalpython__.handle_stubs_collect(False)
        self.assertEqual(MODULE.watched_visits(), 0, "a dead object was visited")

    def test_cell_kept_until_last_native_reference(self):
        # The instance of an instance -> C object -> instance cycle dies while the C object, not yet
        # deallocated, still counts a reference to it: the drain keeps the instance's cell until
        # C's last Py_DECREF (the C object checks then that the cell still has the instance's
        # type), which returns the cell to the pool.
        if not (_uses_handle_stubs() and hasattr(__graalpython__, "handle_stubs_collect")):
            self.skipTest("handle stubs only")

        def make():
            a = Item("kept")
            h = MODULE.Holder()
            a.h = h
            h.set(a)
            gc.collect()
            hid, _ = _handle_stub_id(a)
            self.assertFalse(__graalpython__.is_strong_handle_table_ref(hid), "the cycle collector did not make the instance weak")
            MODULE.watch(a)
            return MODULE.address(a)

        probe = Item("exposed")
        MODULE.touch(probe)
        cleared_before, bad_before = MODULE.holder_stats()
        addr = make()
        # the cycle dies; the C object's deallocation waits in the reference queue
        kept = __graalpython__.handle_stubs_collect(True)
        self.assertIn(addr, [k % (1 << 64) for k in kept], "the cell was not kept for C's reference")
        # process the reference queue (passing an exposed object to C polls it): the C object is
        # deallocated and drops the last reference
        deadline = time.time() + 60
        while MODULE.holder_cleared_count() == cleared_before:
            self.assertLess(time.time(), deadline, "the C object was not deallocated")
            MODULE.touch(probe)
            time.sleep(0.01)
        # nothing has allocated a stub since: the cell is still free (poisoned)
        self.assertEqual(MODULE.watched_refcnt(), 0)
        self.assertIsNone(MODULE.watched_type(), "the cell was not returned to the pool")
        self.assertEqual(MODULE.holder_stats()[1] - bad_before, 0, "the cell changed while C still counted a reference to it")
        # the cell is reused
        items = [Item(i) for i in range(2000)]
        self.assertTrue(any(MODULE.is_watched(i) for i in items), "the cell was not reused")

    def test_thread_in_c_without_gil_during_collections(self):
        lst = [Item("threaded")]
        r = weakref.ref(lst[0])
        result = []
        t = threading.Thread(target=lambda: result.append(MODULE.hold_without_gil(lst)))
        t.start()
        deadline = time.time() + 60
        while not MODULE.wait_is_started():
            if time.time() > deadline:
                MODULE.wait_finish()
                t.join()
                self.fail("the thread did not start")
            time.sleep(0.01)
        try:
            self.assertIsNone(lst[0])
            # the thread's C code holds the only reference, without the GIL, while collections run
            _collect_both(3)
            self.assertIsNotNone(r(), "an object owned by C was collected while its thread ran without the GIL")
        finally:
            MODULE.wait_finish()
            t.join()
        self.assertEqual(result, [("Item('threaded')", 0)])
