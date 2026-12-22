/* Copyright (c) 2021, 2026, Oracle and/or its affiliates.
 * Copyright (C) 1996-2021 Python Software Foundation
 *
 * Licensed under the PYTHON SOFTWARE FOUNDATION LICENSE VERSION 2
 */
/* Wrap void * pointers to be passed between C modules */

#include "Python.h"

#include "capi.h"


Py_LOCAL_SYMBOL PyTypeObject* getPyCapsuleTypeReference() {
	return &PyCapsule_Type;
}

GraalPy_CAPI_HELPER_SYMBOL void GraalPyPrivate_Capsule_CallDestructor(PyObject* capsule, PyCapsule_Destructor destructor) {
    destructor(capsule);
}

/* GraalPy: a capsule's cell holds its pointer and name (CellMirror.java). A NULL pointer (not written,
   or an invalid capsule), a name that does not match, a stub of the handle table or not a capsule at
   all: Java answers and raises the same errors as before. */
static inline int
graalpy_capsule_name_matches(const char *name1, const char *name2)
{
    /* if either is NULL, they're only the same if they're both NULL */
    if (!name1 || !name2) {
        return name1 == name2;
    }
    return !strcmp(name1, name2);
}

void *
PyCapsule_GetPointer(PyObject *o, const char *name)
{
    GraalPyVarObject *c = graalpy_cell_of_type(o, &PyCapsule_Type);
    if (c != NULL) {
        void *pointer = (void *) c->ob_size;
        if (pointer != NULL && graalpy_capsule_name_matches(name, (const char *) c->ob_item)) {
            return pointer;
        }
    }
    return GraalPyPrivate_Capsule_GetPointer(o, name);
}
