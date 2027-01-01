/*
 * Copyright (c) 2019, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.builtins.objects.module;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
import static com.oracle.graal.python.nodes.BuiltinNames.J_MODULE;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.J___ANNOTATIONS__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.J___DICT__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___ANNOTATIONS__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___DICT__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___DOC__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___FILE__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___LOADER__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___NAME__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___PACKAGE__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___SPEC__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J___DIR__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T___DIR__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T___GETATTRIBUTE__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T___GETATTR__;
import static com.oracle.graal.python.nodes.StringLiterals.T_DOT;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.AttributeError;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.Nullable;
import com.oracle.graal.python.annotations.Slot;
import com.oracle.graal.python.annotations.Slot.SlotKind;
import com.oracle.graal.python.annotations.Slot.SlotSignature;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.cext.PythonAbstractNativeObject;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.GetItemNode;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.GetItemStringKeyNode;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.function.PKeyword;
import com.oracle.graal.python.builtins.objects.module.ModuleBuiltinsClinicProviders.ModuleNodeClinicProviderGen;
import com.oracle.graal.python.builtins.objects.object.ObjectBuiltins;
import com.oracle.graal.python.builtins.objects.set.PBaseSet;
import com.oracle.graal.python.builtins.objects.str.StringNodes.CastToTruffleStringChecked1Node;
import com.oracle.graal.python.builtins.objects.str.StringUtils;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.builtins.objects.type.TypeNodes;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotGetAttr.GetAttrBuiltinNode;
import com.oracle.graal.python.lib.PyObjectCallMethodObjArgs;
import com.oracle.graal.python.lib.PyObjectIsTrueNode;
import com.oracle.graal.python.lib.PyObjectLookupAttr;
import com.oracle.graal.python.lib.PyObjectReprAsTruffleStringNode;
import com.oracle.graal.python.lib.PyObjectSetAttr;
import com.oracle.graal.python.lib.PySequenceContainsNode;
import com.oracle.graal.python.lib.PyUnicodeCheckNode;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PConstructAndRaiseNode;
import com.oracle.graal.python.nodes.PNodeWithContext;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.attributes.ReadAttributeFromModuleNode;
import com.oracle.graal.python.nodes.attributes.ReadAttributeFromObjectNode;
import com.oracle.graal.python.nodes.attributes.WriteAttributeToObjectNode;
import com.oracle.graal.python.nodes.builtins.ListNodes;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.object.BuiltinClassProfiles.IsBuiltinObjectProfile;
import com.oracle.graal.python.nodes.object.GetDictIfExistsNode;
import com.oracle.graal.python.nodes.util.CastToTruffleStringNode;
import com.oracle.graal.python.nodes.util.PosixSupportNodes;
import com.oracle.graal.python.runtime.ExecutionContext.BoundaryCallContext;
import com.oracle.graal.python.runtime.IndirectCallData.BoundaryCallData;
import com.oracle.graal.python.runtime.PosixSupport.PosixException;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.PythonOptions;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.HostCompilerDirectives.InliningCutoff;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendClasses = PythonBuiltinClassType.PythonModule)
public final class ModuleBuiltins extends PythonBuiltins {
    public static final TpSlots SLOTS = ModuleBuiltinsSlotsGen.SLOTS;

    public static final TruffleString T__INITIALIZING = tsLiteral("_initializing");
    private static final TruffleString T__UNINITIALIZED_SUBMODULES = tsLiteral("_uninitialized_submodules");
    private static final TruffleString T_HAS_LOCATION = tsLiteral("has_location");
    private static final TruffleString T_ORIGIN = tsLiteral("origin");
    private static final TruffleString T_STDLIB_MODULE_NAMES = tsLiteral("stdlib_module_names");
    private static final TruffleString T_NAME_FROM = tsLiteral("name_from");
    private static final TruffleString T_UNKNOWN_MODULE_NAME = tsLiteral("<unknown module name>");

    private static final TruffleString T_MODULE_SHADOWING_STDLIB_ATTR_ERROR = tsLiteral(
                    "module '%s' has no attribute '%s' (consider renaming '%s' since it has the same name as the standard library module named '%s' and prevents importing that standard library module)");
    private static final TruffleString T_MODULE_SHADOWING_THIRD_PARTY_ATTR_ERROR = tsLiteral(
                    "module '%s' has no attribute '%s' (consider renaming '%s' if it has the same name as a library you intended to import)");
    private static final TruffleString T_CANNOT_ACCESS_SUBMODULE_CIRCULAR = tsLiteral(
                    "cannot access submodule '%s' of module '%s' (most likely due to a circular import)");

    private static final TruffleString T_CANNOT_IMPORT_SHADOWING_STDLIB = tsLiteral(
                    "cannot import name %s from %s (consider renaming %s since it has the same name as the standard library module named %s and prevents importing that standard library module)");
    private static final TruffleString T_CANNOT_IMPORT_SHADOWING_THIRD_PARTY = tsLiteral(
                    "cannot import name %s from %s (consider renaming %s if it has the same name as a library you intended to import)");
    private static final TruffleString T_CANNOT_IMPORT_CIRCULAR_WITH_ORIGIN = tsLiteral(
                    "cannot import name %s from partially initialized module %s (most likely due to a circular import) (%s)");
    private static final TruffleString T_CANNOT_IMPORT_CIRCULAR_NO_ORIGIN = tsLiteral(
                    "cannot import name %s from partially initialized module %s (most likely due to a circular import)");
    private static final TruffleString T_CANNOT_IMPORT_WITH_ORIGIN = tsLiteral(
                    "cannot import name %s from %s (%s)");
    private static final TruffleString T_CANNOT_IMPORT_UNKNOWN_LOCATION = tsLiteral(
                    "cannot import name %s from %s (unknown location)");

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return ModuleBuiltinsFactory.getFactories();
    }

    @Slot(value = SlotKind.tp_new, isComplex = true)
    @SlotSignature(name = J_MODULE, minNumOfPositionalArgs = 1, takesVarArgs = true, takesVarKeywordArgs = true)
    @GenerateNodeFactory
    public abstract static class ModuleNewNode extends PythonBuiltinNode {

        @Specialization
        @SuppressWarnings("unused")
        static PythonModule doGeneric(Object cls, Object[] varargs, PKeyword[] kwargs,
                        @Cached TypeNodes.GetInstanceShape getInstanceShape) {
            return PFactory.createPythonModule(cls, getInstanceShape.execute(cls));
        }
    }

    @Slot(value = SlotKind.tp_init, isComplex = true)
    @SlotSignature(name = "module", minNumOfPositionalArgs = 2, parameterNames = {"self", "name", "doc"})
    @ArgumentClinic(name = "name", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    public abstract static class ModuleNode extends PythonClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return ModuleNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        public PNone module(PythonModule self, TruffleString name, Object doc,
                        @Cached WriteAttributeToObjectNode writeName,
                        @Cached WriteAttributeToObjectNode writeDoc,
                        @Cached WriteAttributeToObjectNode writePackage,
                        @Cached WriteAttributeToObjectNode writeLoader,
                        @Cached WriteAttributeToObjectNode writeSpec) {
            assert hasDict(self) : "PythonModule always have a dict";

            // init
            writeName.execute(self, T___NAME__, name);
            if (doc != PNone.NO_VALUE) {
                writeDoc.execute(self, T___DOC__, doc);
            } else {
                writeDoc.execute(self, T___DOC__, PNone.NONE);
            }
            writePackage.execute(self, T___PACKAGE__, PNone.NONE);
            writeLoader.execute(self, T___LOADER__, PNone.NONE);
            writeSpec.execute(self, T___SPEC__, PNone.NONE);
            return PNone.NONE;
        }

        @TruffleBoundary
        private static boolean hasDict(PythonModule self) {
            return GetDictIfExistsNode.getUncached().execute(self) != null;
        }
    }

    @Builtin(name = J___DIR__, minNumOfPositionalArgs = 1, declaresExplicitSelf = true)
    @GenerateNodeFactory
    public abstract static class ModuleDirNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object dir(VirtualFrame frame, PythonModule self,
                        @Bind Node inliningTarget,
                        @Cached GetItemStringKeyNode pyDictGetItem,
                        @Cached ListNodes.ConstructListNode constructListNode,
                        @Cached CallNode callNode,
                        @Cached PyObjectLookupAttr lookup,
                        @Cached PRaiseNode raiseNode) {
            Object dictObj = lookup.execute(frame, inliningTarget, self, T___DICT__);
            if (dictObj instanceof PDict dict) {
                Object dirFunc = pyDictGetItem.execute(frame, inliningTarget, dict, T___DIR__);
                if (dirFunc != null) {
                    return callNode.execute(frame, dirFunc);
                } else {
                    return constructListNode.execute(frame, dict);
                }
            } else {
                throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.IS_NOT_A_DICTIONARY, "<module>.__dict__");
            }
        }
    }

    @Builtin(name = J___DICT__, minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true)
    @GenerateNodeFactory
    public abstract static class ModuleDictNode extends PythonBinaryBuiltinNode {

        @Specialization(guards = "isNoValue(none)")
        static Object doManaged(PythonModule self, @SuppressWarnings("unused") PNone none,
                        @Exclusive @Cached GetDictIfExistsNode getDict) {
            PDict dict = getDict.execute(self);
            assert dict != null : "PythonModule always have a dict";
            return dict;
        }

        @Specialization(guards = "isNoValue(none)")
        static Object doNativeObject(PythonAbstractNativeObject self, @SuppressWarnings("unused") PNone none,
                        @Exclusive @Cached GetDictIfExistsNode getDict,
                        @Cached PRaiseNode raiseNode) {
            PDict dict = getDict.execute(self);
            if (dict == null) {
                doError(self, none, raiseNode);
            }
            return dict;
        }

        @Fallback
        static Object doError(Object self, @SuppressWarnings("unused") Object dict,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.DESCRIPTOR_DICT_FOR_MOD_OBJ_DOES_NOT_APPLY_FOR_P, self);
        }
    }

    @Slot(value = SlotKind.tp_getattro, isComplex = true)
    @GenerateNodeFactory
    public abstract static class ModuleGetattributeNode extends GetAttrBuiltinNode {
        /**
         * Keep in sync with
         * {@link com.oracle.graal.python.nodes.attributes.MergedObjectTypeModuleGetFixedAttributeNode}
         */
        @Specialization
        static Object getattribute(VirtualFrame frame, PythonModule self, Object keyObj,
                        @Bind Node inliningTarget,
                        @Cached CastToTruffleStringChecked1Node castToString,
                        @Cached ObjectBuiltins.GetAttributeNode objectGetattrNode,
                        @Cached LazyHandleGetattrExceptionNode handleException) {
            TruffleString key = castToString.cast(inliningTarget, keyObj, ErrorMessages.ATTR_NAME_MUST_BE_STRING, keyObj);
            try {
                return objectGetattrNode.execute(frame, self, key);
            } catch (PException e) {
                return handleException.get(inliningTarget).execute(frame, self, key, e);
            }
        }

        @Specialization(guards = "!isPythonModule(self)")
        static Object getattribute(Object self, @SuppressWarnings("unused") Object key,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.DESCRIPTOR_S_REQUIRES_S_OBJ_RECEIVED_P, T___GETATTRIBUTE__, "module", self);
        }
    }

    // Note: this is similar to the "use __getattribute__, if error fallback to __getattr__"
    // dance that is normally done in the slot wrapper of __getattribute__/__getattr__ Python
    // level methods. This case is, however, slightly different.
    @GenerateInline(false)
    public abstract static class HandleGetattrExceptionNode extends PNodeWithContext {
        @InliningCutoff
        public final Object execute(VirtualFrame frame, PythonModule self, TruffleString key, PException e) {
            return executeInternal(frame, self, key, e);
        }

        abstract Object executeInternal(VirtualFrame frame, PythonModule self, TruffleString key, PException e);

        @Specialization
        static Object getattribute(VirtualFrame frame, PythonModule self, TruffleString key, PException e,
                        @Bind Node inliningTarget,
                        @Cached IsBuiltinObjectProfile isAttrError,
                        @Cached ReadAttributeFromModuleNode readGetattr,
                        @Cached InlinedConditionProfile customGetAttr,
                        @Cached CallNode callNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData) {
            e.expect(inliningTarget, PythonBuiltinClassType.AttributeError, isAttrError);
            Object getAttr = readGetattr.execute(frame, self, T___GETATTR__);
            if (customGetAttr.profile(inliningTarget, getAttr != PNone.NO_VALUE)) {
                return callNode.execute(frame, getAttr, key);
            } else {
                Object saved = BoundaryCallContext.enter(frame, boundaryCallData);
                try {
                    throw raiseModuleAttributeError(inliningTarget, self, key);
                } finally {
                    BoundaryCallContext.exit(frame, boundaryCallData, saved);
                }
            }
        }
    }

    @TruffleBoundary
    private static @Nullable Object getModuleSpecFileOriginObject(@Nullable Object spec) {
        if (spec == null) {
            return null;
        }
        Object hasLocation = PyObjectLookupAttr.executeUncached(spec, T_HAS_LOCATION);
        if (hasLocation == PNone.NO_VALUE || !PyObjectIsTrueNode.executeUncached(hasLocation)) {
            return null;
        }
        Object origin = PyObjectLookupAttr.executeUncached(spec, T_ORIGIN);
        if (origin == PNone.NO_VALUE || !PyUnicodeCheckNode.executeUncached(origin)) {
            return null;
        }
        return origin;
    }

    @TruffleBoundary
    private static boolean isModuleSpecInitializing(@Nullable Object spec) {
        if (spec == null) {
            return false;
        }
        Object value = PyObjectLookupAttr.executeUncached(spec, T__INITIALIZING);
        if (value != PNone.NO_VALUE) {
            return PyObjectIsTrueNode.executeUncached(value);
        }
        return false;
    }

    @TruffleBoundary
    private static boolean isModuleSpecUninitializedSubmodule(@Nullable Object spec, TruffleString name) {
        if (spec == null) {
            return false;
        }
        Object value = PyObjectLookupAttr.executeUncached(spec, T__UNINITIALIZED_SUBMODULES);
        if (value != PNone.NO_VALUE) {
            return PySequenceContainsNode.executeUncached(value, name);
        }
        return false;
    }

    @TruffleBoundary
    private static boolean isModulePossiblyShadowing(PythonContext context, @Nullable Object originObj) {
        if (originObj == null || Boolean.TRUE.equals(context.getOption(PythonOptions.SafePathFlag))) {
            return false;
        }
        String root = CastToTruffleStringNode.executeUncached(originObj).toJavaStringUncached();
        char sep = context.getEnv().getFileNameSeparator().charAt(0);
        int sepIdx = root.lastIndexOf(sep);
        if (sepIdx < 0) {
            return false;
        }
        if (root.substring(sepIdx + 1).equals("__init__.py")) {
            root = root.substring(0, sepIdx);
            sepIdx = root.lastIndexOf(sep);
            if (sepIdx < 0) {
                return false;
            }
        }
        root = root.substring(0, sepIdx);

        TruffleString sysPath0Ts = context.getSysPath0();
        if (sysPath0Ts == null) {
            return false;
        }
        String sysPath0 = sysPath0Ts.toJavaStringUncached();
        if (sysPath0.isEmpty()) {
            try {
                Object cwdObj = context.getPosixSupport().getcwd();
                sysPath0 = PosixSupportNodes.GetPathAsStringNode.executeUncached(context.getPosixSupport(), cwdObj).toJavaStringUncached();
            } catch (PosixException e) {
                return false;
            }
        }
        return sysPath0.equals(root);
    }

    @TruffleBoundary
    private static boolean isPossiblyShadowingStdlib(PythonContext context, Object modNameObj) {
        Object stdlibModules = PyObjectLookupAttr.executeUncached(context.getSysModule(), T_STDLIB_MODULE_NAMES);
        if (stdlibModules instanceof PBaseSet stdlibSet) {
            return GetItemNode.executeUncached(stdlibSet, modNameObj) != null;
        }
        return false;
    }

    @TruffleBoundary
    private static PException raiseModuleAttributeError(Node location, PythonModule self, TruffleString key) {
        PDict dict = GetDictIfExistsNode.getUncached().execute(self);
        Object modNameObj = dict != null ? GetItemNode.executeUncached(dict, T___NAME__) : null;
        if (modNameObj == null || !PyUnicodeCheckNode.executeUncached(modNameObj)) {
            throw PRaiseNode.raiseStatic(location, AttributeError, ErrorMessages.MODULE_HAS_NO_ATTR_S, key);
        }
        TruffleString moduleName = CastToTruffleStringNode.executeUncached(modNameObj);
        Object spec = GetItemNode.executeUncached(dict, T___SPEC__);
        if (spec == null) {
            throw PRaiseNode.raiseStatic(location, AttributeError, ErrorMessages.MODULE_S_HAS_NO_ATTR_S, moduleName, key);
        }

        PythonContext context = PythonContext.get(location);
        Object originObj = getModuleSpecFileOriginObject(spec);
        boolean isPossiblyShadowing = isModulePossiblyShadowing(context, originObj);
        boolean isShadowingStdlib = isPossiblyShadowing && isPossiblyShadowingStdlib(context, modNameObj);

        if (isShadowingStdlib) {
            TruffleString originStr = CastToTruffleStringNode.executeUncached(originObj);
            throw PRaiseNode.raiseStatic(location, AttributeError, T_MODULE_SHADOWING_STDLIB_ATTR_ERROR, moduleName, key, originStr, moduleName);
        }

        if (isModuleSpecInitializing(spec)) {
            if (isPossiblyShadowing) {
                TruffleString originStr = CastToTruffleStringNode.executeUncached(originObj);
                throw PRaiseNode.raiseStatic(location, AttributeError, T_MODULE_SHADOWING_THIRD_PARTY_ATTR_ERROR, moduleName, key, originStr);
            } else if (originObj != null) {
                TruffleString originStr = CastToTruffleStringNode.executeUncached(originObj);
                throw PRaiseNode.raiseStatic(location, AttributeError, ErrorMessages.MODULE_PARTIALLY_INITIALIZED_S_FROM_S_HAS_NO_ATTR_S, moduleName, originStr, key);
            } else {
                throw PRaiseNode.raiseStatic(location, AttributeError, ErrorMessages.MODULE_PARTIALLY_INITIALIZED_S_HAS_NO_ATTR_S, moduleName, key);
            }
        }

        if (isModuleSpecUninitializedSubmodule(spec, key)) {
            throw PRaiseNode.raiseStatic(location, AttributeError, T_CANNOT_ACCESS_SUBMODULE_CIRCULAR, key, moduleName);
        }
        throw PRaiseNode.raiseStatic(location, AttributeError, ErrorMessages.MODULE_S_HAS_NO_ATTR_S, moduleName, key);
    }

    @TruffleBoundary
    public static Object handleImportFromFailure(PythonContext context, Object module, TruffleString name) {
        Object modNameObj = PyObjectLookupAttr.executeUncached(module, T___NAME__);
        if (modNameObj == PNone.NO_VALUE || !PyUnicodeCheckNode.executeUncached(modNameObj)) {
            modNameObj = null;
        } else {
            TruffleString modNameStr = CastToTruffleStringNode.executeUncached(modNameObj);
            TruffleString fullname = StringUtils.cat(modNameStr, T_DOT, name);
            Object imported = GetItemNode.executeUncached(context.getSysModules(), fullname);
            if (imported != null && imported != PNone.NONE) {
                return imported;
            }
        }

        Object modNameOrUnknown = modNameObj != null ? modNameObj : T_UNKNOWN_MODULE_NAME;
        Object importErrName = modNameObj != null ? modNameObj : PNone.NONE;
        TruffleString reprName = PyObjectReprAsTruffleStringNode.executeUncached(name);
        TruffleString reprModName = PyObjectReprAsTruffleStringNode.executeUncached(modNameOrUnknown);

        Object spec = PyObjectLookupAttr.executeUncached(module, T___SPEC__);
        if (spec == PNone.NO_VALUE) {
            throw raiseImportFromError(name, importErrName, PNone.NONE, T_CANNOT_IMPORT_UNKNOWN_LOCATION, reprName, reprModName);
        }

        Object originObj = getModuleSpecFileOriginObject(spec);
        boolean isPossiblyShadowing = isModulePossiblyShadowing(context, originObj);
        boolean isShadowingStdlib = isPossiblyShadowing && isPossiblyShadowingStdlib(context, modNameOrUnknown);

        if (originObj == null && module instanceof PythonModule pyMod) {
            PDict dict = GetDictIfExistsNode.getUncached().execute(pyMod);
            Object fileObj = dict != null ? GetItemNode.executeUncached(dict, T___FILE__) : null;
            if (fileObj != null && PyUnicodeCheckNode.executeUncached(fileObj)) {
                originObj = fileObj;
            }
        }

        Object importErrPath = originObj != null ? originObj : PNone.NONE;
        if (isShadowingStdlib) {
            TruffleString reprOrigin = PyObjectReprAsTruffleStringNode.executeUncached(originObj);
            throw raiseImportFromError(name, importErrName, importErrPath, T_CANNOT_IMPORT_SHADOWING_STDLIB, reprName, reprModName, reprOrigin, reprModName);
        }

        if (isModuleSpecInitializing(spec)) {
            if (isPossiblyShadowing) {
                TruffleString reprOrigin = PyObjectReprAsTruffleStringNode.executeUncached(originObj);
                throw raiseImportFromError(name, importErrName, importErrPath, T_CANNOT_IMPORT_SHADOWING_THIRD_PARTY, reprName, reprModName, reprOrigin);
            } else if (originObj != null) {
                TruffleString originStr = CastToTruffleStringNode.executeUncached(originObj);
                throw raiseImportFromError(name, importErrName, importErrPath, T_CANNOT_IMPORT_CIRCULAR_WITH_ORIGIN, reprName, reprModName, originStr);
            } else {
                throw raiseImportFromError(name, importErrName, importErrPath, T_CANNOT_IMPORT_CIRCULAR_NO_ORIGIN, reprName, reprModName);
            }
        }

        if (originObj != null) {
            TruffleString originStr = CastToTruffleStringNode.executeUncached(originObj);
            throw raiseImportFromError(name, importErrName, importErrPath, T_CANNOT_IMPORT_WITH_ORIGIN, reprName, reprModName, originStr);
        } else {
            throw raiseImportFromError(name, importErrName, importErrPath, T_CANNOT_IMPORT_UNKNOWN_LOCATION, reprName, reprModName);
        }
    }

    private static PException raiseImportFromError(TruffleString nameFrom, Object modName, Object origin, TruffleString format, Object... formatArgs) {
        throw PConstructAndRaiseNode.getUncached().raiseImportErrorWithModuleAndNameFrom(null, modName, origin, nameFrom, format, formatArgs);
    }

    // GR-67751: Should be HandleGetattrExceptionNode.Lazy but that fails to compile
    @GenerateInline
    @GenerateCached(false)
    public abstract static class LazyHandleGetattrExceptionNode extends Node {

        public final HandleGetattrExceptionNode get(Node inliningTarget) {
            return execute(inliningTarget);
        }

        abstract HandleGetattrExceptionNode execute(Node inliningTarget);

        @Specialization
        static HandleGetattrExceptionNode doIt(@Cached(inline = false) HandleGetattrExceptionNode node) {
            return node;
        }
    }

    @Builtin(name = J___ANNOTATIONS__, minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true, allowsDelete = true)
    @GenerateNodeFactory
    abstract static class AnnotationsNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(VirtualFrame frame, Object self, @SuppressWarnings("unused") Object value,
                        @Bind Node inliningTarget,
                        @Shared("read") @Cached ReadAttributeFromObjectNode read,
                        @Shared("write") @Cached WriteAttributeToObjectNode write,
                        @Cached InlinedBranchProfile createAnnotations) {
            Object annotations = read.execute(frame, self, T___ANNOTATIONS__);
            if (annotations == PNone.NO_VALUE) {
                createAnnotations.enter(inliningTarget);
                annotations = PFactory.createDict(PythonLanguage.get(inliningTarget));
                write.execute(self, T___ANNOTATIONS__, annotations);
            }
            return annotations;
        }

        @Specialization(guards = "isDeleteMarker(value)")
        static Object delete(VirtualFrame frame, Object self, @SuppressWarnings("unused") Object value,
                        @Bind Node inliningTarget,
                        @Shared("read") @Cached ReadAttributeFromObjectNode read,
                        @Shared("write") @Cached WriteAttributeToObjectNode write,
                        @Cached PRaiseNode raiseNode) {
            Object annotations = read.execute(frame, self, T___ANNOTATIONS__);
            if (annotations == PNone.NO_VALUE) {
                throw raiseNode.raise(inliningTarget, AttributeError, new Object[]{T___ANNOTATIONS__});
            }
            write.execute(self, T___ANNOTATIONS__, PNone.NO_VALUE);
            return PNone.NONE;
        }

        @Fallback
        static Object set(Object self, Object value,
                        @Shared("write") @Cached WriteAttributeToObjectNode write) {
            write.execute(self, T___ANNOTATIONS__, value);
            return PNone.NONE;
        }
    }

    @Slot(value = SlotKind.tp_repr, isComplex = true)
    @GenerateNodeFactory
    abstract static class ReprNode extends PythonUnaryBuiltinNode {

        public static final TruffleString T__MODULE_REPR = tsLiteral("_module_repr");

        @Specialization
        Object repr(VirtualFrame frame, Object self,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectCallMethodObjArgs callMethod) {
            return callMethod.execute(frame, inliningTarget, context.getImportlib(), T__MODULE_REPR, self);
        }
    }
}
