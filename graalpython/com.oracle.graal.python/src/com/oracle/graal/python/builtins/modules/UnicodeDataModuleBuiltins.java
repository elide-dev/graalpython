/*
 * Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.builtins.modules;

import static com.oracle.graal.python.nodes.BuiltinNames.J_UNICODEDATA;
import static com.oracle.graal.python.nodes.BuiltinNames.T_UNICODEDATA;
import static com.oracle.graal.python.nodes.BuiltinNames.T___GRAALPYTHON__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___MODULE__;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.T___QUALNAME__;
import static com.oracle.graal.python.nodes.StringLiterals.T_EMPTY_STRING;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.KeyError;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.ValueError;
import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;
import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.List;

import org.graalvm.shadowed.com.ibm.icu.lang.UCharacter;
import org.graalvm.shadowed.com.ibm.icu.lang.UCharacter.DecompositionType;
import org.graalvm.shadowed.com.ibm.icu.lang.UCharacterDirection;
import org.graalvm.shadowed.com.ibm.icu.lang.UProperty;
import org.graalvm.shadowed.com.ibm.icu.text.Normalizer2;
import org.graalvm.shadowed.com.ibm.icu.util.VersionInfo;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.Python3Core;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.builtins.objects.object.PythonObject;
import com.oracle.graal.python.builtins.objects.str.StringUtils;
import com.oracle.graal.python.builtins.objects.type.PythonAbstractClass;
import com.oracle.graal.python.builtins.objects.type.PythonClass;
import com.oracle.graal.python.lib.PyObjectCallMethodObjArgs;
import com.oracle.graal.python.lib.PyObjectGetAttr;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.object.GetOrCreateDictNode;
import com.oracle.graal.python.nodes.object.BuiltinClassProfiles.IsBuiltinObjectProfile;
import com.oracle.graal.python.runtime.ExecutionContext.BoundaryCallContext;
import com.oracle.graal.python.runtime.IndirectCallData.BoundaryCallData;
import com.oracle.graal.python.runtime.PythonOptions;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.nodes.statement.AbstractImportNode;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.strings.TruffleString.FromJavaStringNode;
import com.oracle.truffle.api.strings.TruffleString.ToJavaStringNode;

@CoreFunctions(defineModule = J_UNICODEDATA)
public final class UnicodeDataModuleBuiltins extends PythonBuiltins {
    private static final TruffleString T__CPYTHON_UNICODEDATA = toTruffleStringUncached("_cpython_unicodedata");
    private static final TruffleString T_LOOKUP = toTruffleStringUncached("lookup");
    private static final TruffleString T_UCD_3_2_0 = toTruffleStringUncached("ucd_3_2_0");
    private static final TruffleString T_UNIDATA_VERSION = toTruffleStringUncached("unidata_version");

    // Pre-allocated general category short names (avoids allocating TruffleStrings across 1.1M codepoints)
    private static final TruffleString T_CAT_CN = tsLiteral("Cn");
    private static final TruffleString T_CAT_LU = tsLiteral("Lu");
    private static final TruffleString T_CAT_LL = tsLiteral("Ll");
    private static final TruffleString T_CAT_LT = tsLiteral("Lt");
    private static final TruffleString T_CAT_LM = tsLiteral("Lm");
    private static final TruffleString T_CAT_LO = tsLiteral("Lo");
    private static final TruffleString T_CAT_MN = tsLiteral("Mn");
    private static final TruffleString T_CAT_ME = tsLiteral("Me");
    private static final TruffleString T_CAT_MC = tsLiteral("Mc");
    private static final TruffleString T_CAT_ND = tsLiteral("Nd");
    private static final TruffleString T_CAT_NL = tsLiteral("Nl");
    private static final TruffleString T_CAT_NO = tsLiteral("No");
    private static final TruffleString T_CAT_ZS = tsLiteral("Zs");
    private static final TruffleString T_CAT_ZL = tsLiteral("Zl");
    private static final TruffleString T_CAT_ZP = tsLiteral("Zp");
    private static final TruffleString T_CAT_CC = tsLiteral("Cc");
    private static final TruffleString T_CAT_CF = tsLiteral("Cf");
    private static final TruffleString T_CAT_CO = tsLiteral("Co");
    private static final TruffleString T_CAT_CS = tsLiteral("Cs");
    private static final TruffleString T_CAT_PD = tsLiteral("Pd");
    private static final TruffleString T_CAT_PS = tsLiteral("Ps");
    private static final TruffleString T_CAT_PE = tsLiteral("Pe");
    private static final TruffleString T_CAT_PC = tsLiteral("Pc");
    private static final TruffleString T_CAT_PO = tsLiteral("Po");
    private static final TruffleString T_CAT_SM = tsLiteral("Sm");
    private static final TruffleString T_CAT_SC = tsLiteral("Sc");
    private static final TruffleString T_CAT_SK = tsLiteral("Sk");
    private static final TruffleString T_CAT_SO = tsLiteral("So");
    private static final TruffleString T_CAT_PI = tsLiteral("Pi");
    private static final TruffleString T_CAT_PF = tsLiteral("Pf");

    // Pre-allocated bidirectional class short names
    private static final TruffleString T_BIDI_L = tsLiteral("L");
    private static final TruffleString T_BIDI_R = tsLiteral("R");
    private static final TruffleString T_BIDI_EN = tsLiteral("EN");
    private static final TruffleString T_BIDI_ES = tsLiteral("ES");
    private static final TruffleString T_BIDI_ET = tsLiteral("ET");
    private static final TruffleString T_BIDI_AN = tsLiteral("AN");
    private static final TruffleString T_BIDI_CS = tsLiteral("CS");
    private static final TruffleString T_BIDI_B = tsLiteral("B");
    private static final TruffleString T_BIDI_S = tsLiteral("S");
    private static final TruffleString T_BIDI_WS = tsLiteral("WS");
    private static final TruffleString T_BIDI_ON = tsLiteral("ON");
    private static final TruffleString T_BIDI_LRE = tsLiteral("LRE");
    private static final TruffleString T_BIDI_LRO = tsLiteral("LRO");
    private static final TruffleString T_BIDI_AL = tsLiteral("AL");
    private static final TruffleString T_BIDI_RLE = tsLiteral("RLE");
    private static final TruffleString T_BIDI_RLO = tsLiteral("RLO");
    private static final TruffleString T_BIDI_PDF = tsLiteral("PDF");
    private static final TruffleString T_BIDI_NSM = tsLiteral("NSM");
    private static final TruffleString T_BIDI_BN = tsLiteral("BN");
    private static final TruffleString T_BIDI_FSI = tsLiteral("FSI");
    private static final TruffleString T_BIDI_LRI = tsLiteral("LRI");
    private static final TruffleString T_BIDI_RLI = tsLiteral("RLI");
    private static final TruffleString T_BIDI_PDI = tsLiteral("PDI");

    // Pre-allocated East Asian Width short names
    private static final TruffleString T_EA_A = tsLiteral("A");
    private static final TruffleString T_EA_F = tsLiteral("F");
    private static final TruffleString T_EA_H = tsLiteral("H");
    private static final TruffleString T_EA_NA = tsLiteral("Na");
    private static final TruffleString T_EA_N = tsLiteral("N");
    private static final TruffleString T_EA_W = tsLiteral("W");

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return UnicodeDataModuleBuiltinsFactory.getFactories();
    }

    // Must not be used at image build time because ICU is --initialize-at-run-time
    private static String getUnicodeVersion() {
        VersionInfo version = UCharacter.getUnicodeVersion();
        return Integer.toString(version.getMajor()) + '.' +
                        version.getMinor() + '.' +
                        version.getMicro();
    }

    /**
     * Returns the name of a Unicode codepoint or null if the name is unknown. Unlike CPython we
     * skip all codepoint in the private use areas.
     */
    public static String getUnicodeName(int cp) {
        if (cp <= 0x1F || (0x7F <= cp && cp <= 0x9F) || (0xD800 <= cp && cp <= 0xF8FF) || (0xF0000 <= cp && cp <= 0x10FFFF)) {
            return null;
        }
        return getUnicodeNameTB(cp);
    }

    @TruffleBoundary
    private static String getUnicodeNameTB(int cp) {
        int type = UCharacter.getType(cp);
        if (type == UCharacter.UNASSIGNED || type == UCharacter.CONTROL || type == UCharacter.PRIVATE_USE || type == UCharacter.SURROGATE) {
            return null;
        }
        return UCharacter.getName(cp);
    }

    @Override
    public void postInitialize(Python3Core core) {
        super.postInitialize(core);
        PythonModule self = core.lookupBuiltinModule(T_UNICODEDATA);
        self.setAttribute(T_UNIDATA_VERSION, toTruffleStringUncached(getUnicodeVersion()));
        if (core.getLanguage().getEngineOption(PythonOptions.UnicodeCharacterDatabaseNativeFallback)) {
            PyObjectCallMethodObjArgs.executeUncached(core.lookupBuiltinModule(T___GRAALPYTHON__), toTruffleStringUncached("import_current_as_named_module_with_delegate"),
                            /* module_name= */ T_UNICODEDATA,
                            /* delegate_name= */ T__CPYTHON_UNICODEDATA,
                            /* delegate_attributes= */ PFactory.createList(core.getLanguage(), new Object[]{T_UCD_3_2_0}),
                            /* owner_globals= */ GetOrCreateDictNode.executeUncached(self));
        } else {
            self.setAttribute(T_UCD_3_2_0, createUCDCompatibilityObject(core, self));
        }
    }

    private static PythonObject createUCDCompatibilityObject(Python3Core core, PythonModule self) {
        TruffleString t_ucd = toTruffleStringUncached("UCD");
        PythonClass clazz = PFactory.createPythonClassAndFixupSlots(null, core.getLanguage(), t_ucd, PythonBuiltinClassType.PythonObject,
                        new PythonAbstractClass[]{core.lookupType(PythonBuiltinClassType.PythonObject)});
        for (String s : new String[]{"normalize", "is_normalized", "lookup", "name", "bidirectional", "category", "combining", "east_asian_width", "decomposition", "digit", "decimal"}) {
            TruffleString ts = toTruffleStringUncached(s);
            clazz.setAttribute(ts, PFactory.createStaticmethodFromCallableObj(core.getLanguage(), self.getAttribute(ts)));
        }
        clazz.setAttribute(T___MODULE__, T_UNICODEDATA);
        clazz.setAttribute(T___QUALNAME__, t_ucd);
        PythonObject obj = PFactory.createPythonObject(clazz, clazz.getInstanceShape());
        obj.setAttribute(T_UNIDATA_VERSION, toTruffleStringUncached("3.2.0"));
        return obj;
    }

    static final int NORMALIZER_FORM_COUNT = 4;

    @TruffleBoundary
    static Normalizer2 getNormalizer(TruffleString form) {
        return switch (form.toJavaStringUncached()) {
            case "NFC" -> Normalizer2.getNFCInstance();
            case "NFKC" -> Normalizer2.getNFKCInstance();
            case "NFD" -> Normalizer2.getNFDInstance();
            case "NFKD" -> Normalizer2.getNFKDInstance();
            default -> null;
        };
    }

    // unicodedata.normalize(form, unistr)
    @Builtin(name = "normalize", minNumOfPositionalArgs = 2, parameterNames = {"form", "unistr"})
    @ArgumentClinic(name = "form", conversion = ArgumentClinic.ClinicConversion.TString)
    @ArgumentClinic(name = "unistr", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    @ImportStatic(UnicodeDataModuleBuiltins.class)
    abstract static class NormalizeNode extends PythonBinaryClinicBuiltinNode {
        @Specialization(guards = {"cachedNormalizer != null", "stringEquals(form, cachedForm, equalNode)"}, limit = "NORMALIZER_FORM_COUNT")
        static TruffleString normalize(@SuppressWarnings("unused") TruffleString form, TruffleString unistr,
                        @SuppressWarnings("unused") @Cached("form") TruffleString cachedForm,
                        @Cached("getNormalizer(cachedForm)") Normalizer2 cachedNormalizer,
                        @SuppressWarnings("unused") @Cached TruffleString.EqualNode equalNode,
                        @Cached TruffleString.GetCodeRangeNode getCodeRangeNode,
                        @Cached ToJavaStringNode toJavaStringNode,
                        @Exclusive @Cached FromJavaStringNode fromJavaStringNode) {
            if (getCodeRangeNode.execute(unistr, TS_ENCODING) == TruffleString.CodeRange.ASCII) {
                return unistr;
            }
            String normalized = normalizeIfNeeded(toJavaStringNode.execute(unistr), cachedNormalizer);
            if (normalized == null) {
                return unistr;
            }
            return fromJavaStringNode.execute(normalized, TS_ENCODING);
        }

        @Specialization(guards = "getNormalizer(form) == null")
        static TruffleString invalidForm(@SuppressWarnings("unused") TruffleString form, @SuppressWarnings("unused") TruffleString unistr,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, ValueError, ErrorMessages.INVALID_NORMALIZATION_FORM);
        }

        @TruffleBoundary
        private static String normalizeIfNeeded(String str, Normalizer2 normalizer) {
            if (normalizer.isNormalized(str)) {
                return null;
            }
            return normalizer.normalize(str);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.NormalizeNodeClinicProviderGen.INSTANCE;
        }
    }

    // unicodedata.is_normalized(form, unistr)
    @Builtin(name = "is_normalized", minNumOfPositionalArgs = 2, parameterNames = {"form", "unistr"})
    @ArgumentClinic(name = "form", conversion = ArgumentClinic.ClinicConversion.TString)
    @ArgumentClinic(name = "unistr", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    @ImportStatic(UnicodeDataModuleBuiltins.class)
    abstract static class IsNormalizedNode extends PythonBinaryClinicBuiltinNode {
        @Specialization(guards = {"cachedNormalizer != null", "stringEquals(form, cachedForm, equalNode)"}, limit = "NORMALIZER_FORM_COUNT")
        static boolean isNormalized(@SuppressWarnings("unused") TruffleString form, TruffleString unistr,
                        @SuppressWarnings("unused") @Cached("form") TruffleString cachedForm,
                        @Cached("getNormalizer(cachedForm)") Normalizer2 cachedNormalizer,
                        @SuppressWarnings("unused") @Cached TruffleString.EqualNode equalNode,
                        @Cached TruffleString.GetCodeRangeNode getCodeRangeNode,
                        @Cached ToJavaStringNode toJavaStringNode) {
            if (getCodeRangeNode.execute(unistr, TS_ENCODING) == TruffleString.CodeRange.ASCII) {
                return true;
            }
            return isNormalizedBoundary(toJavaStringNode.execute(unistr), cachedNormalizer);
        }

        @TruffleBoundary
        private static boolean isNormalizedBoundary(String str, Normalizer2 normalizer) {
            return normalizer.isNormalized(str);
        }

        @Specialization(guards = "getNormalizer(form) == null")
        static TruffleString invalidForm(@SuppressWarnings("unused") TruffleString form, @SuppressWarnings("unused") TruffleString unistr,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, ValueError, ErrorMessages.INVALID_NORMALIZATION_FORM);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.IsNormalizedNodeClinicProviderGen.INSTANCE;
        }
    }

    // unicodedata.lookup(name)
    @Builtin(name = "lookup", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"name"})
    @ArgumentClinic(name = "name", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    abstract static class LookupNode extends PythonUnaryClinicBuiltinNode {

        private static final int NAME_MAX_LENGTH = 256;

        @Specialization
        static Object lookup(VirtualFrame frame, TruffleString name,
                        @Bind PythonLanguage lang,
                        @Bind Node inliningTarget,
                        @Cached ToJavaStringNode toJavaStringNode,
                        @Cached TruffleString.FromCodePointNode fromCodePointNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData) {
            String nameString = toJavaStringNode.execute(name);
            if (nameString.length() > NAME_MAX_LENGTH) {
                throw PRaiseNode.raiseStatic(inliningTarget, KeyError, ErrorMessages.NAME_TOO_LONG);
            }

            int codepoint = lookupCodePointBoundary(nameString);
            if (codepoint >= 0) {
                return fromCodePointNode.execute(codepoint, TS_ENCODING, true);
            }

            Object saved = BoundaryCallContext.enter(frame, boundaryCallData);
            try {
                Object result = lookupNamedSequenceBoundary(lang, name);
                if (result != null) {
                    return result;
                }
            } finally {
                BoundaryCallContext.exit(frame, boundaryCallData, saved);
            }
            throw PRaiseNode.raiseStatic(inliningTarget, KeyError, ErrorMessages.UNDEFINED_CHARACTER_NAME, name);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.LookupNodeClinicProviderGen.INSTANCE;
        }

        @TruffleBoundary
        private static int lookupCodePointBoundary(String unicodeName) {
            return StringUtils.getCodePoint(unicodeName);
        }

        @TruffleBoundary
        private static Object lookupNamedSequenceBoundary(PythonLanguage lang, TruffleString name) {
            return lookupNamedSequenceFromFallback(lang, name);
        }

        private static Object lookupNamedSequenceFromFallback(PythonLanguage lang, TruffleString name) {
            if (lang.getEngineOption(PythonOptions.UnicodeCharacterDatabaseNativeFallback)) {
                try {
                    PythonModule cpythonUnicodeData = AbstractImportNode.importModule(T__CPYTHON_UNICODEDATA);
                    Object lookup = PyObjectGetAttr.executeUncached(cpythonUnicodeData, T_LOOKUP);
                    return CallNode.executeUncached(lookup, name);
                } catch (PException e) {
                    if (!IsBuiltinObjectProfile.profileObjectUncached(e.getUnreifiedException(), PythonBuiltinClassType.ImportError)) {
                        throw e;
                    }
                }
            }
            return null;
        }
    }

    // unicodedata.name(chr, default)
    @Builtin(name = "name", minNumOfPositionalArgs = 1, parameterNames = {"chr", "default"})
    @ArgumentClinic(name = "chr", conversion = ArgumentClinic.ClinicConversion.CodePoint)
    @GenerateNodeFactory
    abstract static class NameNode extends PythonBinaryClinicBuiltinNode {

        @Specialization
        static Object name(int cp, Object defaultValue,
                        @Bind Node inliningTarget,
                        @Cached FromJavaStringNode fromJavaStringNode,
                        @Cached PRaiseNode raiseNode) {
            String result = getUnicodeName(cp);
            if (result == null) {
                if (defaultValue == PNone.NO_VALUE) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NO_SUCH_NAME);
                }
                return defaultValue;
            }
            return fromJavaStringNode.execute(result, TS_ENCODING);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.NameNodeClinicProviderGen.INSTANCE;
        }
    }

    // unicodedata.bidirectional(char)
    @Builtin(name = "bidirectional", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"chr"})
    @ArgumentClinic(name = "chr", conversion = ArgumentClinic.ClinicConversion.CodePoint)
    @GenerateNodeFactory
    abstract static class BidirectionalNode extends PythonUnaryClinicBuiltinNode {
        @Specialization
        static TruffleString bidirectional(int chr) {
            return getBidiClassName(chr);
        }

        @TruffleBoundary
        private static TruffleString getBidiClassName(int chr) {
            int dir = UCharacter.getDirection(chr);
            return switch (dir) {
                case UCharacterDirection.LEFT_TO_RIGHT -> T_BIDI_L;
                case UCharacterDirection.RIGHT_TO_LEFT -> T_BIDI_R;
                case UCharacterDirection.EUROPEAN_NUMBER -> T_BIDI_EN;
                case UCharacterDirection.EUROPEAN_NUMBER_SEPARATOR -> T_BIDI_ES;
                case UCharacterDirection.EUROPEAN_NUMBER_TERMINATOR -> T_BIDI_ET;
                case UCharacterDirection.ARABIC_NUMBER -> T_BIDI_AN;
                case UCharacterDirection.COMMON_NUMBER_SEPARATOR -> T_BIDI_CS;
                case UCharacterDirection.BLOCK_SEPARATOR -> T_BIDI_B;
                case UCharacterDirection.SEGMENT_SEPARATOR -> T_BIDI_S;
                case UCharacterDirection.WHITE_SPACE_NEUTRAL -> T_BIDI_WS;
                case UCharacterDirection.OTHER_NEUTRAL -> T_BIDI_ON;
                case UCharacterDirection.LEFT_TO_RIGHT_EMBEDDING -> T_BIDI_LRE;
                case UCharacterDirection.LEFT_TO_RIGHT_OVERRIDE -> T_BIDI_LRO;
                case UCharacterDirection.RIGHT_TO_LEFT_ARABIC -> T_BIDI_AL;
                case UCharacterDirection.RIGHT_TO_LEFT_EMBEDDING -> T_BIDI_RLE;
                case UCharacterDirection.RIGHT_TO_LEFT_OVERRIDE -> T_BIDI_RLO;
                case UCharacterDirection.POP_DIRECTIONAL_FORMAT -> T_BIDI_PDF;
                case UCharacterDirection.DIR_NON_SPACING_MARK -> T_BIDI_NSM;
                case UCharacterDirection.BOUNDARY_NEUTRAL -> T_BIDI_BN;
                case UCharacterDirection.FIRST_STRONG_ISOLATE -> T_BIDI_FSI;
                case UCharacterDirection.LEFT_TO_RIGHT_ISOLATE -> T_BIDI_LRI;
                case UCharacterDirection.RIGHT_TO_LEFT_ISOLATE -> T_BIDI_RLI;
                case UCharacterDirection.POP_DIRECTIONAL_ISOLATE -> T_BIDI_PDI;
                default -> toTruffleStringUncached(UCharacter.getPropertyValueName(UProperty.BIDI_CLASS, dir, UProperty.NameChoice.SHORT));
            };
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.BidirectionalNodeClinicProviderGen.INSTANCE;
        }
    }

    // unicodedata.category(char)
    @Builtin(name = "category", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"chr"})
    @ArgumentClinic(name = "chr", conversion = ArgumentClinic.ClinicConversion.CodePoint)
    @GenerateNodeFactory
    abstract static class CategoryNode extends PythonUnaryClinicBuiltinNode {
        @Specialization
        static TruffleString category(int chr) {
            return getCategoryName(chr);
        }

        @TruffleBoundary
        private static TruffleString getCategoryName(int chr) {
            int type = UCharacter.getType(chr);
            return switch (type) {
                case UCharacter.UNASSIGNED -> T_CAT_CN;
                case UCharacter.UPPERCASE_LETTER -> T_CAT_LU;
                case UCharacter.LOWERCASE_LETTER -> T_CAT_LL;
                case UCharacter.TITLECASE_LETTER -> T_CAT_LT;
                case UCharacter.MODIFIER_LETTER -> T_CAT_LM;
                case UCharacter.OTHER_LETTER -> T_CAT_LO;
                case UCharacter.NON_SPACING_MARK -> T_CAT_MN;
                case UCharacter.ENCLOSING_MARK -> T_CAT_ME;
                case UCharacter.COMBINING_SPACING_MARK -> T_CAT_MC;
                case UCharacter.DECIMAL_DIGIT_NUMBER -> T_CAT_ND;
                case UCharacter.LETTER_NUMBER -> T_CAT_NL;
                case UCharacter.OTHER_NUMBER -> T_CAT_NO;
                case UCharacter.SPACE_SEPARATOR -> T_CAT_ZS;
                case UCharacter.LINE_SEPARATOR -> T_CAT_ZL;
                case UCharacter.PARAGRAPH_SEPARATOR -> T_CAT_ZP;
                case UCharacter.CONTROL -> T_CAT_CC;
                case UCharacter.FORMAT -> T_CAT_CF;
                case UCharacter.PRIVATE_USE -> T_CAT_CO;
                case UCharacter.SURROGATE -> T_CAT_CS;
                case UCharacter.DASH_PUNCTUATION -> T_CAT_PD;
                case UCharacter.START_PUNCTUATION -> T_CAT_PS;
                case UCharacter.END_PUNCTUATION -> T_CAT_PE;
                case UCharacter.CONNECTOR_PUNCTUATION -> T_CAT_PC;
                case UCharacter.OTHER_PUNCTUATION -> T_CAT_PO;
                case UCharacter.MATH_SYMBOL -> T_CAT_SM;
                case UCharacter.CURRENCY_SYMBOL -> T_CAT_SC;
                case UCharacter.MODIFIER_SYMBOL -> T_CAT_SK;
                case UCharacter.OTHER_SYMBOL -> T_CAT_SO;
                case UCharacter.INITIAL_QUOTE_PUNCTUATION -> T_CAT_PI;
                case UCharacter.FINAL_QUOTE_PUNCTUATION -> T_CAT_PF;
                default -> toTruffleStringUncached(UCharacter.getPropertyValueName(UProperty.GENERAL_CATEGORY, type, UProperty.NameChoice.SHORT));
            };
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.CategoryNodeClinicProviderGen.INSTANCE;
        }
    }

    // unicodedata.combining(chr)
    @Builtin(name = "combining", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"chr"})
    @ArgumentClinic(name = "chr", conversion = ArgumentClinic.ClinicConversion.CodePoint)
    @GenerateNodeFactory
    abstract static class CombiningNode extends PythonUnaryClinicBuiltinNode {

        @Specialization
        @TruffleBoundary
        static Object combining(int codepoint) {
            return UCharacter.getCombiningClass(codepoint);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.CombiningNodeClinicProviderGen.INSTANCE;
        }
    }

    // unicodedata.decomposition(chr)
    @Builtin(name = "decomposition", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"chr"})
    @ArgumentClinic(name = "chr", conversion = ArgumentClinic.ClinicConversion.CodePoint)
    @GenerateNodeFactory
    abstract static class DecompositionNode extends PythonUnaryClinicBuiltinNode {
        @Specialization
        @TruffleBoundary
        static TruffleString decomposition(int codepoint) {
            int type = UCharacter.getIntPropertyValue(codepoint, UProperty.DECOMPOSITION_TYPE);
            if (type == DecompositionType.NONE) {
                return T_EMPTY_STRING;
            }
            String prefix = getDecompositionPrefix(type);
            // Like CPython: the mapping of the UCD decomposition field, not applied recursively,
            // and the full L V T decomposition for Hangul syllables
            Normalizer2 nfkd = Normalizer2.getNFKDInstance();
            String decomposition = isHangulSyllable(codepoint) ? nfkd.getDecomposition(codepoint) : nfkd.getRawDecomposition(codepoint);
            if (prefix == null && decomposition == null) {
                return T_EMPTY_STRING;
            }

            StringBuilder sb = new StringBuilder(24);
            if (prefix != null) {
                sb.append(prefix);
            }
            if (decomposition != null) {
                int cp;
                for (int i = 0; i < decomposition.length(); i += Character.charCount(cp)) {
                    if (!sb.isEmpty()) {
                        sb.append(' ');
                    }
                    cp = decomposition.codePointAt(i);
                    appendHex4(sb, cp);
                }
            }

            return FromJavaStringNode.getUncached().execute(sb.toString(), TS_ENCODING);
        }

        private static void appendHex4(StringBuilder sb, int cp) {
            String hex = Integer.toHexString(cp).toUpperCase();
            for (int pad = hex.length(); pad < 4; pad++) {
                sb.append('0');
            }
            sb.append(hex);
        }

        private static boolean isHangulSyllable(int codepoint) {
            return codepoint >= 0xAC00 && codepoint <= 0xD7A3;
        }

        private static String getDecompositionPrefix(int type) {
            return switch (type) {
                case DecompositionType.NOBREAK -> "<noBreak>";
                case DecompositionType.COMPAT -> "<compat>";
                case DecompositionType.SUPER -> "<super>";
                case DecompositionType.FRACTION -> "<fraction>";
                case DecompositionType.SUB -> "<sub>";
                case DecompositionType.FONT -> "<font>";
                case DecompositionType.CIRCLE -> "<circle>";
                case DecompositionType.WIDE -> "<wide>";
                case DecompositionType.VERTICAL -> "<vertical>";
                case DecompositionType.SQUARE -> "<square>";
                case DecompositionType.ISOLATED -> "<isolated>";
                case DecompositionType.FINAL -> "<final>";
                case DecompositionType.INITIAL -> "<initial>";
                case DecompositionType.MEDIAL -> "<medial>";
                case DecompositionType.SMALL -> "<small>";
                case DecompositionType.NARROW -> "<narrow>";
                default -> null;
            };
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.DecompositionNodeClinicProviderGen.INSTANCE;
        }
    }

    // unicode.east_asia_width(chr)
    @Builtin(name = "east_asian_width", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"chr"})
    @ArgumentClinic(name = "chr", conversion = ArgumentClinic.ClinicConversion.CodePoint)
    @GenerateNodeFactory
    abstract static class EastAsianWidthNode extends PythonUnaryClinicBuiltinNode {
        @Specialization
        @TruffleBoundary
        static TruffleString eastAsianWidth(int codepoint) {
            int widthNameCode = UCharacter.getIntPropertyValue(codepoint, UProperty.EAST_ASIAN_WIDTH);
            return switch (widthNameCode) {
                case UCharacter.EastAsianWidth.AMBIGUOUS -> T_EA_A;
                case UCharacter.EastAsianWidth.FULLWIDTH -> T_EA_F;
                case UCharacter.EastAsianWidth.HALFWIDTH -> T_EA_H;
                case UCharacter.EastAsianWidth.NARROW -> T_EA_NA;
                case UCharacter.EastAsianWidth.NEUTRAL -> T_EA_N;
                case UCharacter.EastAsianWidth.WIDE -> T_EA_W;
                default -> T_EMPTY_STRING; // EastAsianWidth.COUNT
            };
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.EastAsianWidthNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "digit", minNumOfPositionalArgs = 1, parameterNames = {"chr", "default"})
    @ArgumentClinic(name = "chr", conversion = ArgumentClinic.ClinicConversion.CodePoint)
    @GenerateNodeFactory
    abstract static class DigitNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        @TruffleBoundary
        static Object digit(int codepoint, Object def,
                        @Bind Node inliningTarget) {
            int numericProperty = UCharacter.getIntPropertyValue(codepoint, UProperty.NUMERIC_TYPE);
            if (numericProperty != 0 && (numericProperty & (UCharacter.NumericType.DIGIT | UCharacter.NumericType.DECIMAL)) != 0) {
                int value = UCharacter.getNumericValue(codepoint);
                if (value >= 0) {
                    return value;
                }
            }
            if (def != PNone.NO_VALUE) {
                return def;
            } else {
                throw PRaiseNode.raiseStatic(inliningTarget, ValueError, ErrorMessages.NOT_A_DIGIT);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.DigitNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "decimal", minNumOfPositionalArgs = 1, parameterNames = {"chr", "default"})
    @ArgumentClinic(name = "chr", conversion = ArgumentClinic.ClinicConversion.CodePoint)
    @GenerateNodeFactory
    abstract static class DecimalNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        @TruffleBoundary
        static Object decimal(int codepoint, Object def,
                        @Bind Node inliningTarget) {
            int numericProperty = UCharacter.getIntPropertyValue(codepoint, UProperty.NUMERIC_TYPE);
            if (numericProperty != 0 && (numericProperty & UCharacter.NumericType.DECIMAL) != 0) {
                int value = UCharacter.getNumericValue(codepoint);
                if (value >= 0) {
                    return value;
                }
            }
            if (def != PNone.NO_VALUE) {
                return def;
            } else {
                throw PRaiseNode.raiseStatic(inliningTarget, ValueError, ErrorMessages.NOT_A_DECIMAL);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return UnicodeDataModuleBuiltinsClinicProviders.DecimalNodeClinicProviderGen.INSTANCE;
        }
    }

}
