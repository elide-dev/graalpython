/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.oracle.graal.python.builtins.modules.cext;

import static com.oracle.graal.python.annotations.ArgDescriptor.CHAR_PTR;
import static com.oracle.graal.python.annotations.ArgDescriptor.Int;
import static com.oracle.graal.python.annotations.ArgDescriptor.PY_BUFFER_PTR;
import static com.oracle.graal.python.annotations.ArgDescriptor.PyObject;
import static com.oracle.graal.python.annotations.ArgDescriptor.Py_ssize_t;
import static com.oracle.graal.python.annotations.ArgDescriptor.Void;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.BufferError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.MemoryError;
import static com.oracle.graal.python.builtins.modules.cext.PythonCextBuiltins.CApiCallPath.Direct;
import static com.oracle.graal.python.builtins.modules.cext.PythonCextBuiltins.CApiCallPath.Ignored;
import static com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.writeIntField;
import static com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.writeLongField;
import static com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.writePtrField;
import static com.oracle.graal.python.runtime.nativeaccess.NativeMemory.NULLPTR;
import static com.oracle.graal.python.runtime.nativeaccess.NativeMemory.calloc;
import static com.oracle.graal.python.runtime.nativeaccess.NativeMemory.free;
import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;

import com.oracle.graal.python.builtins.modules.cext.PythonCextBuiltins.CApiBuiltin;
import com.oracle.graal.python.builtins.objects.array.ArrayNodes;
import com.oracle.graal.python.builtins.objects.array.PArray;
import com.oracle.graal.python.builtins.objects.buffer.BufferFlags;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.NativeToPythonInternalNode;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.NativeToPythonNode;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.PythonToNativeInternalNode;
import com.oracle.graal.python.builtins.objects.cext.capi.transitions.CApiTransitions.PythonToNativeNewRefNode;
import com.oracle.graal.python.builtins.objects.cext.structs.CFields;
import com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess;
import com.oracle.graal.python.builtins.objects.cext.structs.CStructAccess.WriteTruffleStringNode;
import com.oracle.graal.python.builtins.objects.type.TypeNodes;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.runtime.nativeaccess.NativeMemory;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.util.BufferFormat;
import com.oracle.graal.python.util.OverflowException;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.strings.TruffleString;

public final class PythonCextArrayBuiltins {

    @CApiBuiltin(ret = PyObject, args = {PyObject, Py_ssize_t, Int}, call = Ignored, retConversion = PythonToNativeNewRefNode.class, argConversions = {NativeToPythonNode.class, long.class,
                    int.class})
    static long GraalPyPrivate_Array_New(long clsPtr, long size, int typeCode) {
        Object cls = NativeToPythonInternalNode.executeUncached(clsPtr, false);
        TruffleString typeCodeString = TruffleString.fromCodePointUncached(typeCode, TS_ENCODING);
        BufferFormat format = BufferFormat.forArray(typeCodeString, TruffleString.CodePointLengthNode.getUncached(),
                        TruffleString.CodePointAtIndexUTF32Node.getUncached());
        try {
            PArray array = PFactory.createArray(cls, TypeNodes.GetInstanceShape.executeUncached(cls), typeCodeString, format, Math.toIntExact(size));
            return PythonToNativeInternalNode.executeUncached(array, true);
        } catch (ArithmeticException | OverflowException e) {
            throw PRaiseNode.raiseStatic(null, MemoryError);
        }
    }

    @CApiBuiltin(ret = Int, args = {PyObject}, call = Ignored, retConversion = int.class, argConversions = {long.class})
    static int GraalPyPrivate_Array_TypeCode(long arrayPtr) {
        return expectArray(arrayPtr, "GraalPyArray_GetDescriptor").getFormatString().codePointAtIndexUncached(0, TS_ENCODING);
    }

    /**
     * Graalpy-specific function implemented for Cython
     */
    @CApiBuiltin(ret = Int, args = {PyObject, Py_ssize_t}, call = Direct, retConversion = int.class, argConversions = {long.class, long.class})
    static int GraalPyArray_Resize(long arrayPtr, long newSize) {
        PArray array = expectArray(arrayPtr, "GraalPyArray_Resize");
        ArrayNodes.EnsureCapacityNode.executeUncached(array, (int) newSize);
        ArrayNodes.SetLengthNode.executeUncached(array, (int) newSize);
        return 0;
    }

    @CApiBuiltin(ret = CHAR_PTR, args = {PyObject}, call = Direct, retConversion = long.class, argConversions = {long.class})
    static long GraalPyArray_Data(long arrayPtr) {
        PArray array = expectArray(arrayPtr, "GraalPyArray_Data");
        if (array.getBytesLength() > 0) {
            return ArrayNodes.EnsureNativeStorageNode.executeUncached(array).getPtr();
        }
        return NULLPTR;
    }

    @CApiBuiltin(ret = Int, args = {PyObject, PY_BUFFER_PTR, Int}, call = Ignored, retConversion = int.class, argConversions = {long.class, long.class, int.class})
    static int GraalPyPrivate_Array_getbuffer(long arrayPtr, long pyBufferPtr, int flags) {
        if (pyBufferPtr == NULLPTR) {
            throw PRaiseNode.raiseStatic(null, BufferError, ErrorMessages.ARRAY_BUFFER_NULL_VIEW);
        }
        writePtrField(pyBufferPtr, CFields.Py_buffer__obj, NULLPTR);
        PArray array = expectArray(arrayPtr, "GraalPyPrivate_Array_getbuffer");
        long bufPtr = ArrayNodes.EnsureNativeStorageNode.executeUncached(array).getPtr();
        boolean requestsShape = (flags & BufferFlags.PyBUF_ND) == BufferFlags.PyBUF_ND;
        boolean requestsStrides = (flags & BufferFlags.PyBUF_STRIDES) == BufferFlags.PyBUF_STRIDES;
        TruffleString format = null;
        int formatLen = 0;
        // TODO wchar_t check
        TruffleString.Encoding formatEncoding = TruffleString.Encoding.US_ASCII;
        if ((flags & BufferFlags.PyBUF_FORMAT) == BufferFlags.PyBUF_FORMAT) {
            format = array.getFormatString().switchEncodingUncached(formatEncoding);
            formatLen = format.byteLength(formatEncoding);
        }
        /*
         * Shape, strides and format live in one allocation owned through 'internal', which only the
         * exporter uses. The release function frees that and never the shape, strides or format
         * pointers of the view: consumers may replace those (e.g. _testbuffer's slices do).
         */
        long internal = NULLPTR;
        long shapePtr = NULLPTR;
        long stridesPtr = NULLPTR;
        long formatPtr = NULLPTR;
        long objPtr;
        try {
            if (requestsShape || requestsStrides || format != null) {
                internal = calloc(2L * Long.BYTES + (format != null ? formatLen + 1 : 0));
                if (requestsShape) {
                    shapePtr = internal;
                    NativeMemory.writeLong(shapePtr, array.getLength());
                }
                if (requestsStrides) {
                    stridesPtr = internal + Long.BYTES;
                    NativeMemory.writeLong(stridesPtr, array.getFormat().bytesize);
                }
                if (format != null) {
                    formatPtr = internal + 2L * Long.BYTES;
                    WriteTruffleStringNode.writeUncached(formatPtr, format, formatEncoding);
                }
            }
            objPtr = PythonToNativeInternalNode.executeNewRefUncached(array);
        } catch (Throwable t) {
            // The export fails, so the release function will not run for it.
            free(internal);
            throw t;
        }
        writePtrField(pyBufferPtr, CFields.Py_buffer__buf, bufPtr);
        writePtrField(pyBufferPtr, CFields.Py_buffer__obj, objPtr);
        writeLongField(pyBufferPtr, CFields.Py_buffer__len, array.getBytesLength());
        writeIntField(pyBufferPtr, CFields.Py_buffer__readonly, 0);
        writeIntField(pyBufferPtr, CFields.Py_buffer__ndim, 1);
        writeLongField(pyBufferPtr, CFields.Py_buffer__itemsize, array.getFormat().bytesize);
        writePtrField(pyBufferPtr, CFields.Py_buffer__suboffsets, NULLPTR);
        writePtrField(pyBufferPtr, CFields.Py_buffer__shape, shapePtr);
        writePtrField(pyBufferPtr, CFields.Py_buffer__strides, stridesPtr);
        writePtrField(pyBufferPtr, CFields.Py_buffer__format, formatPtr);
        writePtrField(pyBufferPtr, CFields.Py_buffer__internal, internal);

        array.getExports().incrementAndGet();
        return 0;
    }

    @CApiBuiltin(ret = Void, args = {PyObject, PY_BUFFER_PTR}, call = Ignored, retConversion = void.class, argConversions = {long.class, long.class})
    static void GraalPyPrivate_Array_releasebuffer(long arrayPtr, long pyBufferPtr) {
        PArray array = expectArray(arrayPtr, "GraalPyPrivate_Array_releasebuffer");
        array.getExports().decrementAndGet();
        free(CStructAccess.readPtrField(pyBufferPtr, CFields.Py_buffer__internal));
    }

    private static PArray expectArray(long arrayPtr, String where) {
        Object obj = NativeToPythonInternalNode.executeUncached(arrayPtr, false);
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.UNLIKELY_PROBABILITY, !(obj instanceof PArray))) {
            throw PythonCextBuiltins.badInternalCall(where, "arrayPtr");
        }
        return (PArray) obj;
    }
}
