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


MODULE = compile_module_from_string(
    r"""
    #define PY_SSIZE_T_CLEAN
    #include <Python.h>
    #include <stdatomic.h>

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

    static PyMethodDef methods[] = {
        {"borrow_first", borrow_first, METH_O, NULL},
        {"check_borrowed", check_borrowed, METH_O, NULL},
        {"address", address, METH_O, NULL},
        {"take_and_give_back", take_and_give_back, METH_O, NULL},
        {"hold", hold, METH_O, NULL},
        {"held_repr", held_repr, METH_NOARGS, NULL},
        {"held_address", held_address, METH_NOARGS, NULL},
        {"release", release, METH_NOARGS, NULL},
        {"holder_stats", holder_stats, METH_NOARGS, NULL},
        {"hold_without_gil", hold_without_gil, METH_O, NULL},
        {"wait_is_started", wait_is_started, METH_NOARGS, NULL},
        {"wait_finish", wait_finish, METH_NOARGS, NULL},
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
        # object (the instance becomes weak). Then C turns a borrowed pointer into an owned reference
        # kept in a C static, and Python drops everything: the owned reference must keep it alive.
        a = Item("weak then owned")
        h = MODULE.Holder()
        a.h = h
        h.set(a)
        keep = [h]
        gc.collect()
        if GRAALPYTHON and hasattr(__graalpython__, "is_strong_handle_table_ref"):
            hid = __graalpython__.get_handle_table_id(a)
            self.assertFalse(__graalpython__.is_strong_handle_table_ref(hid), "the cycle collector did not make the instance weak")
            if hid <= 0x7fffffff:
                # A stub of the handle table (the JVM): an increment above MANAGED_REFCNT + 1 is not
                # notified, so the weak state stays. Only handle stubs (native image) repair it.
                MODULE.release()
                self.skipTest("the object has a stub of the handle table, which keeps a stale weak state")
        r = weakref.ref(a)
        h.give_to_held()
        del a, h, keep
        _collect_both(3)
        self.assertIsNotNone(r(), "an object owned by C was collected")
        self.assertEqual(MODULE.held_repr(), "Item('weak then owned')")
        MODULE.release()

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
