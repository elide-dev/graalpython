/* Copyright (c) 2020, 2026, Oracle and/or its affiliates.
 * Copyright (C) 1996-2020 Python Software Foundation
 *
 * Licensed under the PYTHON SOFTWARE FOUNDATION LICENSE VERSION 2
 */
package com.oracle.graal.python.builtins.modules.json;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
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
import com.oracle.graal.python.builtins.modules.json.JSONEncoderBuiltinsClinicProviders.MakeEncoderClinicProviderGen;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.function.PBuiltinFunction;
import com.oracle.graal.python.builtins.objects.list.ListBuiltins.ListSortNode;
import com.oracle.graal.python.builtins.objects.list.PList;
import com.oracle.graal.python.builtins.objects.method.PBuiltinMethod;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.builtins.objects.type.TypeNodes;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.SpecialMethodNames;
import com.oracle.graal.python.nodes.builtins.ListNodes.ConstructListNode;
import com.oracle.graal.python.nodes.call.special.CallUnaryMethodNode;
import com.oracle.graal.python.nodes.call.special.LookupAndCallUnaryNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.builtins.PythonClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.util.CastToTruffleStringNode;
import com.oracle.graal.python.nodes.util.CannotCastException;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.library.CachedLibrary;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendClasses = PythonBuiltinClassType.JSONEncoder)
public final class JSONEncoderBuiltins extends PythonBuiltins {

    private static final TruffleString T_NULL = tsLiteral("null");
    private static final TruffleString T_TRUE = tsLiteral("true");
    private static final TruffleString T_FALSE = tsLiteral("false");
    private static final TruffleString T_POSITIVE_INFINITY = tsLiteral("Infinity");
    private static final TruffleString T_NEGATIVE_INFINITY = tsLiteral("-Infinity");
    private static final TruffleString T_NAN = tsLiteral("NaN");
    private static final TruffleString T_NEWLINE = tsLiteral("\n");

    private static final byte STATE_INITIAL = 0;
    private static final byte STATE_BUILTIN_LIST = 1;
    private static final byte STATE_BUILTIN_DICT = 2;
    private static final byte STATE_GENERIC_LIST = 3;
    private static final byte STATE_GENERIC_DICT = 4;
    private static final byte STATE_DEFAULT_FN = 5;

    public static final TpSlots SLOTS = JSONEncoderBuiltinsSlotsGen.SLOTS;

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return JSONEncoderBuiltinsFactory.getFactories();
    }

    @Slot(value = SlotKind.tp_new, isComplex = true)
    @SlotSignature(name = "make_encoder", minNumOfPositionalArgs = 10, //
                    parameterNames = {"$cls", "markers", "default", "encoder", "indent", "key_separator", "item_separator", "sort_keys", "skipkeys", "allow_nan"})
    @ArgumentClinic(name = "key_separator", conversion = ArgumentClinic.ClinicConversion.TString)
    @ArgumentClinic(name = "item_separator", conversion = ArgumentClinic.ClinicConversion.TString)
    @ArgumentClinic(name = "sort_keys", conversion = ArgumentClinic.ClinicConversion.Boolean)
    @ArgumentClinic(name = "skipkeys", conversion = ArgumentClinic.ClinicConversion.Boolean)
    @ArgumentClinic(name = "allow_nan", conversion = ArgumentClinic.ClinicConversion.Boolean)
    @GenerateNodeFactory
    public abstract static class MakeEncoder extends PythonClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return MakeEncoderClinicProviderGen.INSTANCE;
        }

        @Specialization
        @TruffleBoundary
        PJSONEncoder doNew(Object cls, Object markers, Object defaultFn, Object encoder, Object indent, TruffleString keySeparator, TruffleString itemSeparator, boolean sortKeys,
                        boolean skipKeys, boolean allowNan) {
            if (markers != PNone.NONE && !(markers instanceof PDict)) {
                throw PRaiseNode.raiseStatic(this, TypeError, ErrorMessages.MAKE_ENCODER_ARG_1_MUST_BE_DICT, markers);
            }

            PJSONEncoder.FastEncode fastEncode = PJSONEncoder.FastEncode.None;
            Object encoderAsFun = encoder;
            if (encoder instanceof PBuiltinMethod encoderMethod) {
                encoderAsFun = encoderMethod.getFunction();
            }
            if (encoderAsFun instanceof PBuiltinFunction function) {
                Class<? extends PythonBuiltinBaseNode> nodeClass = function.getNodeClass();
                if (nodeClass != null) {
                    if (JSONModuleBuiltins.EncodeBaseString.class.isAssignableFrom(nodeClass)) {
                        fastEncode = PJSONEncoder.FastEncode.FastEncode;
                    } else if (JSONModuleBuiltins.EncodeBaseStringAscii.class.isAssignableFrom(nodeClass)) {
                        fastEncode = PJSONEncoder.FastEncode.FastEncodeAscii;
                    }
                }
            }
            TruffleString indentString = null;
            if (indent != PNone.NONE) {
                try {
                    indentString = CastToTruffleStringNode.executeUncached(indent);
                } catch (CannotCastException e) {
                    throw PRaiseNode.raiseStatic(this, TypeError, ErrorMessages.INDENT_MUST_BE_STR_OR_NONE_NOT_P, indent);
                }
            }
            return PFactory.createJSONEncoder(cls, TypeNodes.GetInstanceShape.executeUncached(cls),
                            markers, defaultFn, encoder, indentString, keySeparator, itemSeparator, sortKeys, skipKeys, allowNan, fastEncode);
        }
    }

    @Slot(value = SlotKind.tp_call, isComplex = true)
    @SlotSignature(name = "_iterencode", minNumOfPositionalArgs = 1, parameterNames = {"$self", "obj", "_current_indent_level"})
    @ArgumentClinic(name = "_current_indent_level", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0", useDefaultForNone = true)
    @GenerateNodeFactory
    public abstract static class CallEncoderNode extends PythonTernaryClinicBuiltinNode {
        @Child private LookupAndCallUnaryNode callGetItems = LookupAndCallUnaryNode.create(SpecialMethodNames.T_ITEMS);

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return JSONEncoderBuiltinsClinicProviders.CallEncoderNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        PTuple call(VirtualFrame frame, PJSONEncoder self, Object obj, int indent,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @CachedLibrary(limit = "3") InteropLibrary interop,
                        @Cached InlinedBranchProfile defaultProfile,
                        @Cached InlinedBranchProfile encoderProfile,
                        @Cached InlinedBranchProfile itemsProfile,
                        @Cached InlinedBranchProfile elementsProfile,
                        @Cached CallUnaryMethodNode callDefault,
                        @Cached CallUnaryMethodNode callEncoder,
                        @Cached ConstructListNode constructItems,
                        @Cached ConstructListNode constructElements,
                        @Cached ListSortNode sortList) {
            JSONWriter writer = new JSONWriter(self, Math.max(indent, 0), this);
            int request = writer.start(obj);
            int loopCount = 0;
            try {
                while (request != JSONWriter.DONE) {
                    TruffleSafepoint.poll(inliningTarget);
                    if (CompilerDirectives.hasNextTier() && loopCount < Integer.MAX_VALUE) {
                        loopCount++;
                    }
                    Object value;
                    switch (request) {
                        case JSONWriter.CALL_DEFAULT:
                            defaultProfile.enter(inliningTarget);
                            value = interop.isNull(writer.argument) ? PNone.NONE : callDefault.executeObject(frame, self.defaultFn, writer.argument);
                            break;
                        case JSONWriter.CALL_ENCODER:
                            encoderProfile.enter(inliningTarget);
                            value = callEncoder.executeObject(frame, self.encoder, writer.argument);
                            break;
                        case JSONWriter.GET_ITEMS: {
                            itemsProfile.enter(inliningTarget);
                            PList items = constructItems.execute(frame, callGetItems.executeObject(frame, writer.argument));
                            if (self.sortKeys) {
                                sortList.execute(frame, items);
                            }
                            value = items;
                            break;
                        }
                        case JSONWriter.GET_ELEMENTS:
                            elementsProfile.enter(inliningTarget);
                            value = constructElements.execute(frame, writer.argument);
                            break;
                        default:
                            CompilerDirectives.transferToInterpreter();
                            throw JSONScannerBuiltins.recursionError(this, language);
                    }
                    request = writer.resume(value);
                }
            } finally {
                LoopNode.reportLoopCount(inliningTarget, loopCount);
            }
            return PFactory.createTuple(language, new Object[]{writer.getResult()});
        }
    }
}
