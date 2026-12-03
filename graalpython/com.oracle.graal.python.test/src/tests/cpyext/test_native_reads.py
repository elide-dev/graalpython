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

# Reads of Java-owned state that C answers without entering Java (see capi.h, "Reads of Java-owned state
# that C answers itself"): the exception being handled (cached in C while no Java code ran), the length
# and data address of bytes and the pointer and name of capsules (kept in the object's handle stub by
# Java), the length of dicts (cached like the PyDict_Next mirror), PyList_SetItem's bounds check and
# Py_TYPE. Context variables are read twice in one call as a check of the same kind (C keeps nothing for
# them). Every test changes the value between two reads from C, through Python code that C calls,
# through the C API, or between two calls.

import contextvars
import gc
import os
import subprocess
import sys
import unittest

from . import compile_module_from_string, GRAALPYTHON


MODULE = compile_module_from_string(
    r"""
    #define PY_SSIZE_T_CLEAN
    #include <Python.h>
    #include <string.h>

    static PyObject *exc_value(void) {
        PyObject *t, *v, *tb;
        PyErr_GetExcInfo(&t, &v, &tb);
        Py_XDECREF(t);
        Py_XDECREF(tb);
        if (v == NULL) {
            Py_RETURN_NONE;
        }
        return v;
    }

    static PyObject *handled(PyObject *self, PyObject *unused) {
        return exc_value();
    }

    static PyObject *handled_exception(PyObject *self, PyObject *unused) {
        PyObject *e = PyErr_GetHandledException();
        if (e == NULL) {
            if (PyErr_Occurred()) {
                return NULL;
            }
            Py_RETURN_NONE;
        }
        return e;
    }

    /* (before, after): the handled exception read before and after calling cb */
    static PyObject *handled_around_call(PyObject *self, PyObject *cb) {
        PyObject *a = exc_value();
        PyObject *a2 = exc_value();
        PyObject *r = PyObject_CallNoArgs(cb);
        if (r == NULL) {
            Py_DECREF(a);
            Py_DECREF(a2);
            return NULL;
        }
        PyObject *b = exc_value();
        PyObject *b2 = exc_value();
        PyObject *res = PyTuple_Pack(5, a, a2, r, b, b2);
        Py_DECREF(a); Py_DECREF(a2); Py_DECREF(r); Py_DECREF(b); Py_DECREF(b2);
        return res;
    }

    /* reads, sets the handled exception to exc, reads, clears it, reads */
    static PyObject *set_exc_info(PyObject *self, PyObject *exc) {
        PyObject *ot, *ov, *otb;
        PyErr_GetExcInfo(&ot, &ov, &otb);
        PyObject *r0 = exc_value();
        PyObject *h0 = handled_exception(NULL, NULL);
        PyErr_SetExcInfo(Py_NewRef((PyObject *) Py_TYPE(exc)), Py_NewRef(exc), NULL);
        PyObject *r1 = exc_value();
        PyObject *r1b = exc_value();
        PyObject *h1 = handled_exception(NULL, NULL);
        PyErr_SetExcInfo(NULL, NULL, NULL);
        PyObject *r2 = exc_value();
        PyObject *h2 = handled_exception(NULL, NULL);
        PyErr_SetHandledException(exc);
        PyObject *r3 = exc_value();
        PyErr_SetExcInfo(ot, ov, otb);
        PyObject *r4 = exc_value();
        PyObject *res = PyTuple_Pack(9, r0, h0, r1, r1b, h1, r2, h2, r3, r4);
        Py_DECREF(r0); Py_DECREF(h0); Py_DECREF(r1); Py_DECREF(r1b); Py_DECREF(h1); Py_DECREF(r2); Py_DECREF(h2); Py_DECREF(r3); Py_DECREF(r4);
        return res;
    }

    /* bytes: (PyBytes_Size, PyBytes_GET_SIZE, Py_SIZE, contents through PyBytes_AsString, AS_STRING,
       AsStringAndSize, address) */
    static PyObject *bytes_reads(PyObject *self, PyObject *b) {
        Py_ssize_t n1 = PyBytes_Size(b);
        if (n1 < 0) {
            return NULL;
        }
        Py_ssize_t n2 = PyBytes_GET_SIZE(b);
        Py_ssize_t n3 = Py_SIZE(b);
        char *s1 = PyBytes_AsString(b);
        if (s1 == NULL) {
            return NULL;
        }
        char *s2 = PyBytes_AS_STRING(b);
        char *s3;
        Py_ssize_t n4;
        if (PyBytes_AsStringAndSize(b, &s3, &n4) < 0) {
            return NULL;
        }
        if (s1 != s2 || s1 != s3) {
            PyErr_SetString(PyExc_AssertionError, "different addresses");
            return NULL;
        }
        if (s1[n1] != 0) {
            PyErr_SetString(PyExc_AssertionError, "not NUL-terminated");
            return NULL;
        }
        return Py_BuildValue("nnnny#n", n1, n2, n3, n4, s1, n1, (Py_ssize_t) s1);
    }

    static PyObject *bytes_size(PyObject *self, PyObject *b) {
        Py_ssize_t n = PyBytes_Size(b);
        if (n < 0 && PyErr_Occurred()) {
            return NULL;
        }
        return PyLong_FromSsize_t(n);
    }

    static PyObject *bytes_as_string(PyObject *self, PyObject *b) {
        char *s = PyBytes_AsString(b);
        if (s == NULL) {
            return NULL;
        }
        return PyLong_FromSsize_t((Py_ssize_t) s);
    }

    /* a bytes object built in place, resized smaller and larger, read after every step */
    static PyObject *bytes_resize(PyObject *self, PyObject *gc_collect) {
        PyObject *b = PyBytes_FromStringAndSize(NULL, 10);
        if (b == NULL) {
            return NULL;
        }
        PyObject *out = PyList_New(0);
        if (PyBytes_GET_SIZE(b) != 10 || PyBytes_Size(b) != 10) {
            PyErr_SetString(PyExc_AssertionError, "size before writing");
            goto fail;
        }
        memcpy(PyBytes_AS_STRING(b), "0123456789", 10);
        PyList_Append(out, b);
        if (_PyBytes_Resize(&b, 4) < 0) {
            goto fail;
        }
        PyObject *r = PyObject_CallNoArgs(gc_collect);
        Py_XDECREF(r);
        if (PyBytes_GET_SIZE(b) != 4 || PyBytes_Size(b) != 4 || Py_SIZE(b) != 4) {
            PyErr_SetString(PyExc_AssertionError, "size after shrinking");
            goto fail;
        }
        PyList_Append(out, b);
        if (_PyBytes_Resize(&b, 6) < 0) {
            goto fail;
        }
        r = PyObject_CallNoArgs(gc_collect);
        Py_XDECREF(r);
        if (PyBytes_GET_SIZE(b) != 6) {
            PyErr_SetString(PyExc_AssertionError, "size after growing");
            goto fail;
        }
        memcpy(PyBytes_AS_STRING(b) + 4, "xy", 2);
        PyList_Append(out, b);
        Py_DECREF(b);
        return out;
    fail:
        Py_XDECREF(b);
        Py_DECREF(out);
        return NULL;
    }

    /* capsules */
    static char cap_target1, cap_target2;
    static PyObject *capsule_new(PyObject *self, PyObject *name) {
        const char *n = name == Py_None ? NULL : strdup(PyUnicode_AsUTF8(name));
        return PyCapsule_New(&cap_target1, n, NULL);
    }

    static PyObject *capsule_get(PyObject *self, PyObject *args) {
        PyObject *cap, *name;
        if (!PyArg_ParseTuple(args, "OO", &cap, &name)) {
            return NULL;
        }
        const char *n = name == Py_None ? NULL : PyUnicode_AsUTF8(name);
        void *p = PyCapsule_GetPointer(cap, n);
        if (p == NULL) {
            return NULL;
        }
        return PyLong_FromLong(p == &cap_target1 ? 1 : p == &cap_target2 ? 2 : -1);
    }

    static PyObject *capsule_set_pointer(PyObject *self, PyObject *args) {
        PyObject *cap;
        int which;
        if (!PyArg_ParseTuple(args, "Oi", &cap, &which)) {
            return NULL;
        }
        if (PyCapsule_SetPointer(cap, which == 1 ? &cap_target1 : &cap_target2) < 0) {
            return NULL;
        }
        Py_RETURN_NONE;
    }

    static PyObject *capsule_set_name(PyObject *self, PyObject *args) {
        PyObject *cap, *name;
        if (!PyArg_ParseTuple(args, "OO", &cap, &name)) {
            return NULL;
        }
        const char *n = name == Py_None ? NULL : strdup(PyUnicode_AsUTF8(name));
        if (PyCapsule_SetName(cap, n) < 0) {
            return NULL;
        }
        Py_RETURN_NONE;
    }

    /* reads the pointer, changes it, reads it again, within one call */
    static PyObject *capsule_get_set_get(PyObject *self, PyObject *cap) {
        void *p1 = PyCapsule_GetPointer(cap, "graalpy.test");
        if (p1 == NULL) {
            return NULL;
        }
        if (PyCapsule_SetPointer(cap, p1 == &cap_target1 ? &cap_target2 : &cap_target1) < 0) {
            return NULL;
        }
        void *p2 = PyCapsule_GetPointer(cap, "graalpy.test");
        if (p2 == NULL) {
            return NULL;
        }
        return Py_BuildValue("ii", p1 == &cap_target1 ? 1 : 2, p2 == &cap_target1 ? 1 : 2);
    }

    static PyObject *capsule_import_matches(PyObject *self, PyObject *args) {
        const char *modname, *attrname;
        PyObject *cap;
        if (!PyArg_ParseTuple(args, "ssO", &modname, &attrname, &cap)) {
            return NULL;
        }
        void *a = PyCapsule_Import(attrname, 0);
        if (a == NULL) {
            return NULL;
        }
        void *b = PyCapsule_GetPointer(cap, PyCapsule_GetName(cap));
        if (b == NULL) {
            return NULL;
        }
        return PyBool_FromLong(a == b);
    }

    /* dicts: three ways to read the length, around a call of cb (which may change the dict) */
    static PyObject *dict_sizes_around_call(PyObject *self, PyObject *args) {
        PyObject *d, *cb;
        if (!PyArg_ParseTuple(args, "OO", &d, &cb)) {
            return NULL;
        }
        Py_ssize_t a = PyDict_Size(d), b = PyDict_GET_SIZE(d), c = Py_SIZE(d);
        PyObject *r = PyObject_CallNoArgs(cb);
        if (r == NULL) {
            return NULL;
        }
        Py_DECREF(r);
        Py_ssize_t e = PyDict_Size(d), f = PyDict_GET_SIZE(d), g = Py_SIZE(d);
        return Py_BuildValue("nnnnnn", a, b, c, e, f, g);
    }

    /* the length, then cb, then a complete PyDict_Next pass: (length, items) */
    static PyObject *dict_size_call_iterate(PyObject *self, PyObject *args) {
        PyObject *d, *cb;
        if (!PyArg_ParseTuple(args, "OO", &d, &cb)) {
            return NULL;
        }
        Py_ssize_t n = PyDict_GET_SIZE(d);
        PyObject *r = PyObject_CallNoArgs(cb);
        if (r == NULL) {
            return NULL;
        }
        Py_DECREF(r);
        PyObject *items = PyList_New(0);
        Py_ssize_t pos = 0;
        PyObject *k, *v;
        while (PyDict_Next(d, &pos, &k, &v)) {
            PyObject *t = PyTuple_Pack(2, k, v);
            PyList_Append(items, t);
            Py_DECREF(t);
        }
        return Py_BuildValue("nN", n, items);
    }

    /* the length, then a pass that replaces the value of every key it visits (allowed by CPython),
       calling cb after each step: (length before, length after, items seen) */
    static PyObject *dict_iterate_and_set_values(PyObject *self, PyObject *args) {
        PyObject *d, *cb;
        if (!PyArg_ParseTuple(args, "OO", &d, &cb)) {
            return NULL;
        }
        Py_ssize_t n0 = PyDict_Size(d);
        PyObject *items = PyList_New(0);
        Py_ssize_t pos = 0;
        PyObject *k, *v;
        while (PyDict_Next(d, &pos, &k, &v)) {
            PyObject *t = PyTuple_Pack(2, k, v);
            PyList_Append(items, t);
            Py_DECREF(t);
            PyObject *nv = PyObject_CallOneArg(cb, v);
            if (nv == NULL) {
                Py_DECREF(items);
                return NULL;
            }
            if (PyDict_SetItem(d, k, nv) < 0) {
                Py_DECREF(nv);
                Py_DECREF(items);
                return NULL;
            }
            Py_DECREF(nv);
        }
        Py_ssize_t n1 = PyDict_Size(d);
        return Py_BuildValue("nnN", n0, n1, items);
    }

    /* the length read at every step of a pass, as pyo3's iterator does: (length, steps, lengths agree) */
    static PyObject *dict_size_every_step(PyObject *self, PyObject *d) {
        Py_ssize_t n0 = PyDict_Size(d);
        Py_ssize_t pos = 0, steps = 0;
        int agree = 1;
        PyObject *k, *v;
        while (PyDict_Next(d, &pos, &k, &v)) {
            steps++;
            if (PyDict_Size(d) != n0 || PyDict_GET_SIZE(d) != n0 || Py_SIZE(d) != n0) {
                agree = 0;
            }
        }
        return Py_BuildValue("nni", n0, steps, agree);
    }

    /* the length and a pass, twice, with C changing the dict in between */
    static PyObject *dict_c_changes(PyObject *self, PyObject *d) {
        Py_ssize_t a = PyDict_GET_SIZE(d);
        Py_ssize_t pos = 0, steps1 = 0;
        PyObject *k, *v;
        while (PyDict_Next(d, &pos, &k, &v)) {
            steps1++;
        }
        PyObject *key = PyUnicode_FromString("added_by_c");
        PyDict_SetItem(d, key, Py_None);
        Py_DECREF(key);
        Py_ssize_t b = PyDict_GET_SIZE(d);
        Py_ssize_t steps2 = 0;
        pos = 0;
        while (PyDict_Next(d, &pos, &k, &v)) {
            steps2++;
        }
        PyDict_Clear(d);
        Py_ssize_t c = PyDict_Size(d);
        pos = 0;
        Py_ssize_t steps3 = 0;
        while (PyDict_Next(d, &pos, &k, &v)) {
            steps3++;
        }
        return Py_BuildValue("nnnnnn", a, steps1, b, steps2, c, steps3);
    }

    /* context variables: (get, get, cb(), get, get) within one call */
    static PyObject *contextvar_around_call(PyObject *self, PyObject *args) {
        PyObject *var, *def, *cb;
        if (!PyArg_ParseTuple(args, "OOO", &var, &def, &cb)) {
            return NULL;
        }
        if (def == Py_Ellipsis) {
            def = NULL;
        }
        PyObject *v[4];
        for (int i = 0; i < 4; i++) {
            if (i == 2) {
                PyObject *r = PyObject_CallNoArgs(cb);
                if (r == NULL) {
                    return NULL;
                }
                Py_DECREF(r);
            }
            if (PyContextVar_Get(var, def, &v[i]) < 0) {
                return NULL;
            }
            if (v[i] == NULL) {
                v[i] = Py_NewRef(Py_Ellipsis);
            }
        }
        return Py_BuildValue("NNNN", v[0], v[1], v[2], v[3]);
    }

    /* PyContextVar_Set from C between two reads */
    static PyObject *contextvar_set_in_c(PyObject *self, PyObject *args) {
        PyObject *var, *val;
        if (!PyArg_ParseTuple(args, "OO", &var, &val)) {
            return NULL;
        }
        PyObject *a, *b;
        if (PyContextVar_Get(var, NULL, &a) < 0) {
            return NULL;
        }
        PyObject *tok = PyContextVar_Set(var, val);
        if (tok == NULL) {
            return NULL;
        }
        if (PyContextVar_Get(var, NULL, &b) < 0) {
            return NULL;
        }
        if (PyContextVar_Reset(var, tok) < 0) {
            return NULL;
        }
        Py_DECREF(tok);
        PyObject *c;
        if (PyContextVar_Get(var, NULL, &c) < 0) {
            return NULL;
        }
        return Py_BuildValue("NNN", a ? a : Py_NewRef(Py_Ellipsis), b ? b : Py_NewRef(Py_Ellipsis), c ? c : Py_NewRef(Py_Ellipsis));
    }

    /* PyList_SetItem: (result, error type) for an index */
    static PyObject *list_set_item(PyObject *self, PyObject *args) {
        PyObject *l, *item;
        Py_ssize_t i;
        if (!PyArg_ParseTuple(args, "OnO", &l, &i, &item)) {
            return NULL;
        }
        if (PyList_SetItem(l, i, Py_NewRef(item)) < 0) {
            return NULL;
        }
        Py_RETURN_NONE;
    }

    /* PyUnicode_AsUTF8String / AsASCIIString / AsLatin1String, read through the bytes C API */
    static PyObject *encode_and_read(PyObject *self, PyObject *args) {
        PyObject *s;
        int which;
        if (!PyArg_ParseTuple(args, "Oi", &s, &which)) {
            return NULL;
        }
        PyObject *b = which == 0 ? PyUnicode_AsUTF8String(s) : which == 1 ? PyUnicode_AsASCIIString(s) : PyUnicode_AsLatin1String(s);
        if (b == NULL) {
            return NULL;
        }
        PyObject *r = bytes_reads(NULL, b);
        PyObject *res = r == NULL ? NULL : Py_BuildValue("ON", b, r);
        Py_DECREF(b);
        return res;
    }

    static PyObject *type_of(PyObject *self, PyObject *o) {
        return Py_NewRef((PyObject *) Py_TYPE(o));
    }

    static PyMethodDef methods[] = {
        {"handled", handled, METH_NOARGS, NULL},
        {"handled_exception", handled_exception, METH_NOARGS, NULL},
        {"handled_around_call", handled_around_call, METH_O, NULL},
        {"set_exc_info", set_exc_info, METH_O, NULL},
        {"bytes_reads", bytes_reads, METH_O, NULL},
        {"bytes_size", bytes_size, METH_O, NULL},
        {"bytes_as_string", bytes_as_string, METH_O, NULL},
        {"bytes_resize", bytes_resize, METH_O, NULL},
        {"capsule_new", capsule_new, METH_O, NULL},
        {"capsule_get", capsule_get, METH_VARARGS, NULL},
        {"capsule_set_pointer", capsule_set_pointer, METH_VARARGS, NULL},
        {"capsule_set_name", capsule_set_name, METH_VARARGS, NULL},
        {"capsule_get_set_get", capsule_get_set_get, METH_O, NULL},
        {"capsule_import_matches", capsule_import_matches, METH_VARARGS, NULL},
        {"dict_sizes_around_call", dict_sizes_around_call, METH_VARARGS, NULL},
        {"dict_size_call_iterate", dict_size_call_iterate, METH_VARARGS, NULL},
        {"dict_iterate_and_set_values", dict_iterate_and_set_values, METH_VARARGS, NULL},
        {"dict_c_changes", dict_c_changes, METH_O, NULL},
        {"dict_size_every_step", dict_size_every_step, METH_O, NULL},
        {"contextvar_around_call", contextvar_around_call, METH_VARARGS, NULL},
        {"contextvar_set_in_c", contextvar_set_in_c, METH_VARARGS, NULL},
        {"list_set_item", list_set_item, METH_VARARGS, NULL},
        {"encode_and_read", encode_and_read, METH_VARARGS, NULL},
        {"type_of", type_of, METH_O, NULL},
        {NULL, NULL, 0, NULL}
    };
    static struct PyModuleDef moduledef = {PyModuleDef_HEAD_INIT, "test_native_reads", NULL, -1, methods};
    PyMODINIT_FUNC PyInit_test_native_reads(void) {
        return PyModule_Create(&moduledef);
    }
    """,
    "test_native_reads",
)

m = MODULE


def _noop():
    return 0


class TestHandledException(unittest.TestCase):
    def test_none_outside_and_value_inside_except(self):
        for _ in range(3):
            self.assertIs(m.handled(), None)
            self.assertIs(m.handled_exception(), None)
            try:
                raise KeyError("k")
            except KeyError as e:
                self.assertIs(m.handled(), e)
                self.assertIs(m.handled_exception(), e)
            self.assertIs(m.handled(), None)
            self.assertIs(m.handled_exception(), None)

    def test_callback_raises_and_catches(self):
        def cb():
            try:
                raise ValueError("inner")
            except ValueError as e:
                # C called from inside the callback's except block sees the inner exception
                return m.handled()
        r = m.handled_around_call(cb)
        self.assertIs(r[0], None)
        self.assertIs(r[1], None)
        self.assertIsInstance(r[2], ValueError)
        self.assertIs(r[3], None)
        self.assertIs(r[4], None)
        try:
            raise TypeError("outer")
        except TypeError as outer:
            r = m.handled_around_call(cb)
            self.assertIs(r[0], outer)
            self.assertIs(r[1], outer)
            self.assertIsInstance(r[2], ValueError)
            self.assertIs(r[3], outer)
            self.assertIs(r[4], outer)

    def test_callback_leaves_exception_handled_in_generator(self):
        def gen():
            try:
                raise IndexError("g")
            except IndexError:
                yield m.handled()
        g = gen()
        def cb():
            return next(g)
        r = m.handled_around_call(cb)
        self.assertIs(r[0], None)
        self.assertIsInstance(r[2], IndexError)
        self.assertIs(r[3], None)

    def test_set_exc_info_in_c(self):
        exc = RuntimeError("set from C")
        r = m.set_exc_info(exc)
        r0, h0, r1, r1b, h1, r2, h2, r3, r4 = r
        self.assertIs(r0, None)
        self.assertIs(h0, None)
        self.assertIs(r1, exc)
        self.assertIs(r1b, exc)
        self.assertIs(h1, exc)
        self.assertIs(r2, None)
        self.assertIs(h2, None)
        self.assertIs(r3, exc)
        self.assertIs(r4, None)
        self.assertIs(m.handled(), None)

    def test_alternating_many_times(self):
        for i in range(200):
            if i % 3 == 0:
                try:
                    raise OSError(i)
                except OSError as e:
                    self.assertIs(m.handled(), e)
            else:
                self.assertIs(m.handled(), None)


class _BytesSub(bytes):
    pass


class TestBytes(unittest.TestCase):
    def check(self, b):
        r = m.bytes_reads(b)
        n = len(b)
        self.assertEqual(r[:4], (n, n, n, n))
        self.assertEqual(r[4], bytes(b))
        return r[5]

    def test_values_and_address_stable(self):
        data = [b"", b"a", b"ab", b"abc" * 100, bytes(range(256)), b"x\x00y\x00"]
        addrs = {}
        for b in data:
            addrs[id(b)] = self.check(b)
        for _ in range(2):
            gc.collect()
            for b in data:
                self.assertEqual(self.check(b), addrs[id(b)])
                self.assertEqual(m.bytes_as_string(b), addrs[id(b)])

    def test_bytes_made_by_python_and_by_c(self):
        for i in range(500):
            b = ("v%d" % i).encode() * (i % 7 + 1)
            self.check(b)
        b = "äöü".encode("utf-8")
        self.check(b)

    def test_subclass_and_errors(self):
        self.check(_BytesSub(b"subclass"))
        self.assertRaises(TypeError, m.bytes_size, "str")
        self.assertRaises(TypeError, m.bytes_as_string, "str")
        self.assertRaises(TypeError, m.bytes_size, bytearray(b"ba"))
        self.assertRaises(TypeError, m.bytes_as_string, 42)

    def test_resize(self):
        out = m.bytes_resize(gc.collect)
        self.assertEqual(out[0], b"0123456789")
        self.assertEqual(out[1], b"0123")
        self.assertEqual(out[2][:4], b"0123")
        self.assertEqual(out[2][4:], b"xy")
        self.assertEqual(len(out[2]), 6)


class TestEncodedBytes(unittest.TestCase):
    def test_encoders(self):
        for text in ["", "a", "ascii text", "\u00e4\u00f6\u00fc", "\u20ac uro", "x" * 5000]:
            for which, enc in enumerate(["utf-8", "ascii", "latin-1"]):
                try:
                    expected = text.encode(enc)
                except UnicodeEncodeError:
                    self.assertRaises(UnicodeEncodeError, m.encode_and_read, text, which)
                    continue
                b, r = m.encode_and_read(text, which)
                self.assertEqual(b, expected)
                self.assertEqual(r[:4], (len(expected),) * 4)
                self.assertEqual(r[4], expected)
                self.assertEqual(b + b"!", expected + b"!")
        self.assertRaises(UnicodeEncodeError, m.encode_and_read, "\ud800", 0)


class TestCapsule(unittest.TestCase):
    def test_get_with_names(self):
        c = m.capsule_new("graalpy.test")
        for _ in range(3):
            self.assertEqual(m.capsule_get(c, "graalpy.test"), 1)
        self.assertRaises(ValueError, m.capsule_get, c, "graalpy.other")
        self.assertRaises(ValueError, m.capsule_get, c, None)
        n = m.capsule_new(None)
        self.assertEqual(m.capsule_get(n, None), 1)
        self.assertRaises(ValueError, m.capsule_get, n, "graalpy.test")
        self.assertRaises(ValueError, m.capsule_get, "not a capsule", None)

    def test_set_pointer_and_name(self):
        c = m.capsule_new("graalpy.test")
        self.assertEqual(m.capsule_get(c, "graalpy.test"), 1)
        m.capsule_set_pointer(c, 2)
        self.assertEqual(m.capsule_get(c, "graalpy.test"), 2)
        m.capsule_set_name(c, "graalpy.renamed")
        self.assertRaises(ValueError, m.capsule_get, c, "graalpy.test")
        self.assertEqual(m.capsule_get(c, "graalpy.renamed"), 2)
        m.capsule_set_name(c, None)
        self.assertEqual(m.capsule_get(c, None), 2)
        m.capsule_set_name(c, "graalpy.test")
        self.assertEqual(m.capsule_get_set_get(c), (2, 1))
        self.assertEqual(m.capsule_get_set_get(c), (1, 2))
        gc.collect()
        self.assertEqual(m.capsule_get(c, "graalpy.test"), 2)

    def test_capsule_of_a_module(self):
        import datetime
        cap = datetime.datetime_CAPI
        self.assertTrue(m.capsule_import_matches("datetime", "datetime.datetime_CAPI", cap))


class _DictSub(dict):
    def __len__(self):
        return 1000


class TestDict(unittest.TestCase):
    def test_sizes_change_in_callback(self):
        d = {"a": 1}
        def add():
            d["b"] = 2
            d["c"] = 3
        self.assertEqual(m.dict_sizes_around_call(d, add), (1, 1, 1, 3, 3, 3))
        def remove():
            del d["a"]
        self.assertEqual(m.dict_sizes_around_call(d, remove), (3, 3, 3, 2, 2, 2))
        self.assertEqual(m.dict_sizes_around_call(d, _noop), (2, 2, 2, 2, 2, 2))
        d.clear()
        self.assertEqual(m.dict_sizes_around_call(d, _noop), (0, 0, 0, 0, 0, 0))

    def test_subclass_length(self):
        s = _DictSub(a=1)
        r = m.dict_sizes_around_call(s, _noop)
        self.assertEqual(r[1], 1)

    def test_size_then_iterate_after_change(self):
        d = {i: str(i) for i in range(10)}
        def change():
            d[100] = "x"
            del d[0]
        n, items = m.dict_size_call_iterate(d, change)
        self.assertEqual(n, 10)
        self.assertEqual(items, list(d.items()))
        n, items = m.dict_size_call_iterate(d, _noop)
        self.assertEqual(n, 10)
        self.assertEqual(items, list(d.items()))

    def test_set_values_during_iteration(self):
        d = {"k%d" % i: i for i in range(50)}
        expected = list(d.items())
        n0, n1, seen = m.dict_iterate_and_set_values(d, lambda v: v * 10)
        self.assertEqual((n0, n1), (50, 50))
        self.assertEqual(seen, expected)
        self.assertEqual(d, {k: v * 10 for k, v in expected})

    def test_size_at_every_step_of_a_pass(self):
        # deleted keys leave holes in the mirror; the length comes from the mirror's entry count
        for n in (0, 1, 7, 100):
            d = {i: i for i in range(n)}
            for i in range(0, n, 3):
                del d[i]
            for _ in range(2):
                self.assertEqual(m.dict_size_every_step(d), (len(d), len(d), 1))
            d["new"] = 1
            self.assertEqual(m.dict_size_every_step(d), (len(d), len(d), 1))

    def test_c_changes_dict_between_passes(self):
        d = {"a": 1, "b": 2}
        self.assertEqual(m.dict_c_changes(d), (2, 2, 3, 3, 0, 0))
        self.assertEqual(d, {})

    @unittest.skipUnless(GRAALPYTHON, "GraalPy's PyDict_Next mirror")
    def test_verify_mode(self):
        # every answer from C's dict mirror and length cache is checked against Java; aborts on a mismatch
        script = r"""
import sys
sys.path.insert(0, %r)
import test_native_reads as m
for rnd in range(20):
    d = {"a": 1}
    def add():
        d["b"] = 2
    assert m.dict_sizes_around_call(d, add) == (1, 1, 1, 2, 2, 2)
    d = {i: str(i) for i in range(10)}
    def change():
        d[100] = "x"
        del d[0]
    n, items = m.dict_size_call_iterate(d, change)
    assert n == 10 and items == list(d.items())
    n, items = m.dict_size_call_iterate(d, lambda: 0)
    assert n == 10 and items == list(d.items())
    d = {"k%%d" %% i: i for i in range(50)}
    expected = list(d.items())
    assert m.dict_iterate_and_set_values(d, lambda v: v * 10) == (50, 50, expected)
    assert m.dict_c_changes({"a": 1, "b": 2}) == (2, 2, 3, 3, 0, 0)
    d = {i: i for i in range(30)}
    for i in range(0, 30, 3):
        del d[i]
    assert m.dict_size_every_step(d) == (20, 20, 1)
print("OK")
""" % os.path.dirname(MODULE.__file__)
        env = dict(os.environ, GRAALPY_DICT_MIRROR="2")
        p = subprocess.run([sys.executable, "-c", script], env=env, capture_output=True, text=True, timeout=600)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("OK", p.stdout, p.stdout + p.stderr)


class TestContextVar(unittest.TestCase):
    def test_default_and_set_in_callback(self):
        var = contextvars.ContextVar("graalpy_test_var")
        def set_it():
            var.set("set")
        r = m.contextvar_around_call(var, "dflt", set_it)
        self.assertEqual(r, ("dflt", "dflt", "set", "set"))
        r = m.contextvar_around_call(var, "dflt", _noop)
        self.assertEqual(r, ("set", "set", "set", "set"))

    def test_no_default(self):
        var = contextvars.ContextVar("graalpy_test_var2")
        r = m.contextvar_around_call(var, ..., _noop)
        self.assertEqual(r, (..., ..., ..., ...))
        var2 = contextvars.ContextVar("graalpy_test_var3", default="vd")
        r = m.contextvar_around_call(var2, ..., _noop)
        self.assertEqual(r, ("vd",) * 4)

    def test_other_context_in_callback(self):
        var = contextvars.ContextVar("graalpy_test_var4")
        var.set(1)
        ctx = contextvars.copy_context()
        def in_ctx():
            def inner():
                var.set(2)
                return m.contextvar_around_call(var, None, _noop)
            return ctx.run(inner)
        results = []
        def cb():
            results.append(in_ctx())
        r = m.contextvar_around_call(var, None, cb)
        self.assertEqual(r, (1, 1, 1, 1))
        self.assertEqual(results[0], (2, 2, 2, 2))
        self.assertEqual(ctx[var], 2)
        self.assertEqual(var.get(), 1)

    def test_set_in_c(self):
        var = contextvars.ContextVar("graalpy_test_var5")
        self.assertEqual(m.contextvar_set_in_c(var, "c"), (..., "c", ...))
        var.set("p")
        self.assertEqual(m.contextvar_set_in_c(var, "c"), ("p", "c", "p"))


class TestListSetItem(unittest.TestCase):
    def test_bounds(self):
        item = object()
        for l in ([1, 2, 3], ["a", "b"], [1.5, 2.5], []):
            n = len(l)
            before = list(l)
            self.assertRaises(IndexError, m.list_set_item, l, n, item)
            self.assertRaises(IndexError, m.list_set_item, l, -1, item)
            self.assertEqual(l, before)
            if n:
                m.list_set_item(l, n - 1, item)
                self.assertIs(l[n - 1], item)


class TestType(unittest.TestCase):
    def test_type_of_stubs(self):
        class C:
            pass
        objs = [C(), [], {}, (1,), "s", b"b", 1.5, 1 << 70, 3, None, True, object(), C, len, 1e300, bytearray(b"x")]
        for o in objs:
            self.assertIs(m.type_of(o), type(o))


if __name__ == "__main__":
    unittest.main()
