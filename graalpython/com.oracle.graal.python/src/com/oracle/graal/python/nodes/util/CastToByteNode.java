/*
 * Copyright (c) 2019, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.nodes.util;

import static com.oracle.graal.python.runtime.exception.PythonErrorType.TypeError;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.ValueError;

import com.oracle.graal.python.builtins.objects.bytes.PBytesLike;
import com.oracle.graal.python.builtins.objects.common.SequenceStorageNodes;
import com.oracle.graal.python.builtins.objects.ints.PInt;
import com.oracle.graal.python.lib.PyIndexCheckNode;
import com.oracle.graal.python.lib.PyNumberIndexNode;
import com.oracle.graal.python.lib.PyNumberIndexNodeGen;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PGuards;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.util.BiFunction;
import com.oracle.graal.python.util.OverflowException;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;

@GenerateInline(false)
@ImportStatic(PGuards.class)
public abstract class CastToByteNode extends Node {
    // Custom handlers and coercion are constructor state, so the DSL cannot generate an uncached
    // instance. Reuse the generic specializations without installing profiles or child nodes.
    @SuppressWarnings("TruffleStaticContextState")
    public static final CastToByteNode UNCACHED_INSTANCE = new CastToByteNode(null, null, false) {
        @Override
        public boolean isAdoptable() {
            return false;
        }

        @Override
        @SuppressWarnings("TruffleUncachedOnFastPath") // Entry point for uncached DSL callers only.
        public byte execute(VirtualFrame frame, Object value) {
            return switch (value) {
                case Byte b -> doByte(b);
                case Short s -> doShortOvf(s, null, InlinedBranchProfile.getUncached());
                case Integer i -> doIntOvf(i, null, InlinedBranchProfile.getUncached());
                case Long l -> doLongOvf(l, null, InlinedBranchProfile.getUncached());
                case PInt i -> doPIntOvf(i, null, InlinedBranchProfile.getUncached());
                case Boolean b -> doBoolean(b);
                case PBytesLike b -> super.doError(null, InlinedBranchProfile.getUncached(), b);
                default -> doObject(frame, value, null, PyIndexCheckNode.getUncached(), PyNumberIndexNodeGen.getUncached(), this, InlinedBranchProfile.getUncached());
            };
        }
    };

    private final BiFunction<Node, Object, Byte> rangeErrorHandler;
    private final BiFunction<Node, Object, Byte> typeErrorHandler;
    protected final boolean coerce;

    protected CastToByteNode(BiFunction<Node, Object, Byte> rangeErrorHandler, BiFunction<Node, Object, Byte> typeErrorHandler, boolean coerce) {
        this.rangeErrorHandler = rangeErrorHandler;
        this.typeErrorHandler = typeErrorHandler;
        this.coerce = coerce;
    }

    public abstract byte execute(VirtualFrame frame, Object val);

    @Specialization
    protected static byte doByte(byte value) {
        return value;
    }

    @Specialization(rewriteOn = {OverflowException.class})
    protected static byte doShort(short value) throws OverflowException {
        return PInt.byteValueExact(value);
    }

    @Specialization(replaces = "doShort")
    protected byte doShortOvf(short value,
                    @Bind Node inliningTarget,
                    @Shared @Cached InlinedBranchProfile errorProfile) {
        try {
            return PInt.byteValueExact(value);
        } catch (OverflowException e) {
            return handleRangeError(inliningTarget, errorProfile, value);
        }
    }

    @Specialization(rewriteOn = {OverflowException.class})
    protected static byte doInt(int value) throws OverflowException {
        return PInt.byteValueExact(value);
    }

    @Specialization(replaces = "doInt")
    protected byte doIntOvf(int value,
                    @Bind Node inliningTarget,
                    @Shared @Cached InlinedBranchProfile errorProfile) {
        try {
            return PInt.byteValueExact(value);
        } catch (OverflowException e) {
            return handleRangeError(inliningTarget, errorProfile, value);
        }
    }

    @Specialization(rewriteOn = {OverflowException.class})
    protected static byte doLong(long value) throws OverflowException {
        return PInt.byteValueExact(value);
    }

    @Specialization(replaces = "doLong")
    protected byte doLongOvf(long value,
                    @Bind Node inliningTarget,
                    @Shared @Cached InlinedBranchProfile errorProfile) {
        try {
            return PInt.byteValueExact(value);
        } catch (OverflowException e) {
            return handleRangeError(inliningTarget, errorProfile, value);
        }
    }

    @Specialization(rewriteOn = {OverflowException.class})
    protected static byte doPInt(PInt value) throws OverflowException {
        return PInt.byteValueExact(value.longValueExact());
    }

    @Specialization(replaces = "doPInt")
    protected byte doPIntOvf(PInt value,
                    @Bind Node inliningTarget,
                    @Shared @Cached InlinedBranchProfile errorProfile) {
        try {
            return PInt.byteValueExact(value.longValueExact());
        } catch (OverflowException | ArithmeticException e) {
            return handleRangeError(inliningTarget, errorProfile, value);
        }
    }

    @Specialization
    protected static byte doBoolean(boolean value) {
        return value ? (byte) 1 : (byte) 0;
    }

    @Specialization
    protected byte doBytes(PBytesLike value,
                    @Bind Node inliningTarget,
                    @Cached SequenceStorageNodes.GetItemNode getItemNode,
                    @Shared @Cached InlinedBranchProfile errorProfile) {
        // Workaround GR-26346
        if (coerce) {
            return doIntOvf(getItemNode.executeKnownInt(value.getSequenceStorage(), 0), inliningTarget, errorProfile);
        } else {
            return doError(inliningTarget, errorProfile, value);
        }
    }

    @Specialization
    @SuppressWarnings("truffle-static-method")
    protected byte doObject(VirtualFrame frame, Object value,
                    @Bind Node inliningTarget,
                    @Cached PyIndexCheckNode indexCheckNode,
                    @Cached PyNumberIndexNode indexNode,
                    @Cached CastToByteNode recursive,
                    @Shared @Cached InlinedBranchProfile errorProfile) {
        if (indexCheckNode.execute(inliningTarget, value)) {
            return recursive.execute(frame, indexNode.execute(frame, inliningTarget, value));
        }
        return doError(inliningTarget, errorProfile, value);
    }

    private byte doError(Node inliningTarget, InlinedBranchProfile errorProfile, Object val) {
        errorProfile.enter(inliningTarget);
        if (typeErrorHandler != null) {
            return applyErrorHandler(typeErrorHandler, val);
        } else {
            throw PRaiseNode.raiseStatic(this, TypeError, ErrorMessages.INTEGER_REQUIRED_GOT, val);
        }
    }

    private byte handleRangeError(Node inliningTarget, InlinedBranchProfile errorProfile, Object val) {
        errorProfile.enter(inliningTarget);
        if (rangeErrorHandler != null) {
            return applyErrorHandler(rangeErrorHandler, val);
        } else {
            throw PRaiseNode.raiseStatic(this, ValueError, ErrorMessages.BYTE_MUST_BE_IN_RANGE);
        }
    }

    @TruffleBoundary
    private byte applyErrorHandler(BiFunction<Node, Object, Byte> handler, Object val) {
        return handler.apply(this, val);
    }

    public static CastToByteNode getUncached() {
        return UNCACHED_INSTANCE;
    }

    @NeverDefault
    public static CastToByteNode create() {
        return CastToByteNodeGen.create(null, null, false);
    }

    @NeverDefault
    public static CastToByteNode create(boolean coerce) {
        return CastToByteNodeGen.create(null, null, coerce);
    }

    @NeverDefault
    public static CastToByteNode create(BiFunction<Node, Object, Byte> rangeErrorHandler, BiFunction<Node, Object, Byte> typeErrorHandler) {
        return CastToByteNodeGen.create(rangeErrorHandler, typeErrorHandler, false);
    }
}
