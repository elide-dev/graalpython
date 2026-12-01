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

# Strings that C creates (PyUnicode_New, the UTF-8/ASCII/Latin-1 decoders, PyUnicode_FromKindAndData,
# ...) as GraalPy keeps them in native memory: values, borrowed pointers (characters, UTF-8 form, items)
# across forced collections and after the C call that took them returned, identity across exposures,
# freeing without a Java object, PyUnicode_Resize, interning, and a thread reading characters without
# the GIL. Counts are taken from __graalpython__.native_string_counts(), which counts only with
# --python.CApiGCStats: test_counts runs the counted steps in a process started with it.

import gc
import sys
import threading
import time
import unittest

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


# index of the counters in native_string_counts()
NEW, UTF8, KIND, ASCII, OTHER, FREED_BY_C, FALLBACK, UTF8_CACHE, RESIZED, LIVE, PEERS, FREED_IN_DRAIN, KEPT, FROM_PYTHON, MATERIALIZED = range(15)


class _Probe:
    pass


def _uses_handle_stubs():
    """GraalPy gives managed objects handle stubs (native image): then C creates native strings."""
    if not GRAALPYTHON or not hasattr(__graalpython__, "get_handle_table_id"):
        return False
    p = _Probe()
    MODULE.address(p)
    # a handle stub's id is its address, above every index of the handle table
    return __graalpython__.get_handle_table_id(p) > 0x7fffffff


# Run by test_counts in a process with --python.CApiGCStats; prints one line of counter deltas per step.
COUNTED_STEPS = r"""
import gc, sys
sys.path.insert(0, %r)
import test_native_strings as m
import __graalpython__

def counts():
    return __graalpython__.native_string_counts()

def collect():
    for _ in range(2):
        before = __graalpython__.java_gc_counts()
        for _ in range(200):
            junk = [[i] for i in range(100_000)]
            del junk
            if before is None or __graalpython__.java_gc_counts()[0] > before[0]:
                break
        gc.collect()
    # a peer creation drains the strings whose peers died
    m.describe(m.make_and_hold(b"drain"))
    m.release()

def step(name, action):
    before = counts()
    action()
    after = counts()
    print(name, *[a - b for a, b in zip(after, before)])

step("c_only", lambda: m.c_only(10_000))
step("resize", m.build_with_resize)

def tuple_items():
    t = m.tuple_of_strings(1000)
    del t
step("tuple_made", tuple_items)
step("tuple_freed", collect)

hashed = []
texts = ["key-" + str(i) for i in range(100)]
def hash_before_read():
    hashed.extend(m.decode_utf8(t.encode()) for t in texts)
    assert [hash(s) for s in hashed] == [hash(t) for t in texts]
    assert [m.c_hash_of(s) for s in hashed] == [hash(t) for t in texts]
def c_hash_first():
    made = [m.c_hash(t.encode()) for t in texts]
    hashed.extend(s for _, _, s in made)
    assert [hash(s) for _, _, s in made] == [h for h, _, _ in made] == [hash(t) for t in texts]
step("hash", hash_before_read)
step("c_hash", c_hash_first)
def read_text():
    assert hashed == texts + texts
    assert [hash(s) for s in hashed] == [hash(t) for t in texts + texts]
step("read", read_text)

kept = []
def kept_only_by_python():
    kept.append(m.make_and_hold("python keeps \u03b1".encode()))
    m.release()
    junk = [m.make_and_hold(b"x" * 10) for _ in range(1000)]
    m.release()
    del junk
    collect()
step("kept", kept_only_by_python)

step("python", lambda: [m.describe("".join([c, "python made"])) for c in "abc"])
print("total", *counts())
"""


MODULE = compile_module_from_string(
    r"""
    #define PY_SSIZE_T_CLEAN
    #include <Python.h>
    #include <stdatomic.h>
    #include <string.h>
    #include <stdlib.h>
    #include <sys/mman.h>
    #include <unistd.h>

    /* Borrowed pointers kept across calls (no reference held by C). */
    static PyObject *kept_item = NULL;
    static const char *kept_utf8 = NULL;
    static Py_ssize_t kept_utf8_len = 0;
    static const void *kept_data = NULL;
    static char expected_utf8[256];

    /* Makes a str from UTF-8 bytes in C, stores it into 'owner' (a list: appended; a dict:
       value of key "k"), drops C's reference and keeps borrowed pointers to the item, its UTF-8
       form and its characters. Returns None: after this call nothing but 'owner' references it. */
    static PyObject* make_and_borrow(PyObject *self, PyObject *args) {
        PyObject *owner;
        const char *bytes;
        Py_ssize_t n;
        if (!PyArg_ParseTuple(args, "Oy#", &owner, &bytes, &n)) {
            return NULL;
        }
        if (n >= (Py_ssize_t) sizeof(expected_utf8)) {
            PyErr_SetString(PyExc_ValueError, "too long");
            return NULL;
        }
        PyObject *s = PyUnicode_FromStringAndSize(bytes, n);
        if (s == NULL) {
            return NULL;
        }
        int r = PyList_Check(owner) ? PyList_Append(owner, s) : PyDict_SetItemString(owner, "k", s);
        Py_DECREF(s);
        if (r < 0) {
            return NULL;
        }
        kept_item = s; /* borrowed: owner keeps it */
        kept_utf8 = PyUnicode_AsUTF8AndSize(s, &kept_utf8_len);
        if (kept_utf8 == NULL) {
            return NULL;
        }
        kept_data = PyUnicode_DATA(s);
        memcpy(expected_utf8, bytes, n);
        expected_utf8[n] = '\0';
        Py_RETURN_NONE;
    }

    /* Keeps borrowed pointers to the last item of a list that Python filled. */
    static PyObject* borrow_existing(PyObject *self, PyObject *owner) {
        PyObject *s = PyList_GetItem(owner, PyList_Size(owner) - 1);
        if (s == NULL) {
            return NULL;
        }
        kept_item = s;
        kept_utf8 = PyUnicode_AsUTF8AndSize(s, &kept_utf8_len);
        if (kept_utf8 == NULL) {
            return NULL;
        }
        if (kept_utf8_len >= (Py_ssize_t) sizeof(expected_utf8)) {
            PyErr_SetString(PyExc_ValueError, "too long");
            return NULL;
        }
        kept_data = PyUnicode_DATA(s);
        memcpy(expected_utf8, kept_utf8, kept_utf8_len);
        expected_utf8[kept_utf8_len] = '\0';
        Py_RETURN_NONE;
    }

    /* Creates and drops many strings (reuses freed native memory). */
    static PyObject* churn(PyObject *self, PyObject *arg) {
        long n = PyLong_AsLong(arg);
        for (long i = 0; i < n; i++) {
            char buf[64];
            int len = snprintf(buf, sizeof(buf), "churn-%ld-\xc3\xa9\xc3\xa9", i);
            PyObject *s = PyUnicode_FromStringAndSize(buf, len);
            if (s == NULL) {
                return NULL;
            }
            if (PyUnicode_AsUTF8AndSize(s, NULL) == NULL) {
                Py_DECREF(s);
                return NULL;
            }
            Py_DECREF(s);
        }
        Py_RETURN_NONE;
    }

    /* The borrowed pointers still show the string (the owner keeps it). */
    static PyObject* check_borrowed(PyObject *self, PyObject *owner) {
        PyObject *now = PyList_Check(owner) ? PyList_GetItem(owner, PyList_Size(owner) - 1) : PyDict_GetItemString(owner, "k");
        if (now == NULL) {
            if (!PyErr_Occurred()) {
                PyErr_SetString(PyExc_AssertionError, "item missing");
            }
            return NULL;
        }
        if (now != kept_item) {
            PyErr_SetString(PyExc_AssertionError, "the borrowed item pointer changed");
            return NULL;
        }
        if (!PyUnicode_CheckExact(kept_item)) {
            PyErr_SetString(PyExc_AssertionError, "the borrowed item is no longer a str");
            return NULL;
        }
        if (kept_utf8_len != (Py_ssize_t) strlen(expected_utf8) || memcmp(kept_utf8, expected_utf8, kept_utf8_len) != 0 || kept_utf8[kept_utf8_len] != '\0') {
            PyErr_SetString(PyExc_AssertionError, "the borrowed UTF-8 form changed");
            return NULL;
        }
        if (PyUnicode_DATA(kept_item) != kept_data) {
            PyErr_SetString(PyExc_AssertionError, "the character data moved");
            return NULL;
        }
        Py_ssize_t n2;
        const char *again = PyUnicode_AsUTF8AndSize(kept_item, &n2);
        if (again != kept_utf8 || n2 != kept_utf8_len) {
            PyErr_SetString(PyExc_AssertionError, "the UTF-8 form is not the cached one");
            return NULL;
        }
        return Py_NewRef(kept_item);
    }

    static PyObject* address(PyObject *self, PyObject *o) {
        return PyLong_FromVoidPtr(o);
    }

    /* A new str from UTF-8 bytes; C keeps an owned reference too ('held'). */
    static PyObject *held = NULL;
    static PyObject* make_and_hold(PyObject *self, PyObject *arg) {
        const char *b = PyBytes_AsString(arg);
        if (b == NULL) {
            return NULL;
        }
        PyObject *s = PyUnicode_FromStringAndSize(b, PyBytes_Size(arg));
        if (s == NULL) {
            return NULL;
        }
        Py_XSETREF(held, Py_NewRef(s));
        return s;
    }
    static PyObject* held_object(PyObject *self, PyObject *unused) {
        if (held == NULL) {
            Py_RETURN_NONE;
        }
        return Py_NewRef(held);
    }
    static PyObject* held_address(PyObject *self, PyObject *unused) {
        return PyLong_FromVoidPtr(held);
    }
    static PyObject* release(PyObject *self, PyObject *unused) {
        Py_CLEAR(held);
        Py_RETURN_NONE;
    }

    /* Creates n strings that only C sees and releases them. */
    static PyObject* c_only(PyObject *self, PyObject *arg) {
        long n = PyLong_AsLong(arg);
        long sum = 0;
        for (long i = 0; i < n; i++) {
            char buf[32];
            int len = snprintf(buf, sizeof(buf), "c-only-%ld", i);
            PyObject *s = PyUnicode_FromStringAndSize(buf, len);
            if (s == NULL) {
                return NULL;
            }
            sum += PyUnicode_GET_LENGTH(s) + PyUnicode_KIND(s);
            PyObject *t = PyUnicode_New(3, 0x10000);
            if (t == NULL) {
                Py_DECREF(s);
                return NULL;
            }
            PyUnicode_WRITE(PyUnicode_4BYTE_KIND, PyUnicode_DATA(t), 0, 0x10000);
            PyUnicode_WRITE(PyUnicode_4BYTE_KIND, PyUnicode_DATA(t), 1, 'x');
            PyUnicode_WRITE(PyUnicode_4BYTE_KIND, PyUnicode_DATA(t), 2, 0x10ffff);
            sum += PyUnicode_READ_CHAR(t, 2) == 0x10ffff;
            Py_DECREF(t);
            Py_DECREF(s);
        }
        return PyLong_FromLong(sum);
    }

    /* Values made by the constructors that create native strings. */
    static PyObject* constructors(PyObject *self, PyObject *unused) {
        static const Py_UCS2 ucs2[] = {'a', 0x100, 0x3b1};
        static const Py_UCS2 ucs2_narrow[] = {'a', 'b', 0xe9};
        static const Py_UCS4 ucs4[] = {'a', 0x1f600};
        PyObject *l = PyList_New(0);
        PyObject *items[] = {
            PyUnicode_FromStringAndSize("ascii", 5),
            PyUnicode_FromStringAndSize("caf\xc3\xa9", 5),
            PyUnicode_FromStringAndSize("\xce\xb1\xce\xb2", 4),
            PyUnicode_FromStringAndSize("\xf0\x9f\x98\x80!", 5),
            PyUnicode_FromStringAndSize("a\0b", 3),
            PyUnicode_FromString("from string \xe2\x82\xac"),
            PyUnicode_DecodeUTF8("decoded", 7, NULL),
            PyUnicode_DecodeUTF8("bad \xff here", 10, "replace"),
            PyUnicode_DecodeASCII("plain", 5, "strict"),
            PyUnicode_DecodeLatin1("\xe9t\xe9", 3, NULL),
            PyUnicode_Decode("x\xc3\xa9", 3, "UTF_8", NULL),
            PyUnicode_Decode("x\xe9", 2, "latin-1", NULL),
            PyUnicode_Decode("xy", 2, "ascii", NULL),
            PyUnicode_FromKindAndData(PyUnicode_2BYTE_KIND, ucs2, 3),
            PyUnicode_FromKindAndData(PyUnicode_2BYTE_KIND, ucs2_narrow, 3),
            PyUnicode_FromKindAndData(PyUnicode_4BYTE_KIND, ucs4, 2),
            PyUnicode_FromOrdinal(0x263a),
            PyUnicode_FromStringAndSize("", 0),
        };
        for (size_t i = 0; i < sizeof(items) / sizeof(items[0]); i++) {
            if (items[i] == NULL || PyList_Append(l, items[i]) < 0) {
                return NULL;
            }
            Py_DECREF(items[i]);
        }
        return l;
    }

    /* kind, length, is_ascii, data == UTF-8 for an ASCII string */
    static PyObject* describe(PyObject *self, PyObject *s) {
        Py_ssize_t n;
        const char *u = PyUnicode_AsUTF8AndSize(s, &n);
        if (u == NULL) {
            return NULL;
        }
        return Py_BuildValue("iniy#", (int) PyUnicode_KIND(s), PyUnicode_GET_LENGTH(s), (int) PyUnicode_IS_ASCII(s), u, n);
    }

    static PyObject* decode_utf8(PyObject *self, PyObject *arg) {
        return PyUnicode_DecodeUTF8(PyBytes_AsString(arg), PyBytes_Size(arg), NULL);
    }

    /* A 2-byte string holding a lone surrogate, made with PyUnicode_New and PyUnicode_WRITE. */
    static PyObject* lone_surrogate(PyObject *self, PyObject *unused) {
        PyObject *s = PyUnicode_New(2, 0xffff);
        if (s == NULL) {
            return NULL;
        }
        PyUnicode_WRITE(PyUnicode_2BYTE_KIND, PyUnicode_DATA(s), 0, 'a');
        PyUnicode_WRITE(PyUnicode_2BYTE_KIND, PyUnicode_DATA(s), 1, 0xd800);
        return s;
    }
    static PyObject* as_utf8(PyObject *self, PyObject *s) {
        Py_ssize_t n;
        const char *u = PyUnicode_AsUTF8AndSize(s, &n);
        if (u == NULL) {
            return NULL;
        }
        return PyBytes_FromStringAndSize(u, n);
    }

    /* PyUnicode_New, written in place, shrunk and grown with PyUnicode_Resize while under construction. */
    static PyObject* build_with_resize(PyObject *self, PyObject *unused) {
        PyObject *s = PyUnicode_New(10, 127);
        if (s == NULL) {
            return NULL;
        }
        memcpy(PyUnicode_DATA(s), "abcdefghij", 10);
        void *before = s;
        if (PyUnicode_Resize(&s, 4) < 0) {
            return NULL;
        }
        if (PyUnicode_GET_LENGTH(s) != 4) {
            PyErr_SetString(PyExc_AssertionError, "length after shrinking");
            return NULL;
        }
        if (PyUnicode_Resize(&s, 7) < 0) {
            return NULL;
        }
        memcpy((char *) PyUnicode_DATA(s) + 4, "xyz", 3);
        PyObject *t = PyUnicode_New(3, 0x3b1);
        if (t == NULL) {
            return NULL;
        }
        PyUnicode_WRITE(PyUnicode_2BYTE_KIND, PyUnicode_DATA(t), 0, 0x3b1);
        PyUnicode_WRITE(PyUnicode_2BYTE_KIND, PyUnicode_DATA(t), 1, 0x3b2);
        PyUnicode_WRITE(PyUnicode_2BYTE_KIND, PyUnicode_DATA(t), 2, 0x3b3);
        if (PyUnicode_Resize(&t, 2) < 0) {
            return NULL;
        }
        PyObject *e = PyUnicode_New(5, 127);
        if (e == NULL) {
            return NULL;
        }
        memcpy(PyUnicode_DATA(e), "zzzzz", 5);
        if (PyUnicode_Resize(&e, 0) < 0) {
            return NULL;
        }
        return Py_BuildValue("NNNi", s, t, e, before != (void *) s);
    }

    /* Resizes a string the caller also references (not modifiable): makes a copy. */
    static PyObject* resize_shared(PyObject *self, PyObject *s) {
        PyObject *r = Py_NewRef(s);
        if (PyUnicode_Resize(&r, 2) < 0) {
            Py_DECREF(r);
            return NULL;
        }
        return Py_BuildValue("Ni", r, r != s);
    }

    static PyObject* intern_new(PyObject *self, PyObject *arg) {
        PyObject *s = PyUnicode_FromStringAndSize(PyBytes_AsString(arg), PyBytes_Size(arg));
        if (s == NULL) {
            return NULL;
        }
        PyUnicode_InternInPlace(&s);
        return s;
    }

    /* A thread that holds the only reference and reads the characters without the GIL. */
    static atomic_int wait_started = 0;
    static atomic_int wait_stop = 0;
    static PyObject* read_without_gil(PyObject *self, PyObject *arg) {
        PyObject *s = PyUnicode_FromStringAndSize(PyBytes_AsString(arg), PyBytes_Size(arg));
        if (s == NULL) {
            return NULL;
        }
        /* give it a peer, then let Python drop the peer: only C's reference keeps it */
        PyObject *r0 = PyObject_Repr(s);
        Py_XDECREF(r0);
        Py_ssize_t n;
        const char *u = PyUnicode_AsUTF8AndSize(s, &n);
        char copy[256];
        if (u == NULL || n >= (Py_ssize_t) sizeof(copy)) {
            Py_DECREF(s);
            return NULL;
        }
        memcpy(copy, u, n);
        long changed = 0;
        Py_BEGIN_ALLOW_THREADS
        atomic_store(&wait_started, 1);
        while (!atomic_load(&wait_stop)) {
            if (memcmp(u, copy, n) != 0) {
                changed++;
            }
        }
        Py_END_ALLOW_THREADS
        PyObject *r = Py_BuildValue("Ol", s, changed);
        Py_DECREF(s);
        return r;
    }
    /* Replaces the Nones of a list with strings made in C, stored straight into its native item
       array. */
    static PyObject* fill_list_in_c(PyObject *self, PyObject *l) {
        PyObject **items = PySequence_Fast_ITEMS(l);
        Py_ssize_t n = PyList_GET_SIZE(l);
        for (Py_ssize_t i = 0; i < n; i++) {
            if (items[i] != Py_None) {
                continue;
            }
            char buf[32];
            int len = snprintf(buf, sizeof(buf), "slot-%ld", (long) i);
            PyObject *s = PyUnicode_FromStringAndSize(buf, len);
            if (s == NULL) {
                return NULL;
            }
            PyObject *old = items[i];
            PyList_SET_ITEM(l, i, s);
            Py_XDECREF(old);
        }
        Py_RETURN_NONE;
    }
    /* A tuple of n strings made in C (PyTuple_SET_ITEM). */
    static PyObject* tuple_of_strings(PyObject *self, PyObject *arg) {
        long n = PyLong_AsLong(arg);
        PyObject *t = PyTuple_New(n);
        if (t == NULL) {
            return NULL;
        }
        for (long i = 0; i < n; i++) {
            char buf[32];
            int len = snprintf(buf, sizeof(buf), "item-%ld", i);
            PyObject *s = PyUnicode_FromStringAndSize(buf, len);
            if (s == NULL) {
                Py_DECREF(t);
                return NULL;
            }
            PyTuple_SET_ITEM(t, i, s);
        }
        return t;
    }

    /* hash computed by C for a string C made */
    static PyObject* c_hash(PyObject *self, PyObject *arg) {
        PyObject *s = PyUnicode_FromStringAndSize(PyBytes_AsString(arg), PyBytes_Size(arg));
        if (s == NULL) {
            return NULL;
        }
        Py_hash_t h = PyObject_Hash(s);
        Py_hash_t h2 = PyObject_Hash(s);
        PyObject *r = Py_BuildValue("nnO", h, h2, s);
        Py_DECREF(s);
        return r;
    }

    /* An ASCII string of n characters, made in C. */
    static PyObject* big(PyObject *self, PyObject *arg) {
        Py_ssize_t n = PyLong_AsSsize_t(arg);
        PyObject *s = PyUnicode_New(n, 127);
        if (s != NULL) {
            memset(PyUnicode_DATA(s), 'a', n);
        }
        return s;
    }

    static PyObject* wait_is_started(PyObject *self, PyObject *unused) {
        return PyBool_FromLong(atomic_load(&wait_started));
    }
    static PyObject* wait_finish(PyObject *self, PyObject *unused) {
        atomic_store(&wait_stop, 1);
        Py_RETURN_NONE;
    }
    static PyObject* wait_reset(PyObject *self, PyObject *unused) {
        atomic_store(&wait_started, 0);
        atomic_store(&wait_stop, 0);
        Py_RETURN_NONE;
    }

    /* PyUnicode_CHECK_INTERNED as C sees it */
    static PyObject* check_interned(PyObject *self, PyObject *s) {
        return PyLong_FromLong((long) PyUnicode_CHECK_INTERNED(s));
    }

    /* PyObject_Hash of an existing object */
    static PyObject* c_hash_of(PyObject *self, PyObject *s) {
        Py_hash_t h = PyObject_Hash(s);
        if (h == -1) {
            return NULL;
        }
        return PyLong_FromSsize_t(h);
    }

    /* PyUnicode_InternInPlace of a new reference to 'arg': returns what the caller's pointer holds
       afterwards, or None if it was set to NULL */
    static PyObject* intern_in_place(PyObject *self, PyObject *arg) {
        PyObject *p = Py_NewRef(arg);
        PyUnicode_InternInPlace(&p);
        if (p == NULL) {
            Py_RETURN_NONE;
        }
        return p;
    }

    /* Tries PyUnicode_Fill(s, 0, len, fill) on a string only C holds; returns 1 if it was done, 0
       if the string was refused (the error is cleared). */
    static int try_fill(PyObject *s, Py_UCS4 fill) {
        Py_ssize_t n = PyUnicode_Fill(s, 0, PyUnicode_GET_LENGTH(s), fill);
        if (n < 0) {
            PyErr_Clear();
            return 0;
        }
        return 1;
    }

    /* PyUnicode_New, then the length through PyObject_Size and PySequence_Size, then a fill:
       returns (size, sequence size, filled, string) */
    static PyObject* size_then_fill(PyObject *self, PyObject *unused) {
        PyObject *s = PyUnicode_New(3, 127);
        if (s == NULL) {
            return NULL;
        }
        memcpy(PyUnicode_DATA(s), "abc", 3);
        Py_ssize_t n1 = PyObject_Size(s);
        Py_ssize_t n2 = PySequence_Size(s);
        int filled = try_fill(s, 'z');
        return Py_BuildValue("nniN", n1, n2, filled, s);
    }

    /* PyUnicode_New, PyObject_Hash, then a fill: returns (string, filled). If the fill was done,
       the string reads "zzz" and Python's hash must be that of "zzz". */
    static PyObject* hash_then_fill(PyObject *self, PyObject *unused) {
        PyObject *s = PyUnicode_New(3, 127);
        if (s == NULL) {
            return NULL;
        }
        memcpy(PyUnicode_DATA(s), "abc", 3);
        Py_hash_t h = PyObject_Hash(s);
        if (h == -1) {
            Py_DECREF(s);
            return NULL;
        }
        int filled = try_fill(s, 'z');
        return Py_BuildValue("Nin", s, filled, (Py_ssize_t) h);
    }

    /* A non-ASCII string whose UTF-8 form C asked for, then a fill: returns (string, filled, the
       UTF-8 form C reads afterwards). */
    static PyObject* utf8_then_fill(PyObject *self, PyObject *unused) {
        PyObject *s = PyUnicode_New(2, 0xff);
        if (s == NULL) {
            return NULL;
        }
        PyUnicode_WRITE(PyUnicode_1BYTE_KIND, PyUnicode_DATA(s), 0, 0xe9);
        PyUnicode_WRITE(PyUnicode_1BYTE_KIND, PyUnicode_DATA(s), 1, 0xe9);
        if (PyUnicode_AsUTF8(s) == NULL) {
            Py_DECREF(s);
            return NULL;
        }
        int filled = try_fill(s, 0xe0);
        Py_ssize_t n;
        const char *u = PyUnicode_AsUTF8AndSize(s, &n);
        if (u == NULL) {
            Py_DECREF(s);
            return NULL;
        }
        return Py_BuildValue("Niy#", s, filled, u, n);
    }

    /* Calls the constructor 'which' on 8 ASCII bytes that end where an inaccessible page begins,
       with the length 'size' (one no string can have): it must raise MemoryError without reading
       past the 8 bytes, as CPython's decoders do (they allocate first). Reading more faults. */
    static PyObject* past_the_end(PyObject *self, PyObject *args) {
        const char *which;
        Py_ssize_t size;
        if (!PyArg_ParseTuple(args, "sn", &which, &size)) {
            return NULL;
        }
        long page = sysconf(_SC_PAGESIZE);
        char *m = mmap(NULL, 2 * (size_t) page, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0);
        if (m == MAP_FAILED) {
            return PyErr_SetFromErrno(PyExc_OSError);
        }
        if (mprotect(m + page, (size_t) page, PROT_NONE) != 0) {
            munmap(m, 2 * (size_t) page);
            return PyErr_SetFromErrno(PyExc_OSError);
        }
        char *p = m + page - 8;
        memcpy(p, "abcdefgh", 8);
        PyObject *r;
        if (strcmp(which, "fromstringandsize") == 0) {
            r = PyUnicode_FromStringAndSize(p, size);
        } else if (strcmp(which, "utf8") == 0) {
            r = PyUnicode_DecodeUTF8(p, size, NULL);
        } else if (strcmp(which, "ascii") == 0) {
            r = PyUnicode_DecodeASCII(p, size, NULL);
        } else if (strcmp(which, "decode_ascii") == 0) {
            r = PyUnicode_Decode(p, size, "ascii", NULL);
        } else {
            r = PyUnicode_FromKindAndData(atoi(which), p, size);
        }
        munmap(m, 2 * (size_t) page);
        return r;
    }

    static PyMethodDef methods[] = {
        {"past_the_end", past_the_end, METH_VARARGS, NULL},
        {"make_and_borrow", make_and_borrow, METH_VARARGS, NULL},
        {"churn", churn, METH_O, NULL},
        {"borrow_existing", borrow_existing, METH_O, NULL},
        {"check_borrowed", check_borrowed, METH_O, NULL},
        {"address", address, METH_O, NULL},
        {"make_and_hold", make_and_hold, METH_O, NULL},
        {"fill_list_in_c", fill_list_in_c, METH_O, NULL},
        {"held_object", held_object, METH_NOARGS, NULL},
        {"held_address", held_address, METH_NOARGS, NULL},
        {"release", release, METH_NOARGS, NULL},
        {"c_only", c_only, METH_O, NULL},
        {"constructors", constructors, METH_NOARGS, NULL},
        {"describe", describe, METH_O, NULL},
        {"decode_utf8", decode_utf8, METH_O, NULL},
        {"lone_surrogate", lone_surrogate, METH_NOARGS, NULL},
        {"as_utf8", as_utf8, METH_O, NULL},
        {"build_with_resize", build_with_resize, METH_NOARGS, NULL},
        {"resize_shared", resize_shared, METH_O, NULL},
        {"intern_new", intern_new, METH_O, NULL},
        {"read_without_gil", read_without_gil, METH_O, NULL},
        {"big", big, METH_O, NULL},
        {"tuple_of_strings", tuple_of_strings, METH_O, NULL},
        {"c_hash", c_hash, METH_O, NULL},
        {"wait_is_started", wait_is_started, METH_NOARGS, NULL},
        {"wait_finish", wait_finish, METH_NOARGS, NULL},
        {"wait_reset", wait_reset, METH_NOARGS, NULL},
        {"check_interned", check_interned, METH_O, NULL},
        {"c_hash_of", c_hash_of, METH_O, NULL},
        {"intern_in_place", intern_in_place, METH_O, NULL},
        {"size_then_fill", size_then_fill, METH_NOARGS, NULL},
        {"hash_then_fill", hash_then_fill, METH_NOARGS, NULL},
        {"utf8_then_fill", utf8_then_fill, METH_NOARGS, NULL},
        {NULL, NULL, 0, NULL}
    };
    static struct PyModuleDef moduledef = {PyModuleDef_HEAD_INIT, "test_native_strings", NULL, -1, methods};
    PyMODINIT_FUNC PyInit_test_native_strings(void) {
        return PyModule_Create(&moduledef);
    }
    """,
    "test_native_strings",
)


class TestNativeStrings(unittest.TestCase):

    def test_constructors(self):
        expected = ["ascii", "café", "αβ", "\U0001f600!", "a\0b", "from string €", "decoded",
                    "bad � here", "plain", "été", "xé", "xé", "xy", "aĀα", "abé",
                    "a\U0001f600", "☺", ""]
        got = MODULE.constructors()
        self.assertEqual(got, expected)
        for s, e in zip(got, expected):
            self.assertIs(type(s), str)
            kind = 1 if max(map(ord, e), default=0) < 256 else 2 if max(map(ord, e)) < 65536 else 4
            self.assertEqual(MODULE.describe(s), (kind, len(e), int(e.isascii()), e.encode("utf-8")), e)
            # hash and equality agree with a string Python made
            py = "".join(list(e))
            self.assertEqual(hash(s), hash(py))
            self.assertEqual({py: 1}[s], 1)
            self.assertEqual({s: 2}[py], 2)

    def test_invalid_utf8_raises_as_before(self):
        for bad in (b"\xff", b"a\xc3", b"\xed\xa0\x80", b"\xc0\x80", b"\xf4\x90\x80\x80"):
            with self.assertRaises(UnicodeDecodeError):
                MODULE.decode_utf8(bad)

    def test_length_no_string_can_have_raises_before_reading(self):
        # PyUnicode_FromStringAndSize(b'abc', PY_SSIZE_T_MAX) (test_capi.test_unicode) used to scan
        # the input for its length first and run off the end of the buffer
        constructors = ["fromstringandsize", "utf8", "ascii", "decode_ascii"]
        if GRAALPYTHON:
            # CPython's PyUnicode_FromKindAndData looks for the largest character first
            constructors += ["1", "2", "4"]
        for which in constructors:
            for size in (sys.maxsize, 2**31):
                with self.assertRaises(MemoryError, msg=(which, size)):
                    MODULE.past_the_end(which, size)
        # the bound itself does not hide valid input: a length the buffer has still works
        self.assertEqual(MODULE.past_the_end("utf8", 8), "abcdefgh")

    def test_lone_surrogate(self):
        s = MODULE.lone_surrogate()
        self.assertEqual(len(s), 2)
        self.assertEqual(s, "a\ud800")
        with self.assertRaises(UnicodeEncodeError):
            MODULE.as_utf8(s)
        self.assertEqual(MODULE.as_utf8("ok é"), "ok é".encode())

    def test_borrowed_pointers_valid_after_the_call_returned(self):
        # The string is owned only by a Python list or dict once make_and_borrow returned; C keeps a
        # borrowed item pointer, the borrowed UTF-8 form and the character pointer. They must stay
        # valid across collections and while many other strings are created and freed, for as long
        # as the owner lives (an earlier design freed such strings when the outermost C call returned).
        for owner_factory in (list, dict):
            for text in ("ascii only text", "café αβγ", "smile \U0001f600"):
                owner = owner_factory()
                MODULE.make_and_borrow(owner, text.encode("utf-8"))
                for _ in range(3):
                    MODULE.churn(20_000)
                    _collect_both(1)
                    s = MODULE.check_borrowed(owner)
                    self.assertEqual(s, text)
                del s

    def test_python_created_string_seen_by_c(self):
        texts = ["".join(["python ", "made"]), "".join(["caf", "\u00e9 ", "\u03b1"]), "".join(["x", "\U0001f600"])]
        for text in texts:
            kind = 1 if max(map(ord, text)) < 256 else 2 if max(map(ord, text)) < 65536 else 4
            self.assertEqual(MODULE.describe(text), (kind, len(text), int(text.isascii()), text.encode("utf-8")))
            # Borrowed pointers into a string a list owns stay valid. (A str Python made may be passed
            # to C as a new object at each call, so its address across calls is not compared here;
            # that is so with or without native strings.)
            owner = [text]
            MODULE.borrow_existing(owner)
            for _ in range(2):
                MODULE.churn(10_000)
                _collect_both(1)
                self.assertEqual(MODULE.check_borrowed(owner), text)

    def test_identity_across_exposures(self):
        s = MODULE.make_and_hold("held é".encode())
        first = MODULE.address(s)
        self.assertEqual(MODULE.held_address(), first)
        self.assertIs(MODULE.held_object(), s)
        _collect_both()
        self.assertEqual(MODULE.address(s), first)
        self.assertIs(MODULE.held_object(), s)
        lst = [s]
        self.assertEqual(MODULE.address(lst[0]), first)
        MODULE.release()
        _collect_both()
        # only Python holds it now
        self.assertEqual(MODULE.address(s), first)
        self.assertEqual(s, "held é")

    def test_held_only_by_c_keeps_identity(self):
        s = MODULE.make_and_hold(b"only c")
        first = MODULE.address(s)
        del s
        _collect_both()
        again = MODULE.held_object()
        self.assertEqual(again, "only c")
        self.assertEqual(MODULE.address(again), first)
        MODULE.release()

    def test_kept_only_by_python_after_c_dropped_it(self):
        s = MODULE.make_and_hold("python keeps α".encode())
        MODULE.release()
        junk = [MODULE.make_and_hold(b"x" * 10) for _ in range(1000)]
        MODULE.release()
        del junk
        _collect_both()
        self.assertEqual(s, "python keeps α")
        self.assertEqual(MODULE.describe(s), (2, 14, 0, "python keeps α".encode()))

    def test_c_only_strings_freed_without_java_object(self):
        # the counts (no Java object created) are checked by test_counts
        self.assertEqual(MODULE.c_only(10_000), sum(len("c-only-%d" % i) + 1 + 1 for i in range(10_000)))

    def test_resize_during_construction(self):
        s, t, e, moved = MODULE.build_with_resize()
        self.assertEqual(s, "abcdxyz")
        self.assertEqual(t, "αβ")
        self.assertEqual(e, "")
        # a string that is shared (Python holds it) is copied, the original stays
        orig = MODULE.decode_utf8(b"shared")
        r, copied = MODULE.resize_shared(orig)
        self.assertEqual(r, "sh")
        self.assertTrue(copied)
        self.assertEqual(orig, "shared")

    def test_interning(self):
        # PyUnicode_InternInPlace of two equal strings C made gives one object, which C sees as
        # interned. (CPython also makes it identical to sys.intern of an equal string Python made;
        # GraalPy does not, with or without native strings.)
        a = MODULE.intern_new(b"native interned name")
        b = MODULE.intern_new(b"native interned name")
        self.assertEqual(a, "native interned name")
        self.assertIs(a, b)
        self.assertNotEqual(MODULE.check_interned(a), 0)

    def test_sys_intern_seen_by_c(self):
        # sys.intern of a string C made and Python never read: C sees it as interned afterwards (a
        # native string; the strings of the handle table keep the state C asked for first, as before)
        if not _uses_handle_stubs():
            self.skipTest("no native strings here")
        s = MODULE.decode_utf8(b"interned by python")
        self.assertEqual(MODULE.check_interned(s), 0)
        self.assertIs(sys.intern(s), s)
        self.assertNotEqual(MODULE.check_interned(s), 0)
        self.assertEqual(s, "interned by python")

    def test_intern_in_place_keeps_a_subclass(self):
        # PyUnicode_InternInPlace of a str subclass does not intern it and leaves the caller's
        # reference in place (as CPython)
        class S(str):
            pass
        x = S("subclass")
        self.assertIs(MODULE.intern_in_place(x), x)
        s = MODULE.decode_utf8(b"exact")
        self.assertEqual(MODULE.intern_in_place(s), "exact")

    def test_tuple_items_dropped_unread_are_freed(self):
        # strings in a tuple's native item array that Python never reads: freed with the tuple, by C
        # (counted by test_counts)
        t = MODULE.tuple_of_strings(1000)
        self.assertEqual(len(t), 1000)
        self.assertEqual(t[999], "item-999")
        del t
        _collect_both()

    def test_hash_computed_in_c_equals_python_hash(self):
        texts = ("", "a", "key", "caf\u00e9", "\u03b1\u03b2\u03b3 kind 2", "x\U0001f600 kind 4", "\0nul", "z" * 1000)
        for text in texts:
            # C hashes first (twice: cached), Python hashes before it reads the text
            h, h2, s = MODULE.c_hash(text.encode("utf-8"))
            self.assertEqual(h, h2)
            self.assertEqual(hash(s), h, text)
            self.assertEqual(h, hash(text), text)
            self.assertEqual(s, text)
            self.assertEqual(hash(s), hash(text))
            self.assertEqual({text: 1}[s], 1)
        for text in texts:
            # Python hashes first, before it reads the text; then C
            s = MODULE.decode_utf8(text.encode("utf-8"))
            h = hash(s)
            self.assertEqual(MODULE.c_hash_of(s), h, text)
            self.assertEqual(h, hash(text), text)
            self.assertEqual(s, text)
            self.assertEqual(hash(s), h)
            self.assertEqual(MODULE.c_hash_of(s), h)

    def test_length_query_keeps_string_writable(self):
        # PyObject_Size / PySequence_Size of a string under construction do not stop C from filling it
        n1, n2, filled, s = MODULE.size_then_fill()
        self.assertEqual((n1, n2), (3, 3))
        if _uses_handle_stubs():
            self.assertEqual(filled, 1)
        self.assertEqual(s, "zzz" if filled else "abc")

    def test_hash_then_write(self):
        # C already has the hash of "abc": a checked write after PyObject_Hash is refused, and text and
        # hash stay those of the original
        s, filled, h = MODULE.hash_then_fill()
        self.assertEqual(filled, 0)
        self.assertEqual(s, "abc")
        self.assertEqual(hash(s), h)
        self.assertEqual(h, hash("".join(list("abc"))))

    def test_write_after_utf8_form(self):
        # the UTF-8 form C got stays the characters' UTF-8 form after a checked write
        s, filled, u = MODULE.utf8_then_fill()
        self.assertEqual(u, s.encode("utf-8"))
        self.assertEqual(s, "\u00e0\u00e0" if filled else "\u00e9\u00e9")

    def test_memory_of_dead_strings_is_reclaimed_under_native_memory_pressure(self):
        # 100 strings of 1 MiB made in C, each seen by Python and dropped, with at most 32 MiB of native
        # memory: the collections forced by the native memory limit must free the dead ones.
        import os
        import subprocess
        script = (
            "import sys; sys.path.insert(0, %r); import test_native_strings as m\n"
            "for i in range(100):\n"
            "    s = m.big(1 << 20)\n"
            "    assert len(s) == 1 << 20 and s[-1] == 'a'\n"
            "    del s\n"
            "print('done')\n" % os.path.dirname(MODULE.__file__))
        args = [sys.executable]
        if GRAALPYTHON:
            args += ["--experimental-options", "--python.InitialNativeMemory=16777216", "--python.MaxNativeMemory=33554432"]
        r = subprocess.run(args + ["-c", script], capture_output=True, text=True, timeout=600)
        self.assertEqual(r.returncode, 0, r.stderr[-2000:])
        self.assertIn("done", r.stdout)

    def test_counts(self):
        # The counters run only with --python.CApiGCStats; zero counts where native strings are used
        # are a failure, not a skip.
        if not _uses_handle_stubs():
            self.skipTest("no handle stubs here: C creates no native strings")
        import os
        import subprocess
        args = [sys.executable, "--experimental-options", "--python.EnableDebuggingBuiltins", "--python.CApiGCStats=true",
                "-c", COUNTED_STEPS % os.path.dirname(MODULE.__file__)]
        r = subprocess.run(args, capture_output=True, text=True, timeout=600)
        self.assertEqual(r.returncode, 0, r.stderr[-2000:])
        d = {line.split()[0]: [int(x) for x in line.split()[1:]] for line in r.stdout.splitlines() if line.strip()}
        self.assertEqual(set(d), {"c_only", "resize", "tuple_made", "tuple_freed", "hash", "c_hash", "read", "kept", "python", "total"}, r.stdout)
        # C-only strings: made and freed in C, no Java object, nothing went to Java
        c = d["c_only"]
        self.assertGreaterEqual(c[UTF8], 10_000)
        self.assertGreaterEqual(c[NEW], 10_000)
        self.assertGreaterEqual(c[FREED_BY_C], 20_000)
        self.assertEqual(c[PEERS], 0)
        self.assertEqual(c[FALLBACK], 0)
        self.assertGreaterEqual(d["resize"][RESIZED], 3)
        # tuple items Python never read: no Java object for them, freed by C with the tuple
        made, freed = d["tuple_made"], d["tuple_freed"]
        self.assertGreaterEqual(made[UTF8], 1000)
        self.assertEqual(made[PEERS], 0)
        self.assertGreaterEqual(made[FREED_BY_C] + freed[FREED_BY_C], 1000)
        # hashing in Java and in C does not copy the characters; the first text read does
        self.assertGreaterEqual(d["hash"][PEERS], 100)
        self.assertEqual(d["hash"][MATERIALIZED], 0)
        self.assertGreaterEqual(d["c_hash"][PEERS], 100)
        self.assertEqual(d["c_hash"][MATERIALIZED], 0)
        self.assertGreaterEqual(d["read"][MATERIALIZED], 200)
        # 1000 strings whose peers died (Python saw them): freed after the peers died, none kept
        k = d["kept"]
        self.assertGreaterEqual(k[PEERS], 1000)
        self.assertGreaterEqual(k[FREED_IN_DRAIN], 1000)
        self.assertEqual(k[KEPT], 0)
        self.assertGreaterEqual(d["python"][FROM_PYTHON], 3)

    def test_finalization_frees_native_strings(self):
        # At C API finalization every native string loses its peer: live peers copy their characters,
        # strings that only a (live or dead) peer or a native array owned by Java held are freed, and
        # a string C still holds stays for C. With --python.CApiGCStats finalization prints how many peers it detached, how many
        # dead peers' strings were still pending, and C's counter of allocated native strings. The
        # same script runs twice, with this test's strings and without them: start-up strings count
        # the same in both runs, so the differences are this test's strings alone.
        if not _uses_handle_stubs():
            self.skipTest("no handle stubs here: C creates no native strings")
        import os
        import subprocess
        script = (
            "import sys; sys.path.insert(0, %r); import test_native_strings as m, __graalpython__\n"
            "n = int(sys.argv[1])\n"
            # one native string in both runs (native strings start with the first one), dropped
            "m.decode_utf8(b'first')\n"
            # start-up peers that already died are freed now, in both runs
            "__graalpython__.handle_stubs_collect(True)\n"
            "live = [m.decode_utf8(('live %%d \\u00e9' %% i).encode()) for i in range(n)]\n"
            "assert [m.as_utf8(s) for s in live[:n // 10]] == [s.encode() for s in live[:n // 10]]\n"
            "held = m.make_and_hold(b'held by C') if n else None\n"
            "dead = [m.decode_utf8(b'dead %%d' %% i) for i in range(n)]\n"
            "assert len(set(dead)) == n\n"
            # n strings that only the slots of a list's native item array hold (never read), next to
            # items of other kinds
            "lst = [None] * n + [7, 2.5, 'from python', object()]\n"
            "m.fill_list_in_c(lst)\n"
            "del dead\n"
            # the peers in 'dead' die, and nothing drains them before finalization
            "__graalpython__.handle_stubs_collect(False)\n" % os.path.dirname(MODULE.__file__))

        def finalization(n):
            args = [sys.executable, "--experimental-options", "--python.EnableDebuggingBuiltins", "--python.CApiGCStats=true",
                    "-c", script, str(n)]
            r = subprocess.run(args, capture_output=True, text=True, timeout=600)
            self.assertEqual(r.returncode, 0, r.stderr[-2000:])
            lines = [line for line in r.stderr.splitlines() if "finalization: nstrDetached=" in line]
            self.assertEqual(len(lines), 1, r.stderr[-2000:])
            return {k: int(v) for k, v in (f.split("=") for f in lines[0].split()[2:])}

        without = finalization(0)
        with_strings = finalization(1000)
        diff = {k: with_strings[k] - without[k] for k in without}
        self.assertEqual(with_strings["nstrNotCopied"], 0, with_strings)
        # the peers of the 1000 strings in 'live' and of the held one copied their characters
        self.assertEqual(diff["nstrDetached"], 1001, (without, with_strings))
        # the 1000 strings whose peers died were still pending, and finalization freed them
        self.assertEqual(diff["nstrDead"], 1000, (without, with_strings))
        # of this test's strings only the one C holds is still allocated: the items of 'lst' were freed
        # with the array
        self.assertEqual(diff["nstrLive"], 1, (without, with_strings))

    def test_thread_reads_characters_without_gil_during_collections(self):
        result = []
        errors = []

        def worker():
            try:
                result.append(MODULE.read_without_gil("no gil éé".encode()))
            except BaseException as e:
                errors.append(e)

        MODULE.wait_reset()
        t = threading.Thread(target=worker, daemon=True)
        t.start()
        try:
            deadline = time.monotonic() + 60
            while not MODULE.wait_is_started():
                self.assertTrue(t.is_alive() or MODULE.wait_is_started(), "the worker ended before it started waiting: %r" % errors)
                self.assertLess(time.monotonic(), deadline, "the worker did not start waiting")
                time.sleep(0.01)
            for _ in range(3):
                MODULE.churn(10_000)
                _collect_both(1)
        finally:
            MODULE.wait_finish()
            t.join(60)
        self.assertFalse(t.is_alive(), "the worker did not stop")
        self.assertEqual(errors, [])
        self.assertEqual(result, [("no gil éé", 0)])
