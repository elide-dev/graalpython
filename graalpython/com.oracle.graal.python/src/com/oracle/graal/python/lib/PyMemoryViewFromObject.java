/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.lib;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T___BUFFER__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T___RELEASE_BUFFER__;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.modules.pickle.PPickleBuffer;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.PythonAbstractObject;
import com.oracle.graal.python.builtins.objects.buffer.BufferFlags;
import com.oracle.graal.python.builtins.objects.buffer.PythonBufferAccessLibrary;
import com.oracle.graal.python.builtins.objects.cext.PythonNativeObject;
import com.oracle.graal.python.builtins.objects.cext.capi.CExtNodes;
import com.oracle.graal.python.builtins.objects.function.PBuiltinFunction;
import com.oracle.graal.python.builtins.objects.memoryview.BufferLifecycleManager;
import com.oracle.graal.python.builtins.objects.memoryview.CExtPyBuffer;
import com.oracle.graal.python.builtins.objects.memoryview.MemoryViewNodes;
import com.oracle.graal.python.builtins.objects.memoryview.NativeBufferLifecycleManager.NativeBufferLifecycleManagerFromSlot;
import com.oracle.graal.python.builtins.objects.memoryview.PMemoryView;
import com.oracle.graal.python.builtins.objects.memoryview.PythonBufferLifecycleManager;
import com.oracle.graal.python.builtins.objects.mmap.PMMap;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.HiddenAttr;
import com.oracle.graal.python.nodes.PNodeWithContext;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.attributes.LookupAttributeInMRONode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.call.special.CallBinaryMethodNode;
import com.oracle.graal.python.nodes.call.special.MaybeBindDescriptorNode;
import com.oracle.graal.python.nodes.object.GetClassNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.runtime.sequence.storage.NativeByteSequenceStorage;
import com.oracle.graal.python.util.BufferFormat;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.library.CachedLibrary;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.TruffleString;

@GenerateUncached
@GenerateInline(false)          // footprint reduction 48 -> 29
public abstract class PyMemoryViewFromObject extends PNodeWithContext {
    public final PMemoryView execute(VirtualFrame frame, Object object) {
        return executeWithFlags(frame, object, BufferFlags.PyBUF_FULL_RO);
    }

    public abstract PMemoryView executeWithFlags(VirtualFrame frame, Object object, int flags);

    @Specialization
    static PMemoryView fromMemoryView(VirtualFrame frame, PMemoryView object, int flags,
                    @Bind Node inliningTarget,
                    @Exclusive @Cached PyObjectGetBuffer getBuffer,
                    @Exclusive @Cached PRaiseNode raiseNode) {
        object.checkNotInReleaseCallback(inliningTarget, raiseNode);
        if (flags != BufferFlags.PyBUF_FULL_RO) {
            getBuffer.execute(frame, object, flags);
            object.getExports().decrementAndGet();
        }
        PythonContext context = PythonContext.get(inliningTarget);
        return PFactory.createMemoryView(context.getLanguage(inliningTarget), context, object.getLifecycleManager(), object.getBuffer(), object.getOwner(), object.getLength(),
                        object.isReadOnly(), object.getItemSize(), object.getFormat(), object.getFormatString(), object.getDimensions(),
                        object.getBufferPointer(), object.getOffset(), object.getBufferShape(), object.getBufferStrides(),
                        object.getBufferSuboffsets(), object.getFlags());
    }

    @Specialization
    static PMemoryView fromNative(VirtualFrame frame, PythonNativeObject object, int flags,
                    @Bind Node inliningTarget,
                    @Cached CExtNodes.CreateMemoryViewFromNativeNode fromNativeNode) {
        return fromNativeNode.execute(frame, inliningTarget, object, flags);
    }

    @Specialization
    static PMemoryView fromPickleBuffer(VirtualFrame frame, PPickleBuffer object, int flags,
                    @Bind Node inliningTarget,
                    @Shared @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                    @Cached PyMemoryViewFromObject recursive,
                    @Exclusive @Cached PRaiseNode raiseNode) {
        /*
         * PickleBuffer is just a buffer proxy for other objects, including native objects or other
         * memoryviews, we need to process the delegate recursively.
         */
        Object owner = null;
        if (object.getView() != null) {
            owner = bufferLib.getOwner(object.getView());
        }
        if (owner == null) {
            throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.OP_FORBIDDEN_ON_OBJECT, "PickleBuffer");
        }
        return recursive.executeWithFlags(frame, owner, flags);
    }

    @Specialization
    static PMemoryView fromMMap(VirtualFrame frame, PMMap object, int flags,
                    @Bind Node inliningTarget,
                    @Exclusive @Cached PyObjectGetBuffer getBuffer,
                    @Shared @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                    @Exclusive @Cached PRaiseNode raiseNode) {
        if (object.isClosed()) {
            throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.MMAP_CLOSED_OR_INVALID);
        }
        if (flags != BufferFlags.PyBUF_FULL_RO) {
            getBuffer.execute(frame, object, flags);
            object.getBufferLifecycle().decrementExports();
        }
        PythonContext context = PythonContext.get(inliningTarget);
        int length = bufferLib.getBufferLength(object);
        return PFactory.createMemoryView(context.getLanguage(inliningTarget), context, object.getBufferLifecycle(), object, object, length,
                        !object.isWriteable(), 1, BufferFormat.UINT_8, bufferLib.getFormatString(object), 1, 0, 0,
                        new int[]{length}, new int[]{1}, null, PMemoryView.FLAG_C | PMemoryView.FLAG_FORTRAN);
    }

    public static boolean hasCustomPep688(Object typeObj, LookupAttributeInMRONode.Dynamic lookupBuffer, LookupAttributeInMRONode.Dynamic lookupRelease) {
        if (typeObj instanceof PythonBuiltinClassType) {
            return false;
        }
        Object bufAttr = lookupBuffer.execute(null, typeObj, T___BUFFER__);
        if (bufAttr != PNone.NO_VALUE && !(bufAttr instanceof PBuiltinFunction)) {
            return true;
        }
        Object relAttr = lookupRelease.execute(null, typeObj, T___RELEASE_BUFFER__);
        return relAttr != PNone.NO_VALUE && !(relAttr instanceof PBuiltinFunction);
    }

    @Fallback
    static PMemoryView fromManaged(VirtualFrame frame, Object object, int flags,
                    @Bind Node inliningTarget,
                    @Cached PyObjectCheckBuffer checkBufferNode,
                    @Exclusive @Cached PyObjectGetBuffer getBuffer,
                    @Shared @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                    @Cached InlinedConditionProfile hasSlotProfile,
                    @Cached InlinedConditionProfile isBuiltinClassTypeProfile,
                    @Cached GetClassNode getClassNode,
                    @Cached HiddenAttr.ReadNode readGetBufferNode,
                    @Cached HiddenAttr.ReadNode readReleaseBufferNode,
                    @Cached LookupAttributeInMRONode.Dynamic lookupBuffer,
                    @Cached LookupAttributeInMRONode.Dynamic lookupRelease,
                    @Cached MaybeBindDescriptorNode bindBufferNode,
                    @Cached MaybeBindDescriptorNode bindReleaseNode,
                    @Cached CallBinaryMethodNode callBufferMethod,
                    @Cached CallNode callNode,
                    @Cached MemoryViewNodes.InitFlagsNode initFlagsNode,
                    @Cached TruffleString.CodePointLengthNode lengthNode,
                    @Cached TruffleString.CodePointAtIndexUTF32Node atIndexNode,
                    @Exclusive @Cached PRaiseNode raiseNode) {
        Object typeObj = getClassNode.execute(inliningTarget, object);
        assert typeObj instanceof PythonBuiltinClassType || typeObj instanceof PythonAbstractObject;
        PythonAbstractObject type;
        PythonContext context = PythonContext.get(inliningTarget);
        if (isBuiltinClassTypeProfile.profile(inliningTarget, typeObj instanceof PythonBuiltinClassType)) {
            type = context.lookupType((PythonBuiltinClassType) typeObj);
        } else {
            type = (PythonAbstractObject) typeObj;
        }
        Object getBufferAttr = readGetBufferNode.execute(inliningTarget, type, HiddenAttr.GETBUFFER, null);
        if (hasSlotProfile.profile(inliningTarget, getBufferAttr != null)) {
            // Native object with buffer slot
            Object result = callNode.execute(frame, getBufferAttr, object, flags);
            if (!(result instanceof CExtPyBuffer)) {
                throw unexpectedGetBufferResult();
            }
            CExtPyBuffer cBuffer = (CExtPyBuffer) result;

            Object releaseBufferAttr = readReleaseBufferNode.execute(inliningTarget, type, HiddenAttr.RELEASEBUFFER, null);
            BufferLifecycleManager bufferLifecycleManager = null;
            if (releaseBufferAttr != null) {
                bufferLifecycleManager = new NativeBufferLifecycleManagerFromSlot(cBuffer, object, releaseBufferAttr);
            }

            int[] shape = cBuffer.getShape();
            if (shape == null) {
                shape = new int[]{cBuffer.getLen() / cBuffer.getItemSize()};
            }
            int[] strides = cBuffer.getStrides();
            if (strides == null) {
                strides = PMemoryView.initStridesFromShape(cBuffer.getDims(), cBuffer.getItemSize(), shape);
            }
            int[] suboffsets = cBuffer.getSuboffsets();
            int bufferFlags = initFlagsNode.execute(inliningTarget, cBuffer.getDims(), cBuffer.getItemSize(), shape, strides, suboffsets);
            // TODO when Sulong allows exposing pointers as interop buffer, we can get rid of this
            Object pythonBuffer = NativeByteSequenceStorage.create(cBuffer.getBuf(), cBuffer.getLen(), cBuffer.getLen(), false);
            TruffleString format = cBuffer.getFormat();
            return PFactory.createMemoryView(context.getLanguage(inliningTarget), context, bufferLifecycleManager, pythonBuffer, cBuffer.getObj(), cBuffer.getLen(), cBuffer.isReadOnly(),
                            cBuffer.getItemSize(),
                            BufferFormat.forMemoryView(format, lengthNode, atIndexNode),
                            format, cBuffer.getDims(), cBuffer.getBuf(), 0, shape, strides, suboffsets, bufferFlags);
        }
        Object dunderBuffer = !(typeObj instanceof PythonBuiltinClassType) ? lookupBuffer.execute(frame, type, T___BUFFER__) : PNone.NO_VALUE;
        if (dunderBuffer != PNone.NO_VALUE && (!(dunderBuffer instanceof PBuiltinFunction) || hasCustomPep688(type, lookupBuffer, lookupRelease))) {
            Object releaseAttr = lookupRelease.execute(frame, type, T___RELEASE_BUFFER__);
            Object boundBuffer = bindBufferNode.execute(frame, inliningTarget, dunderBuffer, object, type);
            Object res = callBufferMethod.executeObject(frame, boundBuffer, object, flags);
            if (!(res instanceof PMemoryView innerMv)) {
                throw raiseNode.raise(inliningTarget, TypeError, tsLiteral("__buffer__() should return a memoryview, not %p"), res);
            }
            innerMv.checkReleased(inliningTarget, raiseNode);
            Object boundRelease = (releaseAttr != PNone.NO_VALUE && !(releaseAttr instanceof PBuiltinFunction))
                            ? bindReleaseNode.execute(frame, inliningTarget, releaseAttr, object, type)
                            : null;
            BufferLifecycleManager lifecycle = new PythonBufferLifecycleManager(innerMv, object, boundRelease);
            return PFactory.createMemoryView(context.getLanguage(inliningTarget), context, lifecycle, innerMv.getBuffer(), object, innerMv.getLength(),
                            innerMv.isReadOnly(), innerMv.getItemSize(), innerMv.getFormat(), innerMv.getFormatString(), innerMv.getDimensions(),
                            innerMv.getBufferPointer(), innerMv.getOffset(), innerMv.getBufferShape(), innerMv.getBufferStrides(),
                            innerMv.getBufferSuboffsets(), innerMv.getFlags());
        } else if (checkBufferNode.execute(object)) {
            // Managed object supporting the buffer protocol
            Object buffer = getBuffer.execute(frame, object, flags);
            return PFactory.createMemoryViewForManagedObject(context.getLanguage(inliningTarget), buffer, bufferLib.getOwner(buffer), bufferLib.getItemSize(buffer), bufferLib.getBufferLength(buffer),
                            bufferLib.isReadonly(buffer),
                            bufferLib.getFormatString(buffer), lengthNode, atIndexNode);
        } else {
            throw raiseNode.raise(inliningTarget, TypeError, ErrorMessages.MEMORYVIEW_A_BYTES_LIKE_OBJECT_REQUIRED_NOT_P, object);
        }
    }

    @TruffleBoundary
    private static RuntimeException unexpectedGetBufferResult() {
        throw CompilerDirectives.shouldNotReachHere("The internal " + HiddenAttr.GETBUFFER + " is expected to return a CExtPyBuffer object.");
    }

    @NeverDefault
    public static PyMemoryViewFromObject create() {
        return PyMemoryViewFromObjectNodeGen.create();
    }

    @TruffleBoundary
    public static PyMemoryViewFromObject getUncached() {
        return PyMemoryViewFromObjectNodeGen.getUncached();
    }
}
