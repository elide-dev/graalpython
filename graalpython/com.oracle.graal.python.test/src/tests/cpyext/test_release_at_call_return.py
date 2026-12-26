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

import os
import subprocess
import sys
import textwrap

from . import GRAALPYTHON, compile_module_from_string

# --python.CApiReleaseAtCallReturn: the stub of a non-GC object that C created and handed to Java
# during a call is freed when the outermost call into C returns, if C holds no reference of its own.
# Runs in a subprocess with the option, and inspects the stubs with the debugging builtins.

MODULE = """
    #define PY_SSIZE_T_CLEAN
    #include <Python.h>
    #ifdef _WIN32
    #include <io.h>
    #define read _read
    #else
    #include <unistd.h>
    #endif

    static PyObject *kept;

    /* Appends n strs and n floats to the list without keeping a reference, then one str of which it
       keeps a reference in a static. */
    static int fill_list(PyObject *lst, int n) {
        for (int i = 0; i < n; i++) {
            PyObject *s = PyUnicode_FromFormat("item %d", i);
            if (s == NULL || PyList_Append(lst, s) < 0) {
                Py_XDECREF(s);
                return -1;
            }
            Py_DECREF(s);
            PyObject *f = PyFloat_FromDouble(i + 0.1);
            if (f == NULL || PyList_Append(lst, f) < 0) {
                Py_XDECREF(f);
                return -1;
            }
            Py_DECREF(f);
        }
        PyObject *k = PyUnicode_FromString("kept string");
        if (k == NULL || PyList_Append(lst, k) < 0) {
            Py_XDECREF(k);
            return -1;
        }
        Py_DECREF(k);
        /* owned again before the call returns */
        Py_XSETREF(kept, Py_NewRef(k));
        return 0;
    }

    static PyObject* fill(PyObject *self, PyObject *args) {
        PyObject *lst;
        int n;
        if (!PyArg_ParseTuple(args, "Oi", &lst, &n) || fill_list(lst, n) < 0) {
            return NULL;
        }
        Py_RETURN_NONE;
    }

    static PyObject* fill_then_raise(PyObject *self, PyObject *args) {
        PyObject *lst;
        int n;
        if (!PyArg_ParseTuple(args, "Oi", &lst, &n) || fill_list(lst, n) < 0) {
            return NULL;
        }
        PyErr_SetString(PyExc_ValueError, "raised after filling");
        return NULL;
    }

    /* Gives a new str to the list, keeps only a borrowed pointer, calls back into Python (which may
       call fill and collect) and then uses the borrowed pointer: it must still be valid. */
    static PyObject* outer(PyObject *self, PyObject *args) {
        PyObject *lst, *callback;
        if (!PyArg_ParseTuple(args, "OO", &lst, &callback)) {
            return NULL;
        }
        PyObject *s = PyUnicode_FromString("outer string");
        if (s == NULL || PyList_Append(lst, s) < 0) {
            Py_XDECREF(s);
            return NULL;
        }
        Py_DECREF(s);
        PyObject *r = PyObject_CallNoArgs(callback);
        if (r == NULL) {
            return NULL;
        }
        Py_DECREF(r);
        return PyBool_FromLong(PyUnicode_CompareWithASCIIString(s, "outer string") == 0);
    }

    static PyObject* is_str(PyObject *self, PyObject *args) {
        PyObject *o;
        const char *expected;
        if (!PyArg_ParseTuple(args, "Os", &o, &expected)) {
            return NULL;
        }
        return PyBool_FromLong(PyUnicode_Check(o) && PyUnicode_CompareWithASCIIString(o, expected) == 0);
    }

    static PyObject* is_float(PyObject *self, PyObject *args) {
        PyObject *o;
        double expected;
        if (!PyArg_ParseTuple(args, "Od", &o, &expected)) {
            return NULL;
        }
        return PyBool_FromLong(PyFloat_Check(o) && PyFloat_AsDouble(o) == expected);
    }

    static PyObject* get_kept(PyObject *self, PyObject *unused) {
        return Py_NewRef(kept);
    }

    static PyObject *borrowed_item;

    /* Appends a new str, drops the own reference and borrows the item back from the list. */
    static PyObject* append_and_borrow(PyObject *self, PyObject *lst) {
        PyObject *s = PyUnicode_FromString("borrowed item");
        if (s == NULL || PyList_Append(lst, s) < 0) {
            Py_XDECREF(s);
            return NULL;
        }
        Py_DECREF(s);
        borrowed_item = PyList_GetItem(lst, PyList_GET_SIZE(lst) - 1);
        if (borrowed_item == NULL) {
            return NULL;
        }
        Py_RETURN_NONE;
    }

    /* Uses the pointer borrowed in an earlier call; the list still holds the object. */
    static PyObject* borrowed_is(PyObject *self, PyObject *args) {
        PyObject *o;
        const char *expected;
        if (!PyArg_ParseTuple(args, "Os", &o, &expected)) {
            return NULL;
        }
        return PyBool_FromLong(borrowed_item == o && PyUnicode_CompareWithASCIIString(borrowed_item, expected) == 0);
    }

    /* Calls back into Python, then waits for a byte on the file descriptor with the GIL released. */
    static PyObject* call_then_block(PyObject *self, PyObject *args) {
        PyObject *callback;
        int fd;
        char c;
        int n;
        if (!PyArg_ParseTuple(args, "Oi", &callback, &fd)) {
            return NULL;
        }
        PyObject *r = PyObject_CallNoArgs(callback);
        if (r == NULL) {
            return NULL;
        }
        Py_DECREF(r);
        Py_BEGIN_ALLOW_THREADS
        n = (int) read(fd, &c, 1);
        Py_END_ALLOW_THREADS
        if (n != 1) {
            return PyErr_SetFromErrno(PyExc_OSError);
        }
        Py_RETURN_NONE;
    }

    static PyMethodDef methods[] = {
        {"append_and_borrow", append_and_borrow, METH_O, ""},
        {"borrowed_is", borrowed_is, METH_VARARGS, ""},
        {"call_then_block", call_then_block, METH_VARARGS, ""},
        {"fill", fill, METH_VARARGS, ""},
        {"fill_then_raise", fill_then_raise, METH_VARARGS, ""},
        {"outer", outer, METH_VARARGS, ""},
        {"is_str", is_str, METH_VARARGS, ""},
        {"is_float", is_float, METH_VARARGS, ""},
        {"get_kept", get_kept, METH_NOARGS, ""},
        {NULL}
    };

    static PyModuleDef module_def = {
        PyModuleDef_HEAD_INIT, "release_at_call_return", "", -1, methods
    };

    PyMODINIT_FUNC PyInit_release_at_call_return(void) {
        return PyModule_Create(&module_def);
    }
"""

SCRIPT = """
    import gc
    import sys
    sys.path.insert(0, {module_dir!r})
    import release_at_call_return as m

    stub = __graalpython__.get_handle_table_id
    strong = __graalpython__.is_strong_handle_table_ref
    if stub(object()) == 0:
        # Pinned companions do not use the handle table.
        print("done")
        sys.exit(0)
    N = 50

    def check_values(lst, n=N, step=1):
        for i in range(0, n, step):
            assert m.is_str(lst[2 * i], "item %d" % i), lst[2 * i]
            assert m.is_float(lst[2 * i + 1], i + 0.1), lst[2 * i + 1]
        assert m.is_str(lst[2 * n], "kept string")
        assert m.get_kept() is lst[2 * n]

    def is_weak(x):
        return stub(x) > 0 and not strong(stub(x))

    # the stubs of the objects C created and gave away are gone when the call returns
    lst = []
    m.fill(lst, N)
    released = [x for x in lst[:2 * N] if stub(x) == -1]
    assert len(released) == 2 * N, ("not released", [x for x in lst[:2 * N] if stub(x) != -1])
    # C owns the last one again: its stub stays, strongly referenced
    assert stub(lst[2 * N]) > 0 and strong(stub(lst[2 * N]))
    ids = [id(x) for x in lst]
    # the objects live on in Java and get a new stub when they go to C again
    check_values(lst)
    gc.collect()
    check_values(lst)
    assert ids == [id(x) for x in lst]

    # an inner call's return releases nothing while an outer C frame is active
    lst = []
    inner = []
    def callback():
        m.fill(inner, N)
        assert all(stub(x) > 0 for x in inner), "released at the return of the inner call"
        assert stub(lst[0]) > 0
        gc.collect()
    assert m.outer(lst, callback), "borrowed pointer of the outer call is no longer valid"
    assert stub(lst[0]) == -1
    assert all(stub(x) == -1 for x in inner[:2 * N])
    check_values(inner)

    # the return with an exception set releases as well
    lst = []
    try:
        m.fill_then_raise(lst, N)
    except ValueError:
        pass
    else:
        raise AssertionError("no exception")
    assert all(stub(x) == -1 for x in lst[:2 * N])
    check_values(lst)

    # borrowed back from a managed list (PyList_GetItem): the stub stays, weak, as long as the list
    # holds the object, so the borrowed pointer stays valid after the call
    lst = []
    m.append_and_borrow(lst)
    assert is_weak(lst[0]), stub(lst[0])
    gc.collect()
    assert m.borrowed_is(lst[0], "borrowed item")

    # more than 262,144 recorded objects in one call: the excess objects get weak references
    lst = []
    m.fill(lst, 140000)
    stubs = [stub(x) for x in lst[:280000]]
    weak = sum(1 for i in stubs if i > 0 and not strong(i))
    assert weak == 280000 - 262144 and stubs.count(-1) == 262144, (weak, stubs.count(-1))
    check_values(lst, 140000, 997)
    del lst, stubs

    # another thread is inside C (GIL released): nothing is released, the objects get the weak
    # reference; once it has returned, releasing resumes
    import os
    import threading
    r, w = os.pipe()
    entered = threading.Event()
    t = threading.Thread(target=m.call_then_block, args=(entered.set, r))
    t.start()
    assert entered.wait(60)
    lst = []
    m.fill(lst, N)
    os.write(w, b"x")
    t.join()
    assert all(is_weak(x) for x in lst[:2 * N]), [stub(x) for x in lst[:2 * N]]
    check_values(lst)
    lst = []
    m.fill(lst, N)
    assert all(stub(x) == -1 for x in lst[:2 * N])
    print("done")
"""


def test_release_at_call_return():
    if not GRAALPYTHON or not sys.executable:
        return
    module = compile_module_from_string(MODULE, "release_at_call_return")
    script = textwrap.dedent(SCRIPT.format(module_dir=os.path.dirname(module.__file__)))
    args = [sys.executable, "--experimental-options=true", "--python.EnableDebuggingBuiltins",
            "--python.CApiReleaseAtCallReturn=true", "-c", script]
    proc = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if proc.returncode != 0 or "done" not in proc.stdout:
        stderr_tail = "\n".join(proc.stderr.splitlines()[-40:])
        raise AssertionError(f"process exited with {proc.returncode}\nstdout:\n{proc.stdout}\nstderr tail:\n{stderr_tail}")
