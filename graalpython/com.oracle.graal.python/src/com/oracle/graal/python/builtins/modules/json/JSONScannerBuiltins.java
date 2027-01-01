/* Copyright (c) 2020, 2026, Oracle and/or its affiliates.
 * Copyright (C) 1996-2020 Python Software Foundation
 *
 * Licensed under the PYTHON SOFTWARE FOUNDATION LICENSE VERSION 2
 */
package com.oracle.graal.python.builtins.modules.json;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.RecursionError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;
import static com.oracle.graal.python.nodes.StringLiterals.T_STRICT;
import static com.oracle.graal.python.util.PythonUtils.EMPTY_OBJECT_ARRAY;
import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.Slot;
import com.oracle.graal.python.annotations.Slot.SlotKind;
import com.oracle.graal.python.annotations.Slot.SlotSignature;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.builtins.objects.type.TypeNodes;
import com.oracle.graal.python.lib.PyCallableCheckNode;
import com.oracle.graal.python.lib.PyFloatCheckExactNode;
import com.oracle.graal.python.lib.PyLongCheckExactNode;
import com.oracle.graal.python.lib.PyLongFromUnicodeObject;
import com.oracle.graal.python.lib.PyObjectIsTrueNode;
import com.oracle.graal.python.lib.PyObjectLookupAttr;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.attributes.GetFixedAttributeNode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.call.special.CallUnaryMethodNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.statement.AbstractImportNode;
import com.oracle.graal.python.runtime.ExecutionContext;
import com.oracle.graal.python.runtime.IndirectCallData.BoundaryCallData;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.HostCompilerDirectives.InliningCutoff;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendClasses = PythonBuiltinClassType.JSONScanner)
public final class JSONScannerBuiltins extends PythonBuiltins {

    public static final TruffleString T_JSON_DECODE_ERROR = tsLiteral("JSONDecodeError");

    public static final TpSlots SLOTS = JSONScannerBuiltinsSlotsGen.SLOTS;

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return JSONScannerBuiltinsFactory.getFactories();
    }

    @Slot(value = SlotKind.tp_new, isComplex = true)
    @SlotSignature(name = "make_scanner", parameterNames = {"$cls", "context"})
    @GenerateNodeFactory
    public abstract static class MakeScanner extends PythonBinaryBuiltinNode {

        @Child private GetFixedAttributeNode getStrict = GetFixedAttributeNode.create(T_STRICT);
        @Child private GetFixedAttributeNode getObjectHook = GetFixedAttributeNode.create(tsLiteral("object_hook"));
        @Child private GetFixedAttributeNode getObjectPairsHook = GetFixedAttributeNode.create(tsLiteral("object_pairs_hook"));
        @Child private GetFixedAttributeNode getParseFloat = GetFixedAttributeNode.create(tsLiteral("parse_float"));
        @Child private GetFixedAttributeNode getParseInt = GetFixedAttributeNode.create(tsLiteral("parse_int"));
        @Child private GetFixedAttributeNode getParseConstant = GetFixedAttributeNode.create(tsLiteral("parse_constant"));

        @Specialization
        public PJSONScanner doNew(VirtualFrame frame, Object cls, Object context,
                        @Bind Node inliningTarget,
                        @Cached PyObjectIsTrueNode castStrict,
                        @Cached PyCallableCheckNode checkCallable,
                        @Cached TypeNodes.GetInstanceShape getInstanceShape,
                        @Cached PyFloatCheckExactNode pyFloatCheckExactNode,
                        @Cached PyLongCheckExactNode pyLongCheckExactNode) {

            boolean strict = castStrict.execute(frame, getStrict.execute(frame, context));
            Object objectHook = getObjectHook.execute(frame, context);
            Object objectPairsHook = getObjectPairsHook.execute(frame, context);
            Object parseFloatProp = getParseFloat.execute(frame, context);
            Object parseIntProp = getParseInt.execute(frame, context);
            Object parseConstant = getParseConstant.execute(frame, context);
            Object parseFloat = pyFloatCheckExactNode.execute(inliningTarget, parseFloatProp) ? PNone.NONE : parseFloatProp;
            Object parseInt = pyLongCheckExactNode.execute(inliningTarget, parseIntProp) ? PNone.NONE : parseIntProp;
            /*
             * Validate that object_hook and object_pairs_hook, if provided, are callable. This
             * mirrors CPython's behavior and prevents ClassCastException when a non‑callable (e.g.,
             * a string) is supplied.
             */
            if (objectHook != PNone.NONE && !checkCallable.execute(inliningTarget, objectHook)) {
                CompilerDirectives.transferToInterpreter();
                throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.S_MUST_BE_CALLABLE, "object_hook");
            }
            if (objectPairsHook != PNone.NONE && !checkCallable.execute(inliningTarget, objectPairsHook)) {
                CompilerDirectives.transferToInterpreter();
                throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.S_MUST_BE_CALLABLE, "object_pairs_hook");
            }
            return PFactory.createJSONScanner(cls, getInstanceShape.execute(cls), strict, objectHook, objectPairsHook, parseFloat, parseInt, parseConstant);
        }
    }

    @Slot(value = SlotKind.tp_call, isComplex = true)
    @SlotSignature(name = "scan_once", minNumOfPositionalArgs = 1, parameterNames = {"$self", "string", "idx"})
    @ArgumentClinic(name = "string", conversion = ArgumentClinic.ClinicConversion.TString)
    @ArgumentClinic(name = "idx", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0", useDefaultForNone = true)
    @GenerateNodeFactory
    public abstract static class CallScannerNode extends PythonTernaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return JSONScannerBuiltinsClinicProviders.CallScannerNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static PTuple call(VirtualFrame frame, PJSONScanner self, TruffleString string, int idx,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached InlinedBranchProfile hookProfile,
                        @Cached InlinedBranchProfile convertIntProfile,
                        @Cached InlinedBranchProfile errorProfile,
                        @Cached CallUnaryMethodNode callHook,
                        @Cached PyLongFromUnicodeObject pyLongFromUnicodeObject) {
            if (idx < 0) {
                errorProfile.enter(inliningTarget);
                throw PRaiseNode.raiseStatic(inliningTarget, ValueError, ErrorMessages.IDX_CANNOT_BE_NEG);
            }
            JSONReader reader = new JSONReader(language, self, string);
            int request = reader.start(idx);
            int loopCount = 0;
            try {
                while (request != JSONReader.DONE) {
                    TruffleSafepoint.poll(inliningTarget);
                    if (CompilerDirectives.hasNextTier() && loopCount < Integer.MAX_VALUE) {
                        loopCount++;
                    }
                    Object value;
                    if (request == JSONReader.CALL) {
                        hookProfile.enter(inliningTarget);
                        value = callHook.executeObject(frame, reader.callable, reader.argument);
                    } else if (request == JSONReader.CONVERT_INT) {
                        convertIntProfile.enter(inliningTarget);
                        value = pyLongFromUnicodeObject.execute(inliningTarget, (TruffleString) reader.argument, 10);
                    } else {
                        errorProfile.enter(inliningTarget);
                        throw raiseError(frame, boundaryCallData, inliningTarget, language, reader, request, string);
                    }
                    request = reader.resume(value);
                }
            } finally {
                LoopNode.reportLoopCount(inliningTarget, loopCount);
            }
            self.expectedValues = reader.getUsedCapacity();
            return PFactory.createTuple(language, new Object[]{reader.getResult(), reader.position});
        }

        @InliningCutoff
        private static RuntimeException raiseError(VirtualFrame frame, BoundaryCallData boundaryCallData, Node raisingNode, PythonLanguage language, JSONReader reader, int error,
                        TruffleString string) {
            return switch (error) {
                case JSONReader.STOP -> stopIteration(raisingNode, reader.position);
                case JSONReader.TOO_DEEP -> recursionError(raisingNode, language);
                default -> decodeError(frame, boundaryCallData, raisingNode, string, reader.position, reader.errorMessage);
            };
        }
    }

    @TruffleBoundary
    static RuntimeException recursionError(Node raisingNode, PythonLanguage language) {
        CompilerAsserts.neverPartOfCompilation();
        throw PRaiseNode.raiseExceptionObjectStatic(raisingNode, PFactory.createBaseException(language, RecursionError, ErrorMessages.MAXIMUM_RECURSION_DEPTH_EXCEEDED, EMPTY_OBJECT_ARRAY), false);
    }

    @InliningCutoff
    static RuntimeException decodeError(VirtualFrame frame, BoundaryCallData boundaryCallData, Node raisingNode, TruffleString jsonString, int pos, TruffleString format) {
        Object saved = ExecutionContext.BoundaryCallContext.enter(frame, boundaryCallData);
        try {
            throw decodeError(raisingNode, jsonString, pos, format);
        } finally {
            ExecutionContext.BoundaryCallContext.exit(frame, boundaryCallData, saved);
        }
    }

    @TruffleBoundary
    private static RuntimeException decodeError(Node raisingNode, TruffleString jsonString, int pos, TruffleString format) {
        CompilerAsserts.neverPartOfCompilation();
        Object module = AbstractImportNode.importModule(toTruffleStringUncached("json.decoder"));
        Object errorClass = PyObjectLookupAttr.executeUncached(module, T_JSON_DECODE_ERROR);
        Object exception = CallNode.executeUncached(errorClass, format, jsonString, pos);
        throw PRaiseNode.raiseExceptionObjectStatic(raisingNode, exception, false);
    }

    @TruffleBoundary
    private static RuntimeException stopIteration(Node raisingNode, Object value) {
        CompilerAsserts.neverPartOfCompilation();
        Object exception = CallNode.executeUncached(PythonContext.get(raisingNode).lookupType(PythonBuiltinClassType.StopIteration), value);
        throw PRaiseNode.raiseExceptionObjectStatic(raisingNode, exception, false);
    }
}
