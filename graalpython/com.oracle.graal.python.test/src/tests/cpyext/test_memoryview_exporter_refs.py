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

import gc
import os
import struct
import subprocess
import sys
import textwrap
import time
import unittest
from pathlib import Path

from . import CPyExtType, GRAALPYTHON

DATA = bytes(range(1, 17))

EXPORTER_CODE = r'''
static long getbuffer_calls = 0;
static long release_calls = 0;
static long watched_deallocs = 0;
static PyObject *watched = NULL; /* not a reference: only compared in dealloc */

static int exporter_init(%(name)sObject *self, PyObject *args, PyObject *kwds) {
    if (self->data == NULL) {
        self->data = (unsigned char *)PyMem_RawMalloc(16);
        if (self->data == NULL) {
            PyErr_NoMemory();
            return -1;
        }
    }
    for (int i = 0; i < 16; i++) {
        self->data[i] = (unsigned char)(i + 1);
    }
    return 0;
}

static void exporter_dealloc(%(name)sObject *self) {
    if (self->data != NULL) {
        /* Poison the data so that a view that outlives its exporter reads garbage. */
        memset(self->data, 0xdd, 16);
        PyMem_RawFree(self->data);
        self->data = NULL;
    }
    if ((PyObject *)self == watched) {
        watched = NULL;
        watched_deallocs++;
    }
    Py_TYPE(self)->tp_free((PyObject *)self);
}

static int exporter_getbuffer(%(name)sObject *self, Py_buffer *view, int flags) {
    getbuffer_calls++;
    /* PyBuffer_FillInfo stores a new reference to self in view->obj. */
    return PyBuffer_FillInfo(view, (PyObject *)self, self->data,
                             self->huge ? PY_SSIZE_T_MAX : 16, 1, flags);
}

static void exporter_releasebuffer(%(name)sObject *self, Py_buffer *view) {
    release_calls++;
}

static PyBufferProcs exporter_as_buffer = {
    (getbufferproc)exporter_getbuffer,
    %(releasebuffer)s,
};

static PyObject *exporter_refcnt(PyObject *self, PyObject *unused) {
    return PyLong_FromSsize_t(Py_REFCNT(self));
}

static PyObject *exporter_counts(PyObject *self, PyObject *unused) {
    return Py_BuildValue("lll", getbuffer_calls, release_calls, watched_deallocs);
}

static PyObject *exporter_watch(PyObject *self, PyObject *unused) {
    watched = self;
    Py_RETURN_NONE;
}

static PyObject *exporter_set_huge(PyObject *self, PyObject *unused) {
    ((%(name)sObject *)self)->huge = 1;
    Py_RETURN_NONE;
}

/* A C consumer: PyMemoryView_FromObject, read through the view, drop it without release(). */
static PyObject *exporter_read_from_c(PyObject *self, PyObject *obj) {
    PyObject *mv = PyMemoryView_FromObject(obj);
    if (mv == NULL) {
        return NULL;
    }
    Py_buffer *view = PyMemoryView_GET_BUFFER(mv);
    PyObject *result = PyBytes_FromStringAndSize((const char *)view->buf, view->len);
    Py_DECREF(mv);
    return result;
}

static PyObject *exporter_view_from_c(PyObject *self, PyObject *obj) {
    return PyMemoryView_FromObject(obj);
}
'''


def make_exporter(name, with_release):
    return CPyExtType(
        name,
        EXPORTER_CODE % {
            'name': name,
            'releasebuffer': '(releasebufferproc)exporter_releasebuffer' if with_release else 'NULL',
        },
        cmembers='unsigned char *data; int huge;',
        tp_init='(initproc)exporter_init',
        tp_dealloc='(destructor)exporter_dealloc',
        tp_as_buffer='&exporter_as_buffer',
        tp_methods='''
            {"refcnt", exporter_refcnt, METH_NOARGS, ""},
            {"counts", exporter_counts, METH_NOARGS, ""},
            {"set_huge", exporter_set_huge, METH_NOARGS, ""},
            {"watch", exporter_watch, METH_NOARGS, ""},
            {"read_from_c", exporter_read_from_c, METH_O | METH_STATIC, ""},
            {"view_from_c", exporter_view_from_c, METH_O | METH_STATIC, ""}
        ''',
    )


def wait_until(condition, timeout=60):
    start = time.time()
    while not condition():
        if time.time() - start > timeout:
            return False
        gc.collect()
        time.sleep(0.01)
    return True


class ExporterRefsMixin:
    """
    The exporter's bf_getbuffer stores a new reference in view->obj. Every way a memoryview of it ends
    (release(), the context manager, the view being collected unreleased, a consumer such as bytes(),
    a failed construction) must drop that reference exactly once and, if the type has
    bf_releasebuffer, call it exactly once.
    """
    with_release = None
    exporter_type = None

    def setUp(self):
        self.x = self.exporter_type()
        self.rc = self.x.refcnt()
        self.start = self.x.counts()

    def delta(self):
        return tuple(now - before for now, before in zip(self.x.counts(), self.start))

    def assert_balanced(self, getbuffer_calls):
        # The exporter's own reference count is back where it started ...
        self.assertEqual(self.x.refcnt(), self.rc)
        # ... and every acquired buffer was released exactly once (if the type releases at all).
        self.assertEqual(self.delta()[:2], (getbuffer_calls, getbuffer_calls if self.with_release else 0))

    def test_release(self):
        for i in range(5):
            m = memoryview(self.x)
            self.assertEqual(m[0], 1)
            m.release()
            self.assert_balanced(i + 1)  # m is still alive: release() itself balanced it

    def test_context_manager(self):
        for i in range(5):
            with memoryview(self.x) as m:
                self.assertEqual(bytes(m), DATA)
            self.assert_balanced(i + 1)  # m is still alive: the exit itself balanced it

    def test_collected_without_release(self):
        for _ in range(5):
            m = memoryview(self.x)
            self.assertEqual(m[15], 16)
        del m
        self.assertTrue(wait_until(lambda: self.x.refcnt() == self.rc and self.delta()[1] == (5 if self.with_release else 0)),
                        f"refcnt {self.x.refcnt()} (expected {self.rc}), counts {self.delta()}")
        self.assert_balanced(5)

    def test_slice_outlives_released_view(self):
        m = memoryview(self.x)
        s = m[1:]
        m.release()
        gc.collect()
        self.assertEqual(self.delta()[1], 0)  # s still holds the buffer
        self.assertEqual(bytes(s), DATA[1:])
        s.release()
        self.assert_balanced(1)

    def test_consumers(self):
        for _ in range(3):
            self.assertEqual(bytes(self.x), DATA)
            self.assertEqual(bytearray(self.x), DATA)
            self.assertEqual(struct.unpack("16B", self.x), tuple(DATA))
            self.assertEqual(self.x.read_from_c(self.x), DATA)
        self.assertTrue(wait_until(lambda: self.x.refcnt() == self.rc and (not self.with_release or self.delta()[0] == self.delta()[1])),
                        f"refcnt {self.x.refcnt()} (expected {self.rc}), counts {self.delta()}")
        acquired = self.delta()[0]
        self.assertGreaterEqual(acquired, 12)
        self.assert_balanced(acquired)

    def test_cast_and_nested_share_one_export(self):
        m = memoryview(self.x)
        c = m.cast('B', (4, 4))
        n = memoryview(m)
        self.assertEqual(self.delta()[0], 1)
        self.assertEqual(c[1, 0], 5)
        self.assertEqual(bytes(n), DATA)
        m.release()
        c.release()
        self.assertEqual(self.delta()[1], 0)  # n still holds the buffer
        self.assertEqual(bytes(n), DATA)
        n.release()
        self.assert_balanced(1)

    def test_view_from_c(self):
        for i in range(5):
            m = self.x.view_from_c(self.x)
            self.assertEqual(bytes(m), DATA)
            m.release()
            self.assert_balanced(i + 1)

    @unittest.skipIf(not GRAALPYTHON, "GraalPy limits a view to a Java int length; CPython accepts it")
    def test_construction_failure(self):
        self.x.set_huge()
        for _ in range(3):
            with self.assertRaises(OverflowError):
                memoryview(self.x)
        self.assert_balanced(3)

    def test_view_keeps_exporter_alive(self):
        m = memoryview(self.exporter_type())
        m.obj.watch()  # count the deallocation of this exporter only
        start = self.x.counts()
        for _ in range(3):
            gc.collect()
            time.sleep(0.01)
        self.assertEqual(bytes(m), DATA)
        s = m[1:]
        m.release()
        del m
        for _ in range(3):
            gc.collect()
            time.sleep(0.01)
        self.assertEqual(self.x.counts()[2], start[2])  # not deallocated yet
        self.assertEqual(bytes(s), DATA[1:])
        del s
        self.assertTrue(wait_until(lambda: self.x.counts()[2] == start[2] + 1), "exporter was never deallocated")
        self.assertEqual(self.x.counts()[1] - start[1], 1 if self.with_release else 0)


class TestExporterWithoutReleaseBuffer(ExporterRefsMixin, unittest.TestCase):
    with_release = False
    exporter_type = make_exporter("TestMemoryViewExporterNoRelease", False)


class TestExporterWithReleaseBuffer(ExporterRefsMixin, unittest.TestCase):
    with_release = True
    exporter_type = make_exporter("TestMemoryViewExporterWithRelease", True)


ARRAY_CONSUMER_SCRIPT = r'''
import sys
sys.path.insert(0, TESTS_PATH)
import array, gc
from tests.cpyext import CPyExtType
Consumer = CPyExtType(
    "TestArrayBufferConsumerOwnsFields",
    """
    static PyObject *consume(PyObject *self, PyObject *obj) {
        Py_buffer view;
        if (PyObject_GetBuffer(obj, &view, PyBUF_FULL_RO) < 0) {
            return NULL;
        }
        Py_ssize_t *shape = PyMem_Malloc(sizeof(Py_ssize_t));
        Py_ssize_t *strides = PyMem_Malloc(sizeof(Py_ssize_t));
        if (shape == NULL || strides == NULL) {
            PyMem_Free(shape);
            PyMem_Free(strides);
            PyBuffer_Release(&view);
            return PyErr_NoMemory();
        }
        shape[0] = view.shape[0] - 1;
        strides[0] = view.strides[0];
        view.shape = shape;
        view.strides = strides;
        view.format = "d";
        PyObject *result = PyLong_FromSsize_t(shape[0]);
        PyMem_Free(shape);
        PyMem_Free(strides);
        PyBuffer_Release(&view);
        return result;
    }

    /* Two exports of one array at once, released in acquisition order. */
    static PyObject *overlap(PyObject *self, PyObject *obj) {
        Py_buffer first, second;
        if (PyObject_GetBuffer(obj, &first, PyBUF_FULL_RO) < 0) {
            return NULL;
        }
        if (PyObject_GetBuffer(obj, &second, PyBUF_FULL_RO) < 0) {
            PyBuffer_Release(&first);
            return NULL;
        }
        PyBuffer_Release(&first);
        int ok = second.shape[0] == 12 && second.strides[0] == sizeof(double) && strcmp(second.format, "d") == 0;
        /* The second export still pins the array. */
        PyObject *appended = PyObject_CallMethod(obj, "append", "d", 1.0);
        if (appended != NULL) {
            Py_DECREF(appended);
            ok = 0;
        } else if (PyErr_ExceptionMatches(PyExc_BufferError)) {
            PyErr_Clear();
        } else {
            PyBuffer_Release(&second);
            return NULL;
        }
        PyBuffer_Release(&second);
        return PyBool_FromLong(ok);
    }
    """,
    tp_methods='{"consume", consume, METH_O | METH_STATIC, ""}, {"overlap", overlap, METH_O | METH_STATIC, ""}',
)
a = array.array('d', range(12))
for _ in range(10):
    result = Consumer.consume(a)
    if result != 11:
        raise SystemExit("consume returned %r" % (result,))
for _ in range(10):
    result = Consumer.overlap(a)
    if result is not True:
        raise SystemExit("overlap returned %r" % (result,))
gc.collect()
a.append(1.0)  # no export is left behind
print("ok")
'''


class TestArrayBufferConsumerOwnsFields(unittest.TestCase):
    def test_consumer_replaces_shape_strides_format(self):
        # A consumer may replace shape, strides and format of the view it got (as _testbuffer's
        # slices do) and free its own copies; releasing the buffer must not free them again.
        # Runs in a fresh process because the failure mode is an abort in free().
        script = "TESTS_PATH = %r\n" % str(Path(__file__).parents[2]) + ARRAY_CONSUMER_SCRIPT
        env = os.environ.copy()
        env["PYTHONHASHSEED"] = "0"
        args = [sys.executable]
        if sys.implementation.name == "graalpy":
            args += ["--experimental-options", "--python.EnableDebuggingBuiltins"]
        process = subprocess.run(args + ["-c", script], capture_output=True, env=env, text=True)
        self.assertEqual(process.returncode, 0, process.stdout + process.stderr)
        self.assertEqual(process.stdout.strip(), "ok")
