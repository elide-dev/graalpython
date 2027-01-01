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
package com.oracle.graal.python.builtins.modules.lzma;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;
import static com.oracle.graal.python.runtime.NativeLZMASupport.CHECK_CRC32_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.CHECK_CRC64_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.CHECK_ID_MAX_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.CHECK_NONE_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.CHECK_SHA256_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.CHECK_UNKNOWN_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_ARMTHUMB_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_ARM_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_DELTA_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_IA64_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_LZMA1_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_LZMA2_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_POWERPC_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_SPARC_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FILTER_X86_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FORMAT_ALONE_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FORMAT_AUTO_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FORMAT_RAW_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.FORMAT_XZ_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.MF_BT2_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.MF_BT3_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.MF_BT4_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.MF_HC3_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.MF_HC4_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.MODE_FAST_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.MODE_NORMAL_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.PRESET_DEFAULT_INDEX;
import static com.oracle.graal.python.runtime.NativeLZMASupport.PRESET_EXTREME_INDEX;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.List;

import org.graalvm.shadowed.org.tukaani.xz.FilterOptions;
import org.graalvm.shadowed.org.tukaani.xz.LZMA2Options;
import org.graalvm.shadowed.org.tukaani.xz.XZ;
import org.graalvm.shadowed.org.tukaani.xz.XZOutputStream;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.Python3Core;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.bytes.BytesNodes;
import com.oracle.graal.python.builtins.objects.bytes.PBytes;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.lib.PyNumberAsSizeNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.nodes.util.CastToJavaLongLossyNode;
import com.oracle.graal.python.runtime.NativeLZMASupport;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(defineModule = LZMAModuleBuiltins.J__LZMA)
public final class LZMAModuleBuiltins extends PythonBuiltins {

    public static final String J__LZMA = "_lzma";
    public static final TruffleString T__LZMA = tsLiteral(J__LZMA);

    public static final TruffleString T_LZMA_JAVA_ERROR = tsLiteral("This feature is only supported with native library being loaded. Please install 'lzma' library in your system.");

    // defined in '_lzmamodule.c'
    public static final int INITIAL_BUFFER_SIZE = 8192;

    public static final int CHECK_NONE = XZ.CHECK_NONE;
    public static final int CHECK_CRC32 = XZ.CHECK_CRC32;
    public static final int CHECK_CRC64 = XZ.CHECK_CRC64;
    public static final int CHECK_SHA256 = XZ.CHECK_SHA256;
    // that's only defined in the native 'lzma/check.h' header
    public static final int CHECK_ID_MAX = 15;
    public static final int CHECK_UNKNOWN = CHECK_ID_MAX + 1;

    /**
     * that's defined in the native 'lzma/check.h' header and in the condition of
     *
     * @see XZOutputStream#updateFilters(FilterOptions)
     */
    public static final int LZMA_FILTERS_MAX = 4;

    // that's only defined in the native 'lzma/container.h' header
    public static final int LZMA_TELL_NO_CHECK = 0x01;
    public static final int LZMA_TELL_ANY_CHECK = 0x04;
    public static final int LZMA_IGNORE_CHECK = 0x10;

    public static final long PRESET_DEFAULT = LZMA2Options.PRESET_DEFAULT;
    public static final long PRESET_EXTREME = LZMA2Options.PRESET_MAX;

    public static final int MODE_FAST = LZMA2Options.MODE_FAST;
    public static final int MODE_NORMAL = LZMA2Options.MODE_NORMAL;

    /*
     * filter options; not exposed by the Java lib, so define manually; they are abstracted anyway
     */
    @CompilationFinal(dimensions = 1) public static final long[] FILTERS = {
                    0x20, // FILTER_LZMA1
                    0x21, // FILTER_LZMA2
                    0x03, // FILTER_DELTA
                    0x04, // FILTER_X86
                    0x05, // FILTER_POWERPC
                    0x06, // FILTER_IA64
                    0x07, // FILTER_ARM
                    0x08, // FILTER_ARMTHUMB
                    0x09, // FILTER_SPARC
    };

    public static final int MF_HC3 = LZMA2Options.MF_HC4 - 1;
    public static final int MF_HC4 = LZMA2Options.MF_HC4;
    public static final int MF_BT2 = LZMA2Options.MF_BT4 - 2;
    public static final int MF_BT3 = LZMA2Options.MF_BT4 - 1;
    public static final int MF_BT4 = LZMA2Options.MF_BT4;

    // defined in '_lzmamodule.c'
    public static final int FORMAT_AUTO = 0;
    public static final int FORMAT_XZ = 1;
    public static final int FORMAT_ALONE = 2;
    public static final int FORMAT_RAW = 3;

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return LZMAModuleBuiltinsFactory.getFactories();
    }

    @Override
    public void initialize(Python3Core core) {
        super.initialize(core);
    }

    @Override
    public void postInitialize(Python3Core c) {
        super.postInitialize(c);
        NativeLZMASupport lzmaSupport = c.getContext().getNativeLZMASupport();
        PythonModule lzmaModule = c.lookupBuiltinModule(T__LZMA);
        int formatAuto = FORMAT_AUTO;
        int formatXz = FORMAT_XZ;
        int formatAlone = FORMAT_ALONE;
        int formatRaw = FORMAT_RAW;
        int checkNone = CHECK_NONE;
        int checkCrc32 = CHECK_CRC32;
        int checkCrc64 = CHECK_CRC64;
        int checkSha256 = CHECK_SHA256;
        int checkIdMax = CHECK_ID_MAX;
        int checkUnknown = CHECK_UNKNOWN;
        int mfHc3 = MF_HC3;
        int mfHc4 = MF_HC4;
        int mfBt2 = MF_BT2;
        int mfBt3 = MF_BT3;
        int mfBt4 = MF_BT4;
        int modeFast = MODE_FAST;
        int modeNormal = MODE_NORMAL;
        long presetDefault = PRESET_DEFAULT;
        long presetExtreme = PRESET_EXTREME;
        if (lzmaSupport.isAvailable()) {
            int[] formats = new int[4];
            int[] checks = new int[6];
            int[] mfs = new int[5];
            int[] modes = new int[2];
            long[] preset = new long[2];
            try {
                lzmaSupport.getMacros(formats,
                                checks, FILTERS,
                                mfs, modes, preset);
                formatAuto = formats[FORMAT_AUTO_INDEX];
                formatXz = formats[FORMAT_XZ_INDEX];
                formatAlone = formats[FORMAT_ALONE_INDEX];
                formatRaw = formats[FORMAT_RAW_INDEX];
                checkNone = checks[CHECK_NONE_INDEX];
                checkCrc32 = checks[CHECK_CRC32_INDEX];
                checkCrc64 = checks[CHECK_CRC64_INDEX];
                checkSha256 = checks[CHECK_SHA256_INDEX];
                checkIdMax = checks[CHECK_ID_MAX_INDEX];
                checkUnknown = checks[CHECK_UNKNOWN_INDEX];
                mfHc3 = mfs[MF_HC3_INDEX];
                mfHc4 = mfs[MF_HC4_INDEX];
                mfBt2 = mfs[MF_BT2_INDEX];
                mfBt3 = mfs[MF_BT3_INDEX];
                mfBt4 = mfs[MF_BT4_INDEX];
                modeFast = modes[MODE_FAST_INDEX];
                modeNormal = modes[MODE_NORMAL_INDEX];
                presetDefault = preset[PRESET_DEFAULT_INDEX];
                presetExtreme = preset[PRESET_EXTREME_INDEX];
            } catch (UnsupportedOperationException e) {
                lzmaSupport.setNotAvailable();
                // ignore and proceed without native lzma support and use the java port.
            }
        }
        lzmaModule.setAttribute(tsLiteral("CHECK_NONE"), checkNone);
        lzmaModule.setAttribute(tsLiteral("CHECK_CRC32"), checkCrc32);
        lzmaModule.setAttribute(tsLiteral("CHECK_CRC64"), checkCrc64);
        lzmaModule.setAttribute(tsLiteral("CHECK_SHA256"), checkSha256);
        lzmaModule.setAttribute(tsLiteral("CHECK_ID_MAX"), checkIdMax);
        lzmaModule.setAttribute(tsLiteral("CHECK_UNKNOWN"), checkUnknown);
        lzmaModule.setAttribute(tsLiteral("FILTER_LZMA1"), FILTERS[FILTER_LZMA1_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FILTER_LZMA2"), FILTERS[FILTER_LZMA2_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FILTER_DELTA"), FILTERS[FILTER_DELTA_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FILTER_X86"), FILTERS[FILTER_X86_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FILTER_POWERPC"), FILTERS[FILTER_POWERPC_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FILTER_IA64"), FILTERS[FILTER_IA64_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FILTER_ARM"), FILTERS[FILTER_ARM_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FILTER_ARMTHUMB"), FILTERS[FILTER_ARMTHUMB_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FILTER_SPARC"), FILTERS[FILTER_SPARC_INDEX]);
        lzmaModule.setAttribute(tsLiteral("FORMAT_AUTO"), formatAuto);
        lzmaModule.setAttribute(tsLiteral("FORMAT_XZ"), formatXz);
        lzmaModule.setAttribute(tsLiteral("FORMAT_ALONE"), formatAlone);
        lzmaModule.setAttribute(tsLiteral("FORMAT_RAW"), formatRaw);
        lzmaModule.setAttribute(tsLiteral("PRESET_DEFAULT"), presetDefault);
        lzmaModule.setAttribute(tsLiteral("PRESET_EXTREME"), presetExtreme);
        lzmaModule.setAttribute(tsLiteral("MODE_FAST"), modeFast);
        lzmaModule.setAttribute(tsLiteral("MODE_NORMAL"), modeNormal);
        lzmaModule.setAttribute(tsLiteral("MF_BT2"), mfBt2);
        lzmaModule.setAttribute(tsLiteral("MF_BT3"), mfBt3);
        lzmaModule.setAttribute(tsLiteral("MF_BT4"), mfBt4);
        lzmaModule.setAttribute(tsLiteral("MF_HC3"), mfHc3);
        lzmaModule.setAttribute(tsLiteral("MF_HC4"), mfHc4);
    }

    @Builtin(name = "is_check_supported", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class IsCheckSupportedNode extends PythonUnaryBuiltinNode {

        @Specialization
        static boolean doInt(VirtualFrame frame, Object checkID,
                        @Bind Node inliningTarget,
                        @Cached PyNumberAsSizeNode asSizeNode,
                        @Cached LZMANodes.IsCheckSupported isCheckSupported) {
            return isCheckSupported.execute(inliningTarget, asSizeNode.executeExact(frame, inliningTarget, checkID, ValueError));
        }
    }

    @Builtin(name = "_encode_filter_properties", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class EncodeFilterPropertiesNode extends PythonUnaryBuiltinNode {

        @Specialization
        static PBytes encode(VirtualFrame frame, Object filter,
                        @Cached LZMANodes.EncodeFilterProperties encodeFilterProperties,
                        @Bind PythonLanguage language) {
            return PFactory.createBytes(language, encodeFilterProperties.execute(frame, filter));
        }
    }

    @Builtin(name = "_decode_filter_properties", minNumOfPositionalArgs = 2, maxNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    abstract static class DecodeFilterPropertiesNode extends PythonBinaryBuiltinNode {

        @Specialization
        static PDict encode(VirtualFrame frame, Object id, Object encodedProps,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached CastToJavaLongLossyNode toLong,
                        @Cached BytesNodes.ToBytesNode toBytes,
                        @Cached LZMANodes.DecodeFilterProperties decodeFilterProperties) {
            byte[] bytes = toBytes.execute(frame, encodedProps);
            PDict dict = PFactory.createDict(language);
            decodeFilterProperties.execute(frame, toLong.execute(inliningTarget, id), bytes, dict);
            return dict;
        }
    }
}
