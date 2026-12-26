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

import unittest
from . import compile_module_from_string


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

    static PyObject *type_of(PyObject *self, PyObject *o) {
        return Py_NewRef((PyObject *) Py_TYPE(o));
    }

    static PyMethodDef methods[] = {
        {"handled", handled, METH_NOARGS, NULL},
        {"handled_exception", handled_exception, METH_NOARGS, NULL},
        {"handled_around_call", handled_around_call, METH_O, NULL},
        {"set_exc_info", set_exc_info, METH_O, NULL},
        {"dict_sizes_around_call", dict_sizes_around_call, METH_VARARGS, NULL},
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
        self.assertEqual((r[0], r[1], r[3], r[4]), (1, 1, 1, 1))

class TestType(unittest.TestCase):
    def test_type_of_stubs(self):
        class C:
            pass
        objs = [C(), [], {}, (1,), "s", b"b", 1.5, 1 << 70, 3, None, True, object(), C, len, 1e300, bytearray(b"x")]
        for o in objs:
            self.assertIs(m.type_of(o), type(o))


if __name__ == "__main__":
    unittest.main()
