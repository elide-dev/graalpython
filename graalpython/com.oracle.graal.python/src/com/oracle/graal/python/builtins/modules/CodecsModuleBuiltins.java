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

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.DeprecationWarning;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.NotImplementedError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.RuntimeWarning;
import static com.oracle.graal.python.builtins.objects.bytes.BytesUtils.HEXDIGITS;
import static com.oracle.graal.python.builtins.objects.bytes.BytesUtils.digitValue;
import static com.oracle.graal.python.builtins.objects.str.StringUtils.byteIndexToCodepointIndex;
import static com.oracle.graal.python.builtins.objects.str.StringUtils.codepointIndexToByteIndex;
import static com.oracle.graal.python.nodes.BuiltinNames.J_ENCODE;
import static com.oracle.graal.python.nodes.BuiltinNames.J__CODECS;
import static com.oracle.graal.python.nodes.BuiltinNames.T_ASCII;
import static com.oracle.graal.python.nodes.BuiltinNames.T_CP437;
import static com.oracle.graal.python.nodes.BuiltinNames.T__CODECS_TRUFFLE;
import static com.oracle.graal.python.nodes.ErrorMessages.ARG_MUST_BE_CALLABLE;
import static com.oracle.graal.python.nodes.ErrorMessages.BYTESLIKE_OBJ_REQUIRED;
import static com.oracle.graal.python.nodes.ErrorMessages.CODEC_SEARCH_MUST_RETURN_4;
import static com.oracle.graal.python.nodes.ErrorMessages.ENCODING_ERROR_WITH_CODE;
import static com.oracle.graal.python.nodes.ErrorMessages.INVALID_ESCAPE_AT;
import static com.oracle.graal.python.nodes.ErrorMessages.S_MUST_RETURN_TUPLE;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J_DECODE;
import static com.oracle.graal.python.nodes.StringLiterals.T_EMPTY_STRING;
import static com.oracle.graal.python.nodes.StringLiterals.T_IGNORE;
import static com.oracle.graal.python.nodes.StringLiterals.T_REPLACE;
import static com.oracle.graal.python.nodes.StringLiterals.T_STRICT;
import static com.oracle.graal.python.nodes.StringLiterals.T_SURROGATEESCAPE;
import static com.oracle.graal.python.nodes.StringLiterals.T_UTF8;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.LookupError;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.MemoryError;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.TypeError;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.ValueError;
import static com.oracle.graal.python.util.PythonUtils.SURROGATE_CODE_POINT_SET;
import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;
import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.PythonOS;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.modules.WarningsModuleBuiltins.WarnNode;
import com.oracle.graal.python.builtins.modules.codecs.CharmapNodes.PyUnicodeBuildEncodingMapNode;
import com.oracle.graal.python.builtins.modules.codecs.CharmapNodes.PyUnicodeDecodeCharmapNode;
import com.oracle.graal.python.builtins.modules.codecs.CharmapNodes.PyUnicodeEncodeCharmapNode;
import com.oracle.graal.python.builtins.modules.codecs.CodecsRegistry;
import com.oracle.graal.python.builtins.modules.codecs.CodecsRegistry.PyCodecLookupErrorNode;
import com.oracle.graal.python.builtins.modules.codecs.CodecsRegistry.PyCodecRegisterErrorNode;
import com.oracle.graal.python.builtins.modules.codecs.ErrorHandlers;
import com.oracle.graal.python.builtins.modules.codecs.ErrorHandlersFactory.CallDecodingErrorHandlerNodeGen;
import com.oracle.graal.python.builtins.modules.codecs.ErrorHandlersFactory.CallEncodingErrorHandlerNodeGen;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.buffer.PythonBufferAccessLibrary;
import com.oracle.graal.python.builtins.objects.bytes.ByteArrayBuffer;
import com.oracle.graal.python.builtins.objects.bytes.BytesUtils;
import com.oracle.graal.python.builtins.objects.bytes.PBytes;
import com.oracle.graal.python.builtins.objects.bytes.PBytesLike;
import com.oracle.graal.python.builtins.objects.common.SequenceStorageNodes;
import com.oracle.graal.python.builtins.objects.common.SequenceStorageNodes.GetInternalByteArrayNode;
import com.oracle.graal.python.builtins.objects.exception.PBaseException;
import com.oracle.graal.python.builtins.objects.exception.UnicodeEncodeErrorBuiltinsFactory.MakeEncodeExceptionNodeGen;
import com.oracle.graal.python.builtins.objects.module.PythonModule;
import com.oracle.graal.python.builtins.objects.str.StringUtils;
import com.oracle.graal.python.builtins.objects.str.StringUtils.SimpleTruffleStringFormatNode;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.lib.PyBufferRelease;
import com.oracle.graal.python.lib.PyCallableCheckNode;
import com.oracle.graal.python.lib.PyObjectCallMethodObjArgs;
import com.oracle.graal.python.lib.PyObjectGetBuffer;
import com.oracle.graal.python.lib.PyObjectIsTrueNode;
import com.oracle.graal.python.lib.PyObjectReprAsTruffleStringNode;
import com.oracle.graal.python.lib.PyObjectSizeNode;
import com.oracle.graal.python.lib.PyObjectTypeCheck;
import com.oracle.graal.python.lib.PyTupleGetItem;
import com.oracle.graal.python.lib.PyUnicodeCheckNode;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PNodeWithContext;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.call.special.CallBinaryMethodNode;
import com.oracle.graal.python.nodes.call.special.CallUnaryMethodNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonQuaternaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonQuaternaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.util.CannotCastException;
import com.oracle.graal.python.nodes.util.CastToTruffleStringNode;
import com.oracle.graal.python.runtime.ExecutionContext.BoundaryCallContext;
import com.oracle.graal.python.runtime.IndirectCallData.BoundaryCallData;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.runtime.sequence.storage.ObjectSequenceStorage;
import com.oracle.graal.python.util.CharsetMapping;
import com.oracle.graal.python.util.CharsetMapping.NormalizeEncodingNameNode;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.library.CachedLibrary;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.InternalByteArray;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.strings.TruffleStringBuilder;
import com.oracle.truffle.api.strings.TruffleStringBuilderUTF32;

@CoreFunctions(defineModule = J__CODECS)
public final class CodecsModuleBuiltins extends PythonBuiltins {

    public static final TruffleString T_UTF_7 = tsLiteral("utf-7");
    public static final TruffleString T_UTF_16 = tsLiteral("utf-16");
    public static final TruffleString T_UTF_16_LE = tsLiteral("utf-16-le");
    public static final TruffleString T_UTF_16_BE = tsLiteral("utf-16-be");
    public static final TruffleString T_UTF_32 = tsLiteral("utf-32");
    public static final TruffleString T_UTF_32_LE = tsLiteral("utf-32-le");
    public static final TruffleString T_UTF_32_BE = tsLiteral("utf-32-be");
    public static final TruffleString T_RAW_UNICODE_ESCAPE = tsLiteral("raw_unicode_escape");
    public static final TruffleString T_UNICODE_ESCAPE = tsLiteral("unicode_escape");
    public static final TruffleString T_UNICODE_ESCAPE_HYPHEN = tsLiteral("unicode-escape");
    public static final TruffleString T_RAW_UNICODE_ESCAPE_HYPHEN = tsLiteral("raw-unicode-escape");
    public static final TruffleString T_LATIN_1 = tsLiteral("latin_1");
    public static final TruffleString T_LATIN_1_HYPHEN = tsLiteral("latin-1");

    private static final TruffleString T_UNKNOWN_ENCODING = tsLiteral("unknown encoding: %s");
    private static final TruffleString T_CODECS_ENCODE = tsLiteral("codecs.encode()");
    private static final TruffleString T_CODECS_DECODE = tsLiteral("codecs.decode()");
    private static final TruffleString T_ENCODING_OP = tsLiteral("encoding");
    private static final TruffleString T_DECODING_OP = tsLiteral("decoding");
    private static final TruffleString T_ADD_NOTE = tsLiteral("add_note");
    private static final TruffleString T_INVALID_ESCAPE_SEQUENCE = tsLiteral("invalid escape sequence '\\%s'");
    private static final TruffleString T_INVALID_OCTAL_ESCAPE_SEQUENCE = tsLiteral("invalid octal escape sequence '\\%s'");
    private static final TruffleString T_READBUFFER_ARG2_ERR = tsLiteral("readbuffer_encode() argument 2 must be str or None, not %p");
    private static final TruffleString T_ERRORS_MUST_BE_STR_OR_NONE = tsLiteral("argument 'errors' must be str or None, not %p");

    private static final TruffleString T_UTF7_UNEXPECTED_SPECIAL = tsLiteral("unexpected special character");
    private static final TruffleString T_UTF7_ILL_FORMED = tsLiteral("ill-formed sequence");
    private static final TruffleString T_UTF7_UNTERMINATED = tsLiteral("unterminated shift sequence");
    private static final TruffleString T_UTF7_PARTIAL = tsLiteral("partial character in shift sequence");
    private static final TruffleString T_UTF7_NONZERO_PADDING = tsLiteral("non-zero padding bits in shift sequence");

    private static final TruffleString T_UE_END_OF_STRING = tsLiteral("\\ at end of string");
    private static final TruffleString T_UE_TRUNCATED_X = tsLiteral("truncated \\xXX escape");
    private static final TruffleString T_UE_TRUNCATED_U4 = tsLiteral("truncated \\uXXXX escape");
    private static final TruffleString T_UE_TRUNCATED_U8 = tsLiteral("truncated \\UXXXXXXXX escape");
    private static final TruffleString T_UE_ILLEGAL_UNICODE = tsLiteral("illegal Unicode character");
    private static final TruffleString T_RUE_OUT_OF_RANGE = tsLiteral("\\Uxxxxxxxx out of range");
    private static final TruffleString T_UE_MALFORMED_N = tsLiteral("malformed \\N character escape");
    private static final TruffleString T_UE_UNKNOWN_NAME = tsLiteral("unknown Unicode character name");

    private static final TruffleString T_NORM_UTF_8 = tsLiteral("utf_8");
    private static final TruffleString T_NORM_UTF8 = tsLiteral("utf8");
    private static final TruffleString T_NORM_LATIN1 = tsLiteral("latin1");
    private static final TruffleString T_NORM_ISO_8859_1 = tsLiteral("iso_8859_1");
    private static final TruffleString T_NORM_ISO8859_1 = tsLiteral("iso8859_1");
    private static final TruffleString T_NORM_US_ASCII = tsLiteral("us_ascii");
    private static final TruffleString T_NORM_USASCII = tsLiteral("usascii");
    private static final TruffleString T_NORM_UTF_16 = tsLiteral("utf_16");
    private static final TruffleString T_NORM_UTF16 = tsLiteral("utf16");
    private static final TruffleString T_NORM_UTF_32 = tsLiteral("utf_32");
    private static final TruffleString T_NORM_UTF32 = tsLiteral("utf32");
    private static final TruffleString T_NORM_UNICODEESCAPE = tsLiteral("unicodeescape");

    public static CodingErrorAction convertCodingErrorAction(TruffleString errors, TruffleString.EqualNode equalNode) {
        // TODO: see [GR-10256] to implement the correct handling mechanics
        // TODO: replace CodingErrorAction with TruffleString api [GR-38105]
        if (equalNode.execute(T_IGNORE, errors, TS_ENCODING)) {
            return CodingErrorAction.IGNORE;
        }
        if (equalNode.execute(T_REPLACE, errors, TS_ENCODING)) {
            return CodingErrorAction.REPLACE;
        }
        return CodingErrorAction.REPORT;
    }

    static boolean isShortcutTextEncodingNormalized(TruffleString normalized, TruffleString.EqualNode equalNode) {
        return equalNode.execute(T_NORM_UTF_8, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_UTF8, normalized, TS_ENCODING) ||
                        equalNode.execute(T_LATIN_1, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_LATIN1, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_ISO_8859_1, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_ISO8859_1, normalized, TS_ENCODING) ||
                        equalNode.execute(T_ASCII, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_US_ASCII, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_USASCII, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_UTF_16, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_UTF16, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_UTF_32, normalized, TS_ENCODING) ||
                        equalNode.execute(T_NORM_UTF32, normalized, TS_ENCODING);
    }

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return CodecsModuleBuiltinsFactory.getFactories();
    }

    @GenerateUncached
    @GenerateInline
    public abstract static class CharsetLookupNode extends Node {
        public abstract CharsetMapping.CharsetWrapper execute(Node inliningTarget, TruffleString name);

        @SuppressWarnings("unused")
        @Specialization(guards = "name == cachedName", limit = "1")
        static CharsetMapping.CharsetWrapper doCachedIdentity(TruffleString name,
                        @Cached("name") TruffleString cachedName,
                        @Cached("lookup(name)") CharsetMapping.CharsetWrapper cachedResult) {
            return cachedResult;
        }

        @SuppressWarnings("unused")
        @Specialization(guards = "equals(name, cachedName, equalNode)", limit = "1", replaces = "doCachedIdentity")
        static CharsetMapping.CharsetWrapper doCachedEqual(TruffleString name,
                        @Cached("name") TruffleString cachedName,
                        @Cached("lookup(name)") CharsetMapping.CharsetWrapper cachedResult,
                        @Cached TruffleString.EqualNode equalNode) {
            return cachedResult;
        }

        @Specialization(replaces = "doCachedEqual")
        static CharsetMapping.CharsetWrapper doDynamic(Node inliningTarget, TruffleString name,
                        @Cached NormalizeEncodingNameNode normalizeEncodingNameNode) {
            return CharsetMapping.getCharsetNormalized(normalizeEncodingNameNode.execute(inliningTarget, name));
        }

        @SuppressWarnings("unused")
        static CharsetMapping.CharsetWrapper lookup(TruffleString name) {
            return CharsetMapping.getCharsetNormalized(CharsetMapping.normalizeUncached(name));
        }

        static boolean equals(TruffleString a, TruffleString b, TruffleString.EqualNode equalNode) {
            return equalNode.execute(a, b, TS_ENCODING);
        }
    }

    @GenerateUncached
    @GenerateInline(false) // footprint reduction 48 -> 30
    public abstract static class CodecsEncodeToJavaBytesNode extends Node {
        public abstract byte[] execute(Frame frame, Object self, TruffleString encoding, TruffleString errors);

        @Specialization
        byte[] encode(VirtualFrame frame, Object self, TruffleString encoding, TruffleString errors,
                        @Bind Node inliningTarget,
                        @Cached CastToTruffleStringNode castTruffleStr,
                        @Cached TruffleString.IsValidNode isValidNode,
                        @Cached TruffleString.GetCodeRangeNode getCodeRangeNode,
                        @Cached InlinedConditionProfile fastPathProfile,
                        @Cached TruffleString.SwitchEncodingNode switchEncodingNode,
                        @Cached TruffleString.CopyToByteArrayNode copyToByteArrayNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached EncodeUtfWithSurrogatesNode encodeSurrogates,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached(inline = true) CharsetLookupNode charsetLookupNode) {
            TruffleString input = castTruffleStr.castKnownString(inliningTarget, self);
            CharsetMapping.CharsetWrapper charsetWrapper = charsetLookupNode.execute(inliningTarget, encoding);
            if (charsetWrapper == null) {
                throw raiseNode.raise(inliningTarget, LookupError, T_UNKNOWN_ENCODING, encoding);
            }
            TruffleString.Encoding targetTStringEncoding = charsetWrapper.tStringEncoding();
            if (fastPathProfile.profile(inliningTarget, isValidNode.execute(input, TS_ENCODING) && targetTStringEncoding != null)) {
                byte[] ret = fastPath(input, getCodeRangeNode, switchEncodingNode, copyToByteArrayNode, targetTStringEncoding, charsetWrapper);
                if (ret != null) {
                    return ret;
                }
            }
            if (isUtfEncoding(targetTStringEncoding)) {
                return encodeSurrogates.execute(frame, inliningTarget, input, errors, charsetWrapper);
            }
            Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
            try {
                return encodeCharsetSlowPath(inliningTarget, input, encoding, errors, charsetWrapper);
            } catch (OutOfMemoryError e) {
                throw raiseNode.raise(inliningTarget, MemoryError);
            } finally {
                BoundaryCallContext.exit(frame, boundaryCallData, savedState);
            }
        }

        private static boolean isUtfEncoding(TruffleString.Encoding enc) {
            return enc == TruffleString.Encoding.UTF_8 ||
                            enc == TruffleString.Encoding.UTF_16LE ||
                            enc == TruffleString.Encoding.UTF_16BE ||
                            enc == TruffleString.Encoding.UTF_32LE ||
                            enc == TruffleString.Encoding.UTF_32BE;
        }

        private static byte[] fastPath(TruffleString input,
                        TruffleString.GetCodeRangeNode getCodeRangeNode,
                        TruffleString.SwitchEncodingNode switchEncodingNode,
                        TruffleString.CopyToByteArrayNode copyToByteArrayNode,
                        TruffleString.Encoding targetTStringEncoding,
                        CharsetMapping.CharsetWrapper charsetWrapper) {
            if (targetTStringEncoding == TruffleString.Encoding.US_ASCII || targetTStringEncoding == TruffleString.Encoding.ISO_8859_1) {
                TruffleString.CodeRange codeRange = getCodeRangeNode.execute(input, TS_ENCODING);
                if (codeRange.isSupersetOf(targetTStringEncoding == TruffleString.Encoding.US_ASCII ? TruffleString.CodeRange.LATIN_1 : TruffleString.CodeRange.BMP)) {
                    // string contains characters that cannot be represented in ASCII / LATIN-1.
                    // defer to slow path
                    return null;
                }
            }
            TruffleString transcoded = switchEncodingNode.execute(input, targetTStringEncoding);
            CharsetMapping.BOM bom = charsetWrapper.bom();
            byte[] ret = new byte[transcoded.byteLength(targetTStringEncoding) + (bom == null ? 0 : bom.bytes.length)];
            int startIndex;
            if (bom == null) {
                startIndex = 0;
            } else {
                PythonUtils.arraycopy(bom.bytes, 0, ret, 0, bom.bytes.length);
                startIndex = bom.bytes.length;
            }
            copyToByteArrayNode.execute(transcoded, 0, ret, startIndex, transcoded.byteLength(targetTStringEncoding), targetTStringEncoding);
            return ret;
        }

        @TruffleBoundary
        private static byte[] encodeCharsetSlowPath(Node node, TruffleString input, TruffleString encoding, TruffleString errors, CharsetMapping.CharsetWrapper charsetWrapper) {
            CodingErrorAction errorAction = convertCodingErrorAction(errors, TruffleString.EqualNode.getUncached());
            Charset charset = charsetWrapper.charset();
            TruffleString errorEncoding = encoding;
            if (charsetWrapper.tStringEncoding() == TruffleString.Encoding.US_ASCII) {
                errorEncoding = T_ASCII;
            } else if (charsetWrapper.tStringEncoding() == TruffleString.Encoding.ISO_8859_1) {
                errorEncoding = T_LATIN_1_HYPHEN;
            }
            CharsetEncoder encoder = charset.newEncoder().onMalformedInput(errorAction).onUnmappableCharacter(errorAction);
            boolean singleByte = encoder.maxBytesPerChar() == 1.0f;
            int length = input.codePointLengthUncached(TS_ENCODING);
            ByteBuffer outputBuffer = ByteBuffer.allocate(Math.max(16, (int) (length * encoder.averageBytesPerChar())));
            CharBuffer inCharBuf = CharBuffer.allocate(2);
            ErrorHandlers.ErrorHandlerCache errorHandlerCache = new ErrorHandlers.ErrorHandlerCache();

            int pos = 0;
            while (pos < length) {
                int cp = input.codePointAtIndexUncached(pos, TS_ENCODING);
                TruffleString reason = null;
                if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) {
                    if (errorAction == CodingErrorAction.IGNORE) {
                        pos++;
                        continue;
                    } else if (errorAction == CodingErrorAction.REPLACE) {
                        byte[] rep = encoder.replacement();
                        outputBuffer = ensureRemaining(outputBuffer, rep.length);
                        outputBuffer.put(rep);
                        pos++;
                        continue;
                    }
                    reason = ErrorMessages.UNMAPPABLE_CHARACTER;
                } else {
                    inCharBuf.clear();
                    if (cp <= 0xFFFF) {
                        inCharBuf.put((char) cp);
                    } else {
                        inCharBuf.put(Character.highSurrogate(cp));
                        inCharBuf.put(Character.lowSurrogate(cp));
                    }
                    inCharBuf.flip();
                    while (true) {
                        CoderResult cr = encoder.encode(inCharBuf, outputBuffer, false);
                        if (cr.isUnderflow()) {
                            break;
                        }
                        if (cr.isOverflow()) {
                            outputBuffer = growByteBuffer(outputBuffer);
                        } else if (cr.isError()) {
                            reason = cr.isMalformed() ? ErrorMessages.MALFORMED_INPUT : ErrorMessages.UNMAPPABLE_CHARACTER;
                            break;
                        }
                    }
                    if (reason == null) {
                        pos++;
                        continue;
                    }
                }

                int start = pos;
                int end = start + 1;
                if (singleByte) {
                    while (end < length) {
                        int nextCp = input.codePointAtIndexUncached(end, TS_ENCODING);
                        if (nextCp <= 0xFFFF && !(nextCp >= Character.MIN_SURROGATE && nextCp <= Character.MAX_SURROGATE) && encoder.canEncode((char) nextCp)) {
                            break;
                        }
                        end++;
                    }
                }

                ErrorHandlers.EncodingErrorHandlerResult result = CallEncodingErrorHandlerNodeGen.getUncached().execute(null, node, errorHandlerCache, errors, errorEncoding, input,
                                start, end, reason);
                if (result.isUnicode) {
                    TruffleString replStr = CastToTruffleStringNode.getUncached().castKnownString(null, result.replacement);
                    byte[] replBytes = encodeReplacementStrict(charset, replStr);
                    if (replBytes == null) {
                        PBaseException exc = MakeEncodeExceptionNodeGen.getUncached().execute(null, node, errorHandlerCache.exceptionObject, errorEncoding, input, start, end, reason);
                        throw PRaiseNode.raiseExceptionObjectStatic(node, exc);
                    }
                    outputBuffer = ensureRemaining(outputBuffer, replBytes.length);
                    outputBuffer.put(replBytes);
                } else {
                    Object buffer = PyObjectGetBuffer.getUncached().executeReadonly(null, result.replacement);
                    try {
                        PythonBufferAccessLibrary lib = PythonBufferAccessLibrary.getUncached();
                        int bufLen = lib.getBufferLength(buffer);
                        outputBuffer = ensureRemaining(outputBuffer, bufLen);
                        outputBuffer.put(lib.getInternalOrCopiedByteArray(buffer), 0, bufLen);
                    } finally {
                        PyBufferRelease.getUncached().execute(null, buffer);
                    }
                }
                pos = result.newPos;
                encoder.reset();
            }

            inCharBuf.clear();
            inCharBuf.flip();
            while (true) {
                CoderResult cr = encoder.encode(inCharBuf, outputBuffer, true);
                if (cr.isUnderflow()) {
                    cr = encoder.flush(outputBuffer);
                }
                if (cr.isUnderflow()) {
                    break;
                }
                if (cr.isOverflow()) {
                    outputBuffer = growByteBuffer(outputBuffer);
                } else {
                    break;
                }
            }
            outputBuffer.flip();
            byte[] data = new byte[outputBuffer.remaining()];
            outputBuffer.get(data);
            return data;
        }

        private static byte[] encodeReplacementStrict(Charset charset, TruffleString repl) {
            int replLen = repl.codePointLengthUncached(TS_ENCODING);
            if (replLen == 0) {
                return PythonUtils.EMPTY_BYTE_ARRAY;
            }
            CharsetEncoder replEncoder = charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            ByteBuffer out = ByteBuffer.allocate(Math.max(8, (int) (replLen * replEncoder.maxBytesPerChar())));
            CharBuffer cb = CharBuffer.allocate(2);
            for (int i = 0; i < replLen; i++) {
                int cp = repl.codePointAtIndexUncached(i, TS_ENCODING);
                if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) {
                    return null;
                }
                cb.clear();
                if (cp <= 0xFFFF) {
                    cb.put((char) cp);
                } else {
                    cb.put(Character.highSurrogate(cp));
                    cb.put(Character.lowSurrogate(cp));
                }
                cb.flip();
                while (true) {
                    CoderResult cr = replEncoder.encode(cb, out, false);
                    if (cr.isUnderflow()) {
                        break;
                    }
                    if (cr.isOverflow()) {
                        out = growByteBuffer(out);
                    } else {
                        return null;
                    }
                }
            }
            cb.clear();
            cb.flip();
            while (true) {
                CoderResult cr = replEncoder.encode(cb, out, true);
                if (cr.isUnderflow()) {
                    cr = replEncoder.flush(out);
                }
                if (cr.isUnderflow()) {
                    break;
                }
                if (cr.isOverflow()) {
                    out = growByteBuffer(out);
                } else {
                    return null;
                }
            }
            out.flip();
            byte[] bytes = new byte[out.remaining()];
            out.get(bytes);
            return bytes;
        }

        private static ByteBuffer ensureRemaining(ByteBuffer buf, int needed) {
            ByteBuffer current = buf;
            while (current.remaining() < needed) {
                current = growByteBuffer(current);
            }
            return current;
        }

        private static ByteBuffer growByteBuffer(ByteBuffer buf) {
            int newCapacity = 2 * buf.capacity() + 1;
            if (newCapacity < 0) {
                throw PRaiseNode.raiseStatic(null, MemoryError);
            }
            ByteBuffer newBuffer = ByteBuffer.allocate(newCapacity);
            buf.flip();
            newBuffer.put(buf);
            return newBuffer;
        }
    }

    @GenerateInline
    @GenerateCached(false)
    @GenerateUncached
    abstract static class EncodeUtfWithSurrogatesNode extends Node {
        abstract byte[] execute(VirtualFrame frame, Node inliningTarget, TruffleString input, TruffleString errors, CharsetMapping.CharsetWrapper charsetWrapper);

        @Specialization
        static byte[] encode(VirtualFrame frame, Node inliningTarget, TruffleString input, TruffleString errors, CharsetMapping.CharsetWrapper charsetWrapper,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PRaiseNode raiseNode) {
            Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
            try {
                return encodeUtfWithSurrogates(inliningTarget, input, errors, charsetWrapper);
            } catch (OutOfMemoryError e) {
                throw raiseNode.raise(inliningTarget, MemoryError);
            } finally {
                BoundaryCallContext.exit(frame, boundaryCallData, savedState);
            }
        }

        // Python strings retain each surrogate as its own code point. Converting the input to
        // UTF-16 before looking for errors would silently join adjacent high and low surrogates.
        @TruffleBoundary
        private static byte[] encodeUtfWithSurrogates(Node node, TruffleString input, TruffleString errors, CharsetMapping.CharsetWrapper charsetWrapper) {
            TruffleString.Encoding targetEncoding = charsetWrapper.tStringEncoding();
            boolean isUtf8 = targetEncoding == TruffleString.Encoding.UTF_8;
            CharsetMapping.BOM bom = charsetWrapper.bom();
            TruffleString canonicalEncoding;
            if (isUtf8) {
                canonicalEncoding = T_UTF8;
            } else if (targetEncoding == TruffleString.Encoding.UTF_16LE || targetEncoding == TruffleString.Encoding.UTF_16BE) {
                canonicalEncoding = bom != null ? T_UTF_16 : (targetEncoding == TruffleString.Encoding.UTF_16LE ? T_UTF_16_LE : T_UTF_16_BE);
            } else {
                canonicalEncoding = bom != null ? T_UTF_32 : (targetEncoding == TruffleString.Encoding.UTF_32LE ? T_UTF_32_LE : T_UTF_32_BE);
            }
            int stride = charsetWrapper.stride();
            int length = input.codePointLengthUncached(TS_ENCODING);
            boolean escape = isUtf8 && T_SURROGATEESCAPE.equalsUncached(errors, TS_ENCODING);
            var cache = new ErrorHandlers.ErrorHandlerCache();
            var output = new ByteArrayOutputStream();
            if (bom != null) {
                output.write(bom.bytes, 0, bom.bytes.length);
            }
            int pos = 0;
            while (pos < length) {
                int byteIndex = TruffleString.ByteIndexOfCodePointSetNode.getUncached().execute(input, codepointIndexToByteIndex(pos), input.byteLength(TS_ENCODING), SURROGATE_CODE_POINT_SET);
                int start = byteIndex < 0 ? length : byteIndexToCodepointIndex(byteIndex);
                if (pos < start) {
                    appendTranscoded(output, input.substringUncached(pos, start - pos, TS_ENCODING, true), targetEncoding);
                }
                if (start == length) {
                    break;
                }
                int end;
                if (isUtf8) {
                    end = start;
                    while (end < length) {
                        int cp = input.codePointAtIndexUncached(end, TS_ENCODING);
                        if (cp < Character.MIN_SURROGATE || cp > Character.MAX_SURROGATE) {
                            break;
                        }
                        // surrogateescape consumes a prefix of escaped bytes before reporting an
                        // error.
                        if (escape && start == end && cp >= 0xdc80 && cp <= 0xdcff) {
                            output.write(cp - 0xdc00);
                            start++;
                        }
                        end++;
                    }
                    if (start == end) {
                        pos = end;
                        continue;
                    }
                } else {
                    end = start + 1;
                }
                ErrorHandlers.EncodingErrorHandlerResult result = CallEncodingErrorHandlerNodeGen.getUncached().execute(null, node, cache, errors, canonicalEncoding, input,
                                start, end, ErrorMessages.SURROGATES_NOT_ALLOWED);
                if (result.isUnicode) {
                    TruffleString replacement = CastToTruffleStringNode.getUncached().castKnownString(null, result.replacement);
                    if (replacement.getCodeRangeUncached(TS_ENCODING) != TruffleString.CodeRange.ASCII) {
                        PBaseException exc = MakeEncodeExceptionNodeGen.getUncached().execute(null, node, cache.exceptionObject, canonicalEncoding, input, start, end,
                                        ErrorMessages.SURROGATES_NOT_ALLOWED);
                        throw PRaiseNode.raiseExceptionObjectStatic(node, exc);
                    }
                    appendTranscoded(output, replacement, targetEncoding);
                } else {
                    Object buffer = PyObjectGetBuffer.getUncached().executeReadonly(null, result.replacement);
                    try {
                        PythonBufferAccessLibrary lib = PythonBufferAccessLibrary.getUncached();
                        int bufLen = lib.getBufferLength(buffer);
                        if ((bufLen & (stride - 1)) != 0) {
                            PBaseException exc = MakeEncodeExceptionNodeGen.getUncached().execute(null, node, cache.exceptionObject, canonicalEncoding, input, start, end,
                                            ErrorMessages.SURROGATES_NOT_ALLOWED);
                            throw PRaiseNode.raiseExceptionObjectStatic(node, exc);
                        }
                        output.write(lib.getInternalOrCopiedByteArray(buffer), 0, bufLen);
                    } finally {
                        PyBufferRelease.getUncached().execute(null, buffer);
                    }
                }
                pos = result.newPos;
            }
            return output.toByteArray();
        }

        private static void appendTranscoded(ByteArrayOutputStream output, TruffleString text, TruffleString.Encoding targetEncoding) {
            InternalByteArray bytes = text.switchEncodingUncached(targetEncoding).getInternalByteArrayUncached(targetEncoding);
            output.write(bytes.getArray(), bytes.getOffset(), bytes.getLength());
        }
    }

    // _codecs.encode(obj, encoding='utf-8', errors='strict')
    @Builtin(name = "__truffle_encode__", minNumOfPositionalArgs = 1, parameterNames = {"obj", "encoding", "errors"})
    @ArgumentClinic(name = "encoding", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_UTF8", useDefaultForNone = true)
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @GenerateNodeFactory
    public abstract static class CodecsEncodeNode extends PythonTernaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.CodecsEncodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization(guards = {"isString(self)"})
        static Object encode(VirtualFrame frame, Object self, TruffleString encoding, TruffleString errors,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached CastToTruffleStringNode castStr,
                        @Cached TruffleString.CodePointLengthNode codePointLengthNode,
                        @Cached CodecsEncodeToJavaBytesNode encode) {
            TruffleString input = castStr.execute(inliningTarget, self);
            PBytes bytes = PFactory.createBytes(language, encode.execute(frame, self, encoding, errors));
            return PFactory.createTuple(language, new Object[]{bytes, codePointLengthNode.execute(input, TS_ENCODING)});
        }

        @Fallback
        static Object encode(Object str, @SuppressWarnings("unused") Object encoding, @SuppressWarnings("unused") Object errors,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.CANT_CONVERT_TO_STR_IMPLICITLY, str);
        }
    }

    // _codecs.decode(obj, encoding='utf-8', errors='strict', final=False)
    @Builtin(name = "__truffle_decode__", minNumOfPositionalArgs = 1, parameterNames = {"obj", "encoding", "errors", "final"})
    @ArgumentClinic(name = "encoding", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_UTF8", useDefaultForNone = true)
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @ArgumentClinic(name = "final", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false", useDefaultForNone = true)
    @GenerateNodeFactory
    public abstract static class CodecsDecodeNode extends PythonQuaternaryClinicBuiltinNode {

        public final Object call(VirtualFrame frame, Object input, Object encoding, Object errors, Object finalData) {
            return execute(frame, input, encoding, errors, finalData);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.CodecsDecodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object decode(VirtualFrame frame, Object input, TruffleString encoding, TruffleString errors, boolean finalData,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                        @Cached TruffleString.FromByteArrayNode fromByteArrayNode,
                        @Cached TruffleString.IsValidNode isValidNode,
                        @Cached TruffleString.SwitchEncodingNode switchEncodingNode,
                        @Cached InlinedConditionProfile fastPathProfile,
                        @Cached(inline = true) CharsetLookupNode charsetLookupNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            Object buffer = getBuffer.executeReadonly(frame, input);
            try {
                int len = bufferLib.getBufferLength(buffer);
                byte[] bytes = bufferLib.getInternalOrCopiedByteArray(buffer);
                CharsetMapping.CharsetWrapper charset = charsetLookupNode.execute(inliningTarget, encoding);
                if (charset == null) {
                    throw raiseNode.raise(inliningTarget, LookupError, T_UNKNOWN_ENCODING, encoding);
                }
                CharsetMapping.BOM bom = charset.bom();
                int offset = 0;
                if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN && bom != null) {
                    /*
                     * JDK's charsets for UTF-16 and UTF-32 default to big endian irrespective of
                     * the platform if there is no BOM. The UTF-16-LE and UTF-32-LE charsets reject
                     * big endian BOM. CPython defaults to platform endian and accepts both BOMs.
                     * So, in order to get the behavior we need, we have to take a peek at the
                     * possible BOM and if it has a BOM use the UTF-16/32 encoding and let it
                     * detect, otherwise default to UTF-16/32-LE.
                     */
                    if (charset == CharsetMapping.UTF_16LE_BOM) {
                        if (len >= 2) {
                            short first = PythonUtils.ARRAY_ACCESSOR.getShort(bytes, 0);
                            if (first == (short) 0xFFFE) {
                                charset = CharsetMapping.UTF_16BE_BOM;
                                offset = 2;
                            } else if (first == (short) 0xFEFF) {
                                offset = 2;
                            }
                        }
                    } else {
                        assert charset == CharsetMapping.UTF_32LE_BOM;
                        if (len >= 4) {
                            int first = PythonUtils.ARRAY_ACCESSOR.getInt(bytes, 0);
                            if (first == 0xFFFE0000) {
                                charset = CharsetMapping.UTF_32BE_BOM;
                                offset = 4;
                            } else if (first == 0x0000FEFF) {
                                offset = 4;
                            }
                        }
                    }
                }
                TruffleString.Encoding tStringEncoding = charset.tStringEncoding();
                if (tStringEncoding != null && (len & (charset.stride() - 1)) == 0) {
                    TruffleString direct = fromByteArrayNode.execute(bytes, offset, len - offset, tStringEncoding, true);
                    if (fastPathProfile.profile(inliningTarget, isValidNode.execute(direct, tStringEncoding))) {
                        return PFactory.createTuple(language, new Object[]{switchEncodingNode.execute(direct, TS_ENCODING), len});
                    }
                }
                Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
                try {
                    Object[] items = decodeSlowPath(input, encoding, errors, finalData, charset, buffer);
                    return PFactory.createTuple(language, items);
                } finally {
                    BoundaryCallContext.exit(frame, boundaryCallData, savedState);
                }
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @TruffleBoundary
        public static Object[] decodeSlowPath(Object input, TruffleString encoding, TruffleString errors, boolean finalData, CharsetMapping.CharsetWrapper charset, Object buffer) {
            return decodeSlowPath(input, encoding, errors, finalData, charset, buffer, 0);
        }

        @TruffleBoundary
        public static Object[] decodeSlowPath(Object input, TruffleString encoding, TruffleString errors, boolean finalData, CharsetMapping.CharsetWrapper charset, Object buffer,
                        int initialPosition) {
            boolean releaseBuffer = false;
            Object currentBuffer = buffer;
            Object currentSrcObj = input;
            PythonBufferAccessLibrary bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
            try {
                final int originalLen = bufferLib.getBufferLength(currentBuffer);
                byte[] bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                CodingErrorAction errorAction = convertCodingErrorAction(errors, TruffleString.EqualNode.getUncached());
                ErrorHandlers.ErrorHandlerCache handlerCache = new ErrorHandlers.ErrorHandlerCache();
                TruffleDecoder decoder;
                try {
                    decoder = new TruffleDecoder(charset.charset(), bytes, originalLen, errorAction);
                    if (initialPosition > 0) {
                        decoder.setInputPosition(initialPosition);
                    }
                    while (!decoder.decodingStep(finalData)) {
                        int pos = decoder.getInputPosition();
                        ErrorHandlers.DecodingErrorHandlerResult result = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, null, handlerCache, errors, encoding, currentSrcObj,
                                        pos, pos + decoder.getErrorLength(), decoder.getErrorReason());
                        if (result.srcObjChanged) {
                            Object newBuffer = PyObjectGetBuffer.getUncached().executeReadonly(null, result.newSrcObj);
                            if (releaseBuffer) {
                                PyBufferRelease.getUncached().execute(null, currentBuffer);
                            }
                            currentBuffer = newBuffer;
                            releaseBuffer = true;
                            currentSrcObj = result.newSrcObj;
                            bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                            decoder.setNewInput(bufferLib.getInternalOrCopiedByteArray(currentBuffer), 0, bufferLib.getBufferLength(currentBuffer), result.newPos);
                        } else {
                            decoder.setInputPosition(result.newPos);
                        }
                        decoder.replace(result.str);
                    }
                } catch (OutOfMemoryError e) {
                    throw PRaiseNode.raiseStatic(null, MemoryError);
                }
                return new Object[]{decoder.getString(), finalData ? originalLen : decoder.getInputPosition()};
            } finally {
                if (releaseBuffer) {
                    PyBufferRelease.getUncached().execute(null, currentBuffer);
                }
            }
        }
    }

    @Builtin(name = "escape_decode", minNumOfPositionalArgs = 1, parameterNames = {"data", "errors"})
    @ArgumentClinic(name = "data", conversion = ArgumentClinic.ClinicConversion.ReadableBuffer)
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @GenerateNodeFactory
    public abstract static class CodecsEscapeDecodeNode extends PythonBinaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.CodecsEscapeDecodeNodeClinicProviderGen.INSTANCE;
        }

        public abstract Object execute(VirtualFrame frame, byte[] bytes, TruffleString errors);

        @Specialization
        Object decodeByteArray(VirtualFrame frame, byte[] bytes, TruffleString errors,
                        @Bind PythonLanguage language,
                        @Cached WarnNode warnNode) {
            return decodeBytes(frame, bytes, bytes.length, errors, language, warnNode);
        }

        @Specialization(limit = "3")
        Object decode(VirtualFrame frame, Object buffer, TruffleString errors,
                        @Bind PythonLanguage language,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Cached WarnNode warnNode,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                int len = bufferLib.getBufferLength(buffer);
                return decodeBytes(frame, bufferLib.getInternalOrCopiedByteArray(buffer), len, errors, language, warnNode);
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        private Object decodeBytes(VirtualFrame frame, byte[] bytes, int len, TruffleString errors, PythonLanguage language, WarnNode warnNode) {
            int[] invalidEscape = new int[]{-1, 0};
            ByteArrayBuffer result = doDecode(bytes, len, errors, invalidEscape);
            if (invalidEscape[0] != -1) {
                emitInvalidEscapeWarning(frame, warnNode, invalidEscape[0], invalidEscape[1] != 0);
            }
            return PFactory.createTuple(language, new Object[]{PFactory.createBytes(language, result.getInternalBytes(), result.getLength()), len});
        }

        @TruffleBoundary
        private ByteArrayBuffer doDecode(byte[] bytes, int bytesLen, TruffleString errors, int[] invalidEscape) {
            ByteArrayBuffer buffer = new ByteArrayBuffer(bytesLen);
            for (int i = 0; i < bytesLen; i++) {
                char chr = (char) (bytes[i] & 0xFF);
                if (chr != '\\') {
                    buffer.append(chr);
                    continue;
                }

                i++;
                if (i >= bytesLen) {
                    throw PRaiseNode.raiseStatic(this, ValueError, ErrorMessages.TRAILING_S_IN_STR, "\\");
                }

                chr = (char) (bytes[i] & 0xFF);
                switch (chr) {
                    case '\n':
                        break;
                    case '\\':
                        buffer.append('\\');
                        break;
                    case '\'':
                        buffer.append('\'');
                        break;
                    case '\"':
                        buffer.append('\"');
                        break;
                    case 'b':
                        buffer.append('\b');
                        break;
                    case 'f':
                        buffer.append('\014');
                        break; /* FF */
                    case 't':
                        buffer.append('\t');
                        break;
                    case 'n':
                        buffer.append('\n');
                        break;
                    case 'r':
                        buffer.append('\r');
                        break;
                    case 'v':
                        buffer.append('\013');
                        break; /* VT */
                    case 'a':
                        buffer.append('\007');
                        break; /* BEL */
                    case '0':
                    case '1':
                    case '2':
                    case '3':
                    case '4':
                    case '5':
                    case '6':
                    case '7':
                        int code = chr - '0';
                        if (i + 1 < bytesLen) {
                            char nextChar = (char) (bytes[i + 1] & 0xFF);
                            if ('0' <= nextChar && nextChar <= '7') {
                                code = (code << 3) + nextChar - '0';
                                i++;

                                if (i + 1 < bytesLen) {
                                    nextChar = (char) (bytes[i + 1] & 0xFF);
                                    if ('0' <= nextChar && nextChar <= '7') {
                                        code = (code << 3) + nextChar - '0';
                                        i++;
                                    }
                                }
                            }
                        }
                        if (code > 0377 && invalidEscape[0] == -1) {
                            invalidEscape[0] = code;
                            invalidEscape[1] = 1;
                        }
                        buffer.append((char) code);
                        break;
                    case 'x':
                        if (i + 2 < bytesLen) {
                            int digit1 = digitValue(bytes[i + 1]);
                            int digit2 = digitValue(bytes[i + 2]);
                            if (digit1 < 16 && digit2 < 16) {
                                buffer.append((digit1 << 4) + digit2);
                                i += 2;
                                break;
                            }
                        }
                        // invalid hexadecimal digits
                        if (T_STRICT.equalsUncached(errors, TS_ENCODING)) {
                            throw PRaiseNode.raiseStatic(this, ValueError, INVALID_ESCAPE_AT, "\\x", i - 1);
                        }
                        if (T_REPLACE.equalsUncached(errors, TS_ENCODING)) {
                            buffer.append('?');
                        } else if (T_IGNORE.equalsUncached(errors, TS_ENCODING)) {
                            // do nothing
                        } else {
                            throw PRaiseNode.raiseStatic(this, ValueError, ENCODING_ERROR_WITH_CODE, errors);
                        }

                        // skip \x
                        if (i + 1 < bytesLen && isHexDigit((char) (bytes[i + 1] & 0xFF))) {
                            i++;
                        }
                        break;

                    default:
                        if (invalidEscape[0] == -1) {
                            invalidEscape[0] = chr;
                            invalidEscape[1] = 0;
                        }
                        buffer.append('\\');
                        buffer.append(chr);
                }
            }

            return buffer;
        }

        private static boolean isHexDigit(char digit) {
            return ('0' <= digit && digit <= '9') || ('a' <= digit && digit <= 'f') || ('A' <= digit && digit <= 'F');
        }
    }

    @Builtin(name = "escape_encode", minNumOfPositionalArgs = 1, parameterNames = {"data", "errors"})
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @GenerateNodeFactory
    public abstract static class CodecsEscapeEncodeNode extends PythonBinaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.CodecsEscapeEncodeNodeClinicProviderGen.INSTANCE;
        }

        @TruffleBoundary
        @Specialization
        Object encode(PBytes data, @SuppressWarnings("unused") TruffleString errors,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached GetInternalByteArrayNode getInternalByteArrayNode) {
            byte[] bytes = getInternalByteArrayNode.execute(inliningTarget, data.getSequenceStorage());
            int size = data.getSequenceStorage().length();
            ByteArrayBuffer buffer = new ByteArrayBuffer();
            char c;
            for (int i = 0; i < size; i++) {
                byte aByte = bytes[i];
                // There's at least enough room for a hex escape
                c = (char) aByte;
                if (c == '\'' || c == '\\') {
                    buffer.append('\\');
                    buffer.append(c);
                } else if (c == '\t') {
                    buffer.append('\\');
                    buffer.append('t');
                } else if (c == '\n') {
                    buffer.append('\\');
                    buffer.append('n');
                } else if (c == '\r') {
                    buffer.append('\\');
                    buffer.append('r');
                } else if (c < ' ' || c >= 0x7f) {
                    buffer.append('\\');
                    buffer.append('x');
                    buffer.append(HEXDIGITS[(c & 0xf0) >> 4]);
                    buffer.append(HEXDIGITS[c & 0xf]);
                } else {
                    buffer.append(c);
                }
            }

            return PFactory.createTuple(language, new Object[]{
                            PFactory.createBytes(language, buffer.getByteArray()),
                            size
            });
        }

        @Fallback
        static Object encode(Object data, @SuppressWarnings("unused") Object errors,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, BYTESLIKE_OBJ_REQUIRED, data);
        }
    }

    @Builtin(name = "__truffle_lookup__", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class CodecsLookupNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object lookup(TruffleString encoding,
                        @Bind Node inliningTarget,
                        @Cached NormalizeEncodingNameNode normalizeEncodingNameNode) {
            if (hasTruffleEncodingNormalized(normalizeEncodingNameNode.execute(inliningTarget, encoding))) {
                return true;
            } else {
                return PNone.NONE;
            }
        }
    }

    private static void emitInvalidEscapeWarning(VirtualFrame frame, WarnNode warnNode, int invalidEscape, boolean isOctal) {
        TruffleString arg = formatInvalidEscapeArg(invalidEscape, isOctal);
        warnNode.execute(frame, null, DeprecationWarning, isOctal ? T_INVALID_OCTAL_ESCAPE_SEQUENCE : T_INVALID_ESCAPE_SEQUENCE, 1, arg);
    }

    @TruffleBoundary
    private static TruffleString formatInvalidEscapeArg(int invalidEscape, boolean isOctal) {
        if (isOctal) {
            return toTruffleStringUncached(Integer.toOctalString(invalidEscape));
        }
        return TruffleString.fromCodePointUncached(invalidEscape & 0xFF, TS_ENCODING, true);
    }

    private static boolean hasTruffleEncodingNormalized(TruffleString normalizedEncoding) {
        if (T_RAW_UNICODE_ESCAPE.equalsUncached(normalizedEncoding, TS_ENCODING) ||
                        T_UNICODE_ESCAPE.equalsUncached(normalizedEncoding, TS_ENCODING) ||
                        T_NORM_UNICODEESCAPE.equalsUncached(normalizedEncoding, TS_ENCODING)) {
            return false;
        }
        CharsetMapping.CharsetWrapper charset = CharsetMapping.getCharsetNormalized(normalizedEncoding);
        return charset != null && charset.bom() == null;
    }

    @Builtin(name = "lookup", minNumOfPositionalArgs = 1, parameterNames = {"encoding"})
    @ArgumentClinic(name = "encoding", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    abstract static class LookupNode extends PythonUnaryClinicBuiltinNode {
        @Specialization
        static PTuple lookup(VirtualFrame frame, TruffleString encoding,
                        @Bind Node inliningTarget,
                        @Cached PyCodecLookupNode lookup) {
            return lookup.execute(frame, inliningTarget, encoding);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.LookupNodeClinicProviderGen.INSTANCE;
        }
    }

    @GenerateUncached
    @GenerateInline // always used eagerly, reconsider if used "lazily"
    @GenerateCached(false)
    public abstract static class PyCodecLookupNode extends PNodeWithContext {
        public abstract PTuple execute(Frame frame, Node inliningTarget, TruffleString encoding);

        @TruffleBoundary
        public static PTuple executeUncached(TruffleString encoding) {
            return CodecsModuleBuiltinsFactory.PyCodecLookupNodeGen.getUncached().execute(null, null, encoding);
        }

        @Specialization
        static PTuple lookup(VirtualFrame frame, Node inliningTarget, TruffleString encoding,
                        @Cached CodecsRegistry.EnsureRegistryInitializedNode ensureRegistryInitializedNode,
                        @Cached(inline = false) CallUnaryMethodNode callNode,
                        @Cached PyObjectTypeCheck typeCheck,
                        @Cached(inline = false) PyObjectSizeNode sizeNode,
                        @Cached InlinedConditionProfile hasSearchPathProfile,
                        @Cached InlinedConditionProfile hasTruffleEncodingProfile,
                        @Cached InlinedConditionProfile isTupleProfile,
                        @Cached NormalizeEncodingNameNode normalizeEncodingNameNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PRaiseNode raiseNode) {
            TruffleString normalizedEncoding = normalizeEncodingNameNode.execute(inliningTarget, encoding);
            PythonContext context = PythonContext.get(inliningTarget);
            ensureRegistryInitializedNode.execute(frame, inliningTarget, context);
            PTuple result = getSearchPath(context, normalizedEncoding);
            if (hasSearchPathProfile.profile(inliningTarget, result != null)) {
                return result;
            }
            if (hasTruffleEncodingProfile.profile(inliningTarget, hasTruffleEncodingNormalized(normalizedEncoding))) {
                PythonModule codecs = context.lookupBuiltinModule(T__CODECS_TRUFFLE);
                Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
                try {
                    TruffleString canonicalName = CharsetMapping.getCanonicalPythonEncodingName(normalizedEncoding);
                    result = CodecsTruffleModuleBuiltins.codecsInfo(codecs, canonicalName, context);
                } finally {
                    BoundaryCallContext.exit(frame, boundaryCallData, savedState);
                }
            } else {
                Object[] searchPaths = getSearchPaths(context);
                int i = 0;
                for (; i < searchPaths.length; i++) {
                    Object obj = callNode.executeObject(frame, searchPaths[i], normalizedEncoding);
                    if (obj != PNone.NONE) {
                        if (isTupleProfile.profile(inliningTarget, !isTupleInstanceCheck(frame, inliningTarget, obj, 4, typeCheck, sizeNode))) {
                            throw raiseNode.raise(inliningTarget, TypeError, CODEC_SEARCH_MUST_RETURN_4);
                        }
                        result = (PTuple) obj;
                        break;
                    }
                }
                LoopNode.reportLoopCount(inliningTarget, i);
            }
            if (result != null) {
                putSearchPath(context, normalizedEncoding, result);
                return result;
            }
            throw raiseNode.raise(inliningTarget, LookupError, T_UNKNOWN_ENCODING, encoding);
        }

        @TruffleBoundary
        private static void putSearchPath(PythonContext ctx, TruffleString key, PTuple value) {
            ctx.getCodecSearchCache().put(key, value);
        }

        @TruffleBoundary
        private static PTuple getSearchPath(PythonContext ctx, TruffleString key) {
            return ctx.getCodecSearchCache().get(key);
        }

        @TruffleBoundary
        private static Object[] getSearchPaths(PythonContext ctx) {
            List<Object> l = ctx.getCodecSearchPath();
            return ctx.getCodecSearchPath().toArray(new Object[l.size()]);
        }
    }

    private static boolean isTupleInstanceCheck(VirtualFrame frame, Node inliningTarget, Object result, int len, PyObjectTypeCheck typeCheck, PyObjectSizeNode sizeNode) throws PException {
        return typeCheck.execute(inliningTarget, result, PythonBuiltinClassType.PTuple) && sizeNode.execute(frame, inliningTarget, result) == len;
    }

    @Builtin(name = "register", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class RegisterNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object lookup(VirtualFrame frame, Object searchFunction,
                        @Bind Node inliningTarget,
                        @Cached CodecsRegistry.EnsureRegistryInitializedNode ensureRegistryInitializedNode,
                        @Cached PyCallableCheckNode callableCheckNode,
                        @Cached PRaiseNode raiseNode) {
            if (callableCheckNode.execute(inliningTarget, searchFunction)) {
                PythonContext context = PythonContext.get(inliningTarget);
                ensureRegistryInitializedNode.execute(frame, inliningTarget, context);
                add(context, searchFunction);
                return PNone.NONE;
            } else {
                throw raiseNode.raise(inliningTarget, TypeError, ARG_MUST_BE_CALLABLE);
            }
        }

        @TruffleBoundary
        private static void add(PythonContext context, Object searchFunction) {
            context.getCodecSearchPath().add(searchFunction);
        }
    }

    @Builtin(name = "unregister", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class UnregisterNode extends PythonUnaryBuiltinNode {
        @Specialization
        Object unregister(Object searchFunction) {
            PythonContext context = PythonContext.get(this);
            remove(context, searchFunction);
            return PNone.NONE;
        }

        @TruffleBoundary
        private static void remove(PythonContext context, Object searchFunction) {
            context.getCodecSearchPath().remove(searchFunction);
            context.getCodecSearchCache().clear();
        }
    }

    @Builtin(name = "_forget_codec", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ForgetCodecNode extends PythonUnaryBuiltinNode {
        @Specialization
        Object forget(VirtualFrame frame, PBytesLike encoding,
                        @Cached AsciiDecodeNode asciiDecodeNode) {
            PTuple decodeResult = (PTuple) asciiDecodeNode.execute(frame, encoding, PNone.NO_VALUE);
            ObjectSequenceStorage resultStorage = (ObjectSequenceStorage) decodeResult.getSequenceStorage();
            forget((TruffleString) resultStorage.getObjectItemNormalized(0));
            return PNone.NONE;
        }

        @Specialization
        @TruffleBoundary
        Object forget(TruffleString encoding) {
            var cache = PythonContext.get(this).getCodecSearchCache();
            cache.remove(encoding);
            cache.remove(CharsetMapping.normalizeUncached(encoding));
            return PNone.NONE;
        }
    }

    @Builtin(name = "register_error", minNumOfPositionalArgs = 2, parameterNames = {"name", "handler"})
    @ArgumentClinic(name = "name", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    abstract static class RegisterErrorNode extends PythonBinaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.RegisterErrorNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        Object register(VirtualFrame frame, TruffleString name, Object handler,
                        @Bind Node inliningTarget,
                        @Cached PyCodecRegisterErrorNode registerErrorNode) {
            registerErrorNode.execute(frame, inliningTarget, name, handler);
            return PNone.NONE;
        }
    }

    @Builtin(name = "lookup_error", minNumOfPositionalArgs = 1, parameterNames = {"name"})
    @ArgumentClinic(name = "name", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    abstract static class LookupErrorNode extends PythonUnaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.LookupErrorNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        Object lookup(VirtualFrame frame, TruffleString name,
                        @Bind Node inliningTarget,
                        @Cached PyCodecLookupErrorNode errorNode) {
            return errorNode.execute(frame, inliningTarget, name);
        }
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class AddCodecExceptionNoteNode extends Node {
        abstract void execute(VirtualFrame frame, Node inliningTarget, PException exception, TruffleString operation, TruffleString encoding);

        @Specialization
        static void addNote(VirtualFrame frame, Node inliningTarget, PException exception, TruffleString operation, TruffleString encoding,
                        @Cached PyObjectReprAsTruffleStringNode reprNode,
                        @Cached(inline = false) SimpleTruffleStringFormatNode formatNode,
                        @Cached PyObjectCallMethodObjArgs callMethodNode) {
            TruffleString encodingRepr = reprNode.execute(frame, inliningTarget, encoding);
            TruffleString note = formatNode.format("%s with %s codec failed", operation, encodingRepr);
            callMethodNode.execute(frame, inliningTarget, exception.getUnreifiedException(), T_ADD_NOTE, note);
        }
    }

    @GenerateInline
    @GenerateCached(false)
    public abstract static class PyCodecEncodeTextNode extends Node {
        public abstract Object execute(VirtualFrame frame, Node inliningTarget, TruffleString self, TruffleString encoding, TruffleString errors);

        @Specialization
        static Object encodeText(VirtualFrame frame, Node inliningTarget, TruffleString self, TruffleString encoding, TruffleString errors,
                        @Bind PythonLanguage language,
                        @Cached NormalizeEncodingNameNode normalizeNode,
                        @Cached TruffleString.EqualNode equalNode,
                        @Cached InlinedConditionProfile shortcutProfile,
                        @Cached(inline = false) CodecsEncodeToJavaBytesNode fastEncodeNode,
                        @Cached(inline = false) CodecsTruffleModuleBuiltins.LookupTextEncoding lookupTextEncodingNode,
                        @Cached PyTupleGetItem getCodecItemNode,
                        @Cached(inline = false) CallBinaryMethodNode callEncoderNode,
                        @Cached AddCodecExceptionNoteNode addNoteNode,
                        @Cached PyObjectTypeCheck typeCheck,
                        @Cached(inline = false) PyObjectSizeNode sizeNode,
                        @Cached InlinedConditionProfile isTupleProfile,
                        @Cached PyTupleGetItem getResultItemNode,
                        @Cached PRaiseNode raiseNode) {
            TruffleString normalized = normalizeNode.execute(inliningTarget, encoding);
            if (shortcutProfile.profile(inliningTarget, isShortcutTextEncodingNormalized(normalized, equalNode))) {
                return PFactory.createBytes(language, fastEncodeNode.execute(frame, self, encoding, errors));
            }
            Object codecInfo = lookupTextEncodingNode.execute(frame, encoding, T_CODECS_ENCODE);
            Object encoder = getCodecItemNode.execute(inliningTarget, codecInfo, 0);
            Object result;
            try {
                result = callEncoderNode.executeObject(frame, encoder, self, errors);
            } catch (PException e) {
                addNoteNode.execute(frame, inliningTarget, e, T_ENCODING_OP, encoding);
                throw e;
            }
            if (isTupleProfile.profile(inliningTarget, !isTupleInstanceCheck(frame, inliningTarget, result, 2, typeCheck, sizeNode))) {
                throw raiseNode.raise(inliningTarget, TypeError, S_MUST_RETURN_TUPLE, "encoder");
            }
            return getResultItemNode.execute(inliningTarget, result, 0);
        }
    }

    @GenerateInline
    @GenerateCached(false)
    public abstract static class PyCodecDecodeTextNode extends Node {
        public abstract Object execute(VirtualFrame frame, Node inliningTarget, Object self, TruffleString encoding, TruffleString errors);

        @Specialization
        static Object decodeText(VirtualFrame frame, Node inliningTarget, Object self, TruffleString encoding, TruffleString errors,
                        @Cached NormalizeEncodingNameNode normalizeNode,
                        @Cached TruffleString.EqualNode equalNode,
                        @Cached InlinedConditionProfile shortcutProfile,
                        @Cached(inline = false) CodecsDecodeNode fastDecodeNode,
                        @Cached(inline = false) CodecsTruffleModuleBuiltins.LookupTextEncoding lookupTextEncodingNode,
                        @Cached PyTupleGetItem getCodecItemNode,
                        @Cached(inline = false) CallBinaryMethodNode callDecoderNode,
                        @Cached AddCodecExceptionNoteNode addNoteNode,
                        @Cached PyObjectTypeCheck typeCheck,
                        @Cached(inline = false) PyObjectSizeNode sizeNode,
                        @Cached InlinedConditionProfile isTupleProfile,
                        @Cached PyTupleGetItem getResultItemNode,
                        @Cached PRaiseNode raiseNode) {
            TruffleString normalized = normalizeNode.execute(inliningTarget, encoding);
            if (shortcutProfile.profile(inliningTarget, isShortcutTextEncodingNormalized(normalized, equalNode))) {
                Object tuple = fastDecodeNode.execute(frame, self, encoding, errors, true);
                return getResultItemNode.execute(inliningTarget, tuple, 0);
            }
            Object codecInfo = lookupTextEncodingNode.execute(frame, encoding, T_CODECS_DECODE);
            Object decoder = getCodecItemNode.execute(inliningTarget, codecInfo, 1);
            Object result;
            try {
                result = callDecoderNode.executeObject(frame, decoder, self, errors);
            } catch (PException e) {
                addNoteNode.execute(frame, inliningTarget, e, T_DECODING_OP, encoding);
                throw e;
            }
            if (isTupleProfile.profile(inliningTarget, !isTupleInstanceCheck(frame, inliningTarget, result, 2, typeCheck, sizeNode))) {
                throw raiseNode.raise(inliningTarget, TypeError, S_MUST_RETURN_TUPLE, "decoder");
            }
            return getResultItemNode.execute(inliningTarget, result, 0);
        }
    }

    @Builtin(name = J_ENCODE, minNumOfPositionalArgs = 1, parameterNames = {"obj", "encoding", "errors"})
    @ArgumentClinic(name = "encoding", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_UTF8")
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT")
    @GenerateNodeFactory
    public abstract static class EncodeNode extends PythonTernaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.EncodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object encode(VirtualFrame frame, Object obj, TruffleString encoding, TruffleString errors,
                        @Bind Node inliningTarget,
                        @Cached SequenceStorageNodes.GetItemNode getItemNode,
                        @Cached SequenceStorageNodes.GetItemNode getResultItemNode,
                        @Cached PyCodecLookupNode lookupNode,
                        @Cached CallBinaryMethodNode callEncoderNode,
                        @Cached AddCodecExceptionNoteNode addNoteNode,
                        @Cached PyObjectSizeNode sizeNode,
                        @Cached PyObjectTypeCheck typeCheck,
                        @Cached InlinedConditionProfile isTupleProfile,
                        @Cached PRaiseNode raiseNode) {
            Object encoder = CodecsModuleBuiltins.encoder(frame, inliningTarget, encoding, lookupNode, getItemNode);
            Object result;
            try {
                result = callEncoderNode.executeObject(frame, encoder, obj, errors);
            } catch (PException e) {
                addNoteNode.execute(frame, inliningTarget, e, T_ENCODING_OP, encoding);
                throw e;
            }
            if (isTupleProfile.profile(inliningTarget, !isTupleInstanceCheck(frame, inliningTarget, result, 2, typeCheck, sizeNode))) {
                throw raiseNode.raise(inliningTarget, TypeError, S_MUST_RETURN_TUPLE, "encoder");
            }
            return getResultItemNode.execute(((PTuple) result).getSequenceStorage(), 0);
        }
    }

    @Builtin(name = J_DECODE, minNumOfPositionalArgs = 1, parameterNames = {"obj", "encoding", "errors"})
    @ArgumentClinic(name = "encoding", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_UTF8")
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT")
    @GenerateNodeFactory
    public abstract static class DecodeNode extends PythonTernaryClinicBuiltinNode {

        public final Object executeWithStrings(VirtualFrame frame, Object obj, TruffleString encoding, TruffleString errors) {
            return executeWithoutClinic(frame, obj, encoding, errors);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.DecodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object decode(VirtualFrame frame, Object obj, TruffleString encoding, TruffleString errors,
                        @Bind Node inliningTarget,
                        @Cached SequenceStorageNodes.GetItemNode getItemNode,
                        @Cached SequenceStorageNodes.GetItemNode getResultItemNode,
                        @Cached PyCodecLookupNode lookupNode,
                        @Cached CallBinaryMethodNode callEncoderNode,
                        @Cached AddCodecExceptionNoteNode addNoteNode,
                        @Cached PyObjectSizeNode sizeNode,
                        @Cached PyObjectTypeCheck typeCheck,
                        @Cached InlinedConditionProfile isTupleProfile,
                        @Cached PRaiseNode raiseNode) {
            Object decoder = CodecsModuleBuiltins.decoder(frame, inliningTarget, encoding, lookupNode, getItemNode);
            Object result;
            try {
                result = callEncoderNode.executeObject(frame, decoder, obj, errors);
            } catch (PException e) {
                addNoteNode.execute(frame, inliningTarget, e, T_DECODING_OP, encoding);
                throw e;
            }
            if (isTupleProfile.profile(inliningTarget, !isTupleInstanceCheck(frame, inliningTarget, result, 2, typeCheck, sizeNode))) {
                throw raiseNode.raise(inliningTarget, TypeError, S_MUST_RETURN_TUPLE, "decoder");
            }
            return getResultItemNode.execute(((PTuple) result).getSequenceStorage(), 0);
        }
    }

    private static Object codecGetItem(VirtualFrame frame, Node inliningTarget, TruffleString encoding, int index, PyCodecLookupNode lookupNode, SequenceStorageNodes.GetItemNode getItemNode) {
        PTuple t = lookupNode.execute(frame, inliningTarget, encoding);
        return getItemNode.execute(t.getSequenceStorage(), index);
    }

    private static Object encoder(VirtualFrame frame, Node inliningTarget, TruffleString encoding, PyCodecLookupNode lookupNode, SequenceStorageNodes.GetItemNode getItemNode) {
        return codecGetItem(frame, inliningTarget, encoding, 0, lookupNode, getItemNode);
    }

    private static Object decoder(VirtualFrame frame, Node inliningTarget, TruffleString encoding, PyCodecLookupNode lookupNode, SequenceStorageNodes.GetItemNode getItemNode) {
        return codecGetItem(frame, inliningTarget, encoding, 1, lookupNode, getItemNode);
    }

    @Builtin(name = "utf_8_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class UTF8EncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsEncodeNode encode) {
            return encode.execute(frame, obj, T_UTF8, errors);
        }
    }

    @Builtin(name = "utf_8_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UTF8DecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors, Object ffinal,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_UTF8, errors, ffinal);
        }
    }

    private static final byte[] UTF7_BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".getBytes(StandardCharsets.US_ASCII);

    private static boolean isUtf7Direct(int cp) {
        return cp == '\t' || cp == '\n' || cp == '\r' || (cp >= 0x20 && cp <= 0x7D && cp != '+' && cp != '\\');
    }

    private static boolean isUtf7Base64(int ch) {
        return (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '+' || ch == '/';
    }

    private static int fromUtf7Base64(int ch) {
        if (ch >= 'A' && ch <= 'Z') {
            return ch - 'A';
        }
        if (ch >= 'a' && ch <= 'z') {
            return ch - 'a' + 26;
        }
        if (ch >= '0' && ch <= '9') {
            return ch - '0' + 52;
        }
        if (ch == '+') {
            return 62;
        }
        if (ch == '/') {
            return 63;
        }
        return -1;
    }

    private static TruffleString checkErrorsOrDefault(Node inliningTarget, Object errors, CastToTruffleStringNode castErrorsNode, PRaiseNode raiseNode) {
        if (errors == PNone.NO_VALUE || errors == PNone.NONE) {
            return T_STRICT;
        }
        try {
            return castErrorsNode.execute(inliningTarget, errors);
        } catch (CannotCastException e) {
            throw raiseNode.raise(inliningTarget, TypeError, T_ERRORS_MUST_BE_STR_OR_NONE, errors);
        }
    }

    @Builtin(name = "utf_7_encode", minNumOfPositionalArgs = 1, parameterNames = {"str", "errors"})
    @GenerateNodeFactory
    abstract static class UTF7EncodeNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isString(obj)")
        static Object encode(Object obj, Object errors,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached CastToTruffleStringNode castStrNode,
                        @Cached CastToTruffleStringNode castErrorsNode,
                        @Cached PRaiseNode raiseNode) {
            checkErrorsOrDefault(inliningTarget, errors, castErrorsNode, raiseNode);
            TruffleString input = castStrNode.execute(inliningTarget, obj);
            Object[] items = encodeUtf7(input);
            return PFactory.createTuple(language, new Object[]{PFactory.createBytes(language, (byte[]) items[0]), items[1]});
        }

        @Fallback
        static Object fallback(Object obj, @SuppressWarnings("unused") Object errors,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.CANT_CONVERT_TO_STR_IMPLICITLY, obj);
        }

        @TruffleBoundary
        private static Object[] encodeUtf7(TruffleString input) {
            int len = input.codePointLengthUncached(TS_ENCODING);
            if (len == 0) {
                return new Object[]{PythonUtils.EMPTY_BYTE_ARRAY, 0};
            }
            ByteArrayBuffer out = new ByteArrayBuffer(len);
            boolean inShift = false;
            int base64bits = 0;
            long base64buffer = 0;
            for (int i = 0; i < len; i++) {
                int cp = input.codePointAtIndexUncached(i, TS_ENCODING);
                if (!inShift) {
                    if (cp == '+') {
                        out.append('+');
                        out.append('-');
                    } else if (isUtf7Direct(cp)) {
                        out.append(cp);
                    } else {
                        out.append('+');
                        inShift = true;
                        long state = feedUtf7CodePoint(out, cp, base64bits, base64buffer);
                        base64bits = (int) (state >>> 32);
                        base64buffer = state & 0xFFFFFFFFL;
                    }
                } else {
                    if (isUtf7Direct(cp)) {
                        if (base64bits > 0) {
                            out.append(UTF7_BASE64[(int) ((base64buffer << (6 - base64bits)) & 0x3F)]);
                            base64bits = 0;
                            base64buffer = 0;
                        }
                        if (isUtf7Base64(cp) || cp == '-') {
                            out.append('-');
                        }
                        out.append(cp);
                        inShift = false;
                    } else {
                        long state = feedUtf7CodePoint(out, cp, base64bits, base64buffer);
                        base64bits = (int) (state >>> 32);
                        base64buffer = state & 0xFFFFFFFFL;
                    }
                }
            }
            if (inShift) {
                if (base64bits > 0) {
                    out.append(UTF7_BASE64[(int) ((base64buffer << (6 - base64bits)) & 0x3F)]);
                }
                out.append('-');
            }
            return new Object[]{out.getByteArray(), len};
        }

        private static long feedUtf7CodePoint(ByteArrayBuffer out, int cp, int bitsIn, long bufIn) {
            int bits = bitsIn;
            long buf = bufIn;
            if (cp <= 0xFFFF) {
                buf = (buf << 16) | (cp & 0xFFFFL);
                bits += 16;
            } else {
                buf = (buf << 16) | (Character.highSurrogate(cp) & 0xFFFFL);
                bits += 16;
                while (bits >= 6) {
                    out.append(UTF7_BASE64[(int) ((buf >> (bits - 6)) & 0x3F)]);
                    bits -= 6;
                }
                buf &= (1L << bits) - 1;
                buf = (buf << 16) | (Character.lowSurrogate(cp) & 0xFFFFL);
                bits += 16;
            }
            while (bits >= 6) {
                out.append(UTF7_BASE64[(int) ((buf >> (bits - 6)) & 0x3F)]);
                bits -= 6;
            }
            buf &= (1L << bits) - 1;
            return (((long) bits) << 32) | (buf & 0xFFFFFFFFL);
        }
    }

    @Builtin(name = "utf_7_decode", minNumOfPositionalArgs = 1, parameterNames = {"data", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UTF7DecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object decode(VirtualFrame frame, Object obj, Object errorsObj, Object ffinal,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached CastToTruffleStringNode castErrorsNode,
                        @Cached PyObjectIsTrueNode isTrueNode,
                        @Cached PyObjectGetBuffer getBuffer,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PyBufferRelease releaseBuffer,
                        @Cached PRaiseNode raiseNode) {
            TruffleString errors = checkErrorsOrDefault(inliningTarget, errorsObj, castErrorsNode, raiseNode);
            boolean finalData = ffinal != PNone.NO_VALUE && isTrueNode.execute(frame, ffinal);
            Object buffer = getBuffer.executeReadonly(frame, obj);
            try {
                Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
                try {
                    Object[] items = decodeUtf7Stateful(inliningTarget, obj, buffer, errors, finalData);
                    return PFactory.createTuple(language, items);
                } finally {
                    BoundaryCallContext.exit(frame, boundaryCallData, savedState);
                }
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @TruffleBoundary
        private static Object[] decodeUtf7Stateful(Node node, Object initialInput, Object initialBuffer, TruffleString errors, boolean finalData) {
            boolean releaseBuffer = false;
            Object currentBuffer = initialBuffer;
            Object currentSrcObj = initialInput;
            PythonBufferAccessLibrary bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
            try {
                final int originalLen = bufferLib.getBufferLength(currentBuffer);
                int len = originalLen;
                byte[] bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                TruffleStringBuilderUTF32 out = TruffleStringBuilder.createUTF32();
                ErrorHandlers.ErrorHandlerCache handlerCache = new ErrorHandlers.ErrorHandlerCache();

                boolean inShift = false;
                int shiftStart = 0;
                int base64bits = 0;
                long base64buffer = 0;
                int surrogate = 0;
                int[] shiftOut = new int[16];
                int shiftOutLen = 0;

                int p = 0;
                while (p < len) {
                    int ch = bytes[p] & 0xFF;
                    if (inShift) {
                        int b64 = fromUtf7Base64(ch);
                        if (b64 >= 0) {
                            base64buffer = (base64buffer << 6) | b64;
                            base64bits += 6;
                            p++;
                            if (base64bits >= 16) {
                                int outCh = (int) ((base64buffer >> (base64bits - 16)) & 0xFFFF);
                                base64bits -= 16;
                                base64buffer &= (1L << base64bits) - 1;
                                if (surrogate != 0) {
                                    if (outCh >= 0xDC00 && outCh <= 0xDFFF) {
                                        shiftOut = appendShiftCp(shiftOut, shiftOutLen++, Character.toCodePoint((char) surrogate, (char) outCh));
                                        surrogate = 0;
                                    } else {
                                        shiftOut = appendShiftCp(shiftOut, shiftOutLen++, surrogate);
                                        surrogate = 0;
                                        if (outCh >= 0xD800 && outCh <= 0xDBFF) {
                                            surrogate = outCh;
                                        } else {
                                            shiftOut = appendShiftCp(shiftOut, shiftOutLen++, outCh);
                                        }
                                    }
                                } else if (outCh >= 0xD800 && outCh <= 0xDBFF) {
                                    surrogate = outCh;
                                } else {
                                    shiftOut = appendShiftCp(shiftOut, shiftOutLen++, outCh);
                                }
                            }
                        } else {
                            inShift = false;
                            p++;
                            if (p == shiftStart + 2) {
                                if (ch == '-') {
                                    TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '+', 1, true);
                                } else {
                                    ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, T_UTF_7, currentSrcObj,
                                                    shiftStart, p, T_UTF7_ILL_FORMED);
                                    TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                                    p = res.newPos;
                                    if (res.srcObjChanged) {
                                        Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                        if (releaseBuffer) {
                                            PyBufferRelease.getUncached().execute(null, currentBuffer);
                                        }
                                        currentBuffer = newBuf;
                                        releaseBuffer = true;
                                        currentSrcObj = res.newSrcObj;
                                        bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                        len = bufferLib.getBufferLength(currentBuffer);
                                        bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                                    }
                                }
                                shiftOutLen = 0;
                                surrogate = 0;
                                base64bits = 0;
                                base64buffer = 0;
                                continue;
                            }

                            flushShiftOut(out, shiftOut, shiftOutLen);
                            shiftOutLen = 0;

                            if (base64bits >= 6 || (base64bits > 0 && base64buffer != 0)) {
                                TruffleString reason = base64bits >= 6 ? T_UTF7_PARTIAL : T_UTF7_NONZERO_PADDING;
                                surrogate = 0;
                                base64bits = 0;
                                base64buffer = 0;
                                ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, T_UTF_7, currentSrcObj,
                                                shiftStart, p, reason);
                                TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                                p = res.newPos;
                                if (res.srcObjChanged) {
                                    Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                    if (releaseBuffer) {
                                        PyBufferRelease.getUncached().execute(null, currentBuffer);
                                    }
                                    currentBuffer = newBuf;
                                    releaseBuffer = true;
                                    currentSrcObj = res.newSrcObj;
                                    bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                    len = bufferLib.getBufferLength(currentBuffer);
                                    bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                                }
                                continue;
                            }

                            base64bits = 0;
                            base64buffer = 0;

                            if (surrogate != 0) {
                                if (ch >= 0x80) {
                                    surrogate = 0;
                                    ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, T_UTF_7, currentSrcObj,
                                                    p - 1, p, T_UTF7_UNEXPECTED_SPECIAL);
                                    TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                                    p = res.newPos;
                                    if (res.srcObjChanged) {
                                        Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                        if (releaseBuffer) {
                                            PyBufferRelease.getUncached().execute(null, currentBuffer);
                                        }
                                        currentBuffer = newBuf;
                                        releaseBuffer = true;
                                        currentSrcObj = res.newSrcObj;
                                        bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                        len = bufferLib.getBufferLength(currentBuffer);
                                        bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                                    }
                                    continue;
                                }
                                TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, surrogate, 1, true);
                                surrogate = 0;
                            }

                            if (ch != '-') {
                                if (ch >= 0x80) {
                                    ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, T_UTF_7, currentSrcObj,
                                                    p - 1, p, T_UTF7_UNEXPECTED_SPECIAL);
                                    TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                                    p = res.newPos;
                                    if (res.srcObjChanged) {
                                        Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                        if (releaseBuffer) {
                                            PyBufferRelease.getUncached().execute(null, currentBuffer);
                                        }
                                        currentBuffer = newBuf;
                                        releaseBuffer = true;
                                        currentSrcObj = res.newSrcObj;
                                        bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                        len = bufferLib.getBufferLength(currentBuffer);
                                        bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                                    }
                                } else {
                                    TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, ch, 1, true);
                                }
                            }
                        }
                    } else if (ch == '+') {
                        shiftStart = p;
                        inShift = true;
                        base64bits = 0;
                        base64buffer = 0;
                        surrogate = 0;
                        shiftOutLen = 0;
                        p++;
                    } else if (ch < 0x80) {
                        TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, ch, 1, true);
                        p++;
                    } else {
                        p++;
                        ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, T_UTF_7, currentSrcObj,
                                        p - 1, p, T_UTF7_UNEXPECTED_SPECIAL);
                        TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                        p = res.newPos;
                        if (res.srcObjChanged) {
                            Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                            if (releaseBuffer) {
                                PyBufferRelease.getUncached().execute(null, currentBuffer);
                            }
                            currentBuffer = newBuf;
                            releaseBuffer = true;
                            currentSrcObj = res.newSrcObj;
                            bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                            len = bufferLib.getBufferLength(currentBuffer);
                            bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                        }
                    }

                    if (p == len && inShift) {
                        if (!finalData) {
                            p = shiftStart;
                            break;
                        }
                        inShift = false;
                        flushShiftOut(out, shiftOut, shiftOutLen);
                        shiftOutLen = 0;
                        if (surrogate != 0 || base64bits >= 6 || (base64bits > 0 && base64buffer != 0)) {
                            surrogate = 0;
                            base64bits = 0;
                            base64buffer = 0;
                            ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, T_UTF_7, currentSrcObj,
                                            shiftStart, len, T_UTF7_UNTERMINATED);
                            TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                            p = res.newPos;
                            if (res.srcObjChanged) {
                                Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                if (releaseBuffer) {
                                    PyBufferRelease.getUncached().execute(null, currentBuffer);
                                }
                                currentBuffer = newBuf;
                                releaseBuffer = true;
                                currentSrcObj = res.newSrcObj;
                                bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                len = bufferLib.getBufferLength(currentBuffer);
                                bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                            }
                        }
                    }
                }

                TruffleString decoded = TruffleStringBuilder.ToStringNode.getUncached().execute(out, false);
                return new Object[]{decoded, finalData ? originalLen : p};
            } finally {
                if (releaseBuffer) {
                    PyBufferRelease.getUncached().execute(null, currentBuffer);
                }
            }
        }

        private static int[] appendShiftCp(int[] arr, int idx, int cp) {
            int[] target = arr;
            if (idx >= target.length) {
                int[] next = new int[target.length * 2];
                PythonUtils.arraycopy(target, 0, next, 0, target.length);
                target = next;
            }
            target[idx] = cp;
            return target;
        }

        @TruffleBoundary
        private static void flushShiftOut(TruffleStringBuilderUTF32 out, int[] shiftOut, int shiftOutLen) {
            for (int i = 0; i < shiftOutLen; i++) {
                TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, shiftOut[i], 1, true);
            }
        }
    }

    @Builtin(name = "utf_16_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "byteorder"})
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @ArgumentClinic(name = "byteorder", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class UTF16EncodeNode extends PythonTernaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.UTF16EncodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object encode(VirtualFrame frame, Object obj, TruffleString errors, int byteorder,
                        @Cached CodecsEncodeNode encode) {
            TruffleString encoding = byteorder == 0 ? T_UTF_16 : (byteorder < 0 ? T_UTF_16_LE : T_UTF_16_BE);
            return encode.execute(frame, obj, encoding, errors);
        }
    }

    @Builtin(name = "utf_16_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UTF16DecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors, Object ffinal,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_UTF_16, errors, ffinal);
        }
    }

    @Builtin(name = "utf_16_le_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class UTF16LEEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsEncodeNode encode) {
            return encode.execute(frame, obj, T_UTF_16_LE, errors);
        }
    }

    @Builtin(name = "utf_16_le_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UTF16LEDecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors, Object ffinal,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_UTF_16_LE, errors, ffinal);
        }
    }

    @Builtin(name = "utf_16_be_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class UTF16BEEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsEncodeNode encode) {
            return encode.execute(frame, obj, T_UTF_16_BE, errors);
        }
    }

    @Builtin(name = "utf_16_be_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UTF16BEDecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors, Object ffinal,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_UTF_16_BE, errors, ffinal);
        }
    }

    private static PTuple utfExDecode(VirtualFrame frame, Node inliningTarget, PythonLanguage language, Object obj, TruffleString errors, int byteorder, boolean ffinal, boolean isUtf32,
                    PyObjectGetBuffer getBuffer, PythonBufferAccessLibrary bufferLib, TruffleString.FromByteArrayNode fromByteArrayNode, TruffleString.IsValidNode isValidNode,
                    TruffleString.SwitchEncodingNode switchEncodingNode, InlinedConditionProfile fastPathProfile, CharsetLookupNode charsetLookupNode,
                    BoundaryCallData boundaryCallData, PyBufferRelease releaseBuffer) {
        Object buffer = getBuffer.executeReadonly(frame, obj);
        try {
            int len = bufferLib.getBufferLength(buffer);
            byte[] bytes = bufferLib.getInternalOrCopiedByteArray(buffer);
            int stride = isUtf32 ? 4 : 2;
            int detectedOrder = byteorder;
            int offset = 0;
            if (detectedOrder == 0) {
                if (len < stride) {
                    if (!ffinal || len == 0) {
                        return PFactory.createTuple(language, new Object[]{T_EMPTY_STRING, 0, 0});
                    }
                } else if (!isUtf32) {
                    if ((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe) {
                        detectedOrder = -1;
                        offset = 2;
                    } else if ((bytes[0] & 0xff) == 0xfe && (bytes[1] & 0xff) == 0xff) {
                        detectedOrder = 1;
                        offset = 2;
                    }
                } else {
                    if ((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe && bytes[2] == 0 && bytes[3] == 0) {
                        detectedOrder = -1;
                        offset = 4;
                    } else if (bytes[0] == 0 && bytes[1] == 0 && (bytes[2] & 0xff) == 0xfe && (bytes[3] & 0xff) == 0xff) {
                        detectedOrder = 1;
                        offset = 4;
                    }
                }
            }
            boolean little = detectedOrder < 0 || (detectedOrder == 0 && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN);
            TruffleString targetEncoding = isUtf32 ? (little ? T_UTF_32_LE : T_UTF_32_BE) : (little ? T_UTF_16_LE : T_UTF_16_BE);
            CharsetMapping.CharsetWrapper charset = charsetLookupNode.execute(inliningTarget, targetEncoding);
            TruffleString.Encoding tStringEncoding = charset.tStringEncoding();
            if (tStringEncoding != null && ((len - offset) & (stride - 1)) == 0) {
                TruffleString direct = fromByteArrayNode.execute(bytes, offset, len - offset, tStringEncoding, true);
                if (fastPathProfile.profile(inliningTarget, isValidNode.execute(direct, tStringEncoding))) {
                    return PFactory.createTuple(language, new Object[]{switchEncodingNode.execute(direct, TS_ENCODING), len, detectedOrder});
                }
            }
            Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
            try {
                Object[] items = CodecsDecodeNode.decodeSlowPath(obj, targetEncoding, errors, ffinal, charset, buffer, offset);
                return PFactory.createTuple(language, new Object[]{items[0], items[1], detectedOrder});
            } finally {
                BoundaryCallContext.exit(frame, boundaryCallData, savedState);
            }
        } finally {
            releaseBuffer.execute(frame, buffer);
        }
    }

    @Builtin(name = "utf_16_ex_decode", minNumOfPositionalArgs = 1, parameterNames = {"data", "errors", "byteorder", "final"})
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @ArgumentClinic(name = "byteorder", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @ArgumentClinic(name = "final", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false", useDefaultForNone = true)
    @GenerateNodeFactory
    abstract static class UTF16EXDecodeNode extends PythonQuaternaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.UTF16EXDecodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object decode(VirtualFrame frame, Object obj, TruffleString errors, int byteorder, boolean ffinal,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                        @Cached TruffleString.FromByteArrayNode fromByteArrayNode,
                        @Cached TruffleString.IsValidNode isValidNode,
                        @Cached TruffleString.SwitchEncodingNode switchEncodingNode,
                        @Cached InlinedConditionProfile fastPathProfile,
                        @Cached(inline = true) CharsetLookupNode charsetLookupNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PyBufferRelease releaseBuffer) {
            return utfExDecode(frame, inliningTarget, language, obj, errors, byteorder, ffinal, false,
                            getBuffer, bufferLib, fromByteArrayNode, isValidNode, switchEncodingNode, fastPathProfile, charsetLookupNode, boundaryCallData, releaseBuffer);
        }
    }

    @Builtin(name = "utf_32_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "byteorder"})
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @ArgumentClinic(name = "byteorder", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class UTF32EncodeNode extends PythonTernaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.UTF32EncodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object encode(VirtualFrame frame, Object obj, TruffleString errors, int byteorder,
                        @Cached CodecsEncodeNode encode) {
            TruffleString encoding = byteorder == 0 ? T_UTF_32 : (byteorder < 0 ? T_UTF_32_LE : T_UTF_32_BE);
            return encode.execute(frame, obj, encoding, errors);
        }
    }

    @Builtin(name = "utf_32_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UTF32DecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors, Object ffinal,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_UTF_32, errors, ffinal);
        }
    }

    @Builtin(name = "utf_32_le_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class UTF32LEEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsEncodeNode encode) {
            return encode.execute(frame, obj, T_UTF_32_LE, errors);
        }
    }

    @Builtin(name = "utf_32_le_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UTF32LEDecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors, Object ffinal,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_UTF_32_LE, errors, ffinal);
        }
    }

    @Builtin(name = "utf_32_be_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class UTF32BEEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsEncodeNode encode) {
            return encode.execute(frame, obj, T_UTF_32_BE, errors);
        }
    }

    @Builtin(name = "utf_32_be_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UTF32BEDecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors, Object ffinal,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_UTF_32_BE, errors, ffinal);
        }
    }

    @Builtin(name = "utf_32_ex_decode", minNumOfPositionalArgs = 1, parameterNames = {"data", "errors", "byteorder", "final"})
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @ArgumentClinic(name = "byteorder", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "0")
    @ArgumentClinic(name = "final", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false", useDefaultForNone = true)
    @GenerateNodeFactory
    abstract static class UTF32EXDecodeNode extends PythonQuaternaryClinicBuiltinNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.UTF32EXDecodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        static Object decode(VirtualFrame frame, Object obj, TruffleString errors, int byteorder, boolean ffinal,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                        @Cached TruffleString.FromByteArrayNode fromByteArrayNode,
                        @Cached TruffleString.IsValidNode isValidNode,
                        @Cached TruffleString.SwitchEncodingNode switchEncodingNode,
                        @Cached InlinedConditionProfile fastPathProfile,
                        @Cached(inline = true) CharsetLookupNode charsetLookupNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PyBufferRelease releaseBuffer) {
            return utfExDecode(frame, inliningTarget, language, obj, errors, byteorder, ffinal, true,
                            getBuffer, bufferLib, fromByteArrayNode, isValidNode, switchEncodingNode, fastPathProfile, charsetLookupNode, boundaryCallData, releaseBuffer);
        }
    }

    @Builtin(name = "unicode_internal_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class UnicodeInternalEncodeNode extends PythonBinaryBuiltinNode {
        @SuppressWarnings("unused")
        @Specialization
        @TruffleBoundary
        Object encode(Object obj, Object errors) {
            throw PRaiseNode.raiseStatic(this, NotImplementedError, toTruffleStringUncached("unicode_internal_encode"));
        }
    }

    @Builtin(name = "unicode_internal_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class UnicodeInternalDecodeNode extends PythonBinaryBuiltinNode {
        @SuppressWarnings("unused")
        @Specialization
        @TruffleBoundary
        Object encode(Object obj, Object errors) {
            throw PRaiseNode.raiseStatic(this, NotImplementedError, toTruffleStringUncached("unicode_internal_decode"));
        }
    }

    @TruffleBoundary
    private static Object[] decodeUnicodeEscapeCommon(Node node, Object initialInput, Object initialBuffer, TruffleString errors, boolean finalData, boolean rawMode, int[] invalidEscape) {
        boolean releaseBuffer = false;
        Object currentBuffer = initialBuffer;
        Object currentSrcObj = initialInput;
        PythonBufferAccessLibrary bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
        TruffleString encodingName = rawMode ? T_RAW_UNICODE_ESCAPE_HYPHEN : T_UNICODE_ESCAPE_HYPHEN;
        try {
            final int originalLen = bufferLib.getBufferLength(currentBuffer);
            int len = originalLen;
            byte[] bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
            TruffleStringBuilderUTF32 out = TruffleStringBuilder.createUTF32();
            ErrorHandlers.ErrorHandlerCache handlerCache = new ErrorHandlers.ErrorHandlerCache();

            int p = 0;
            while (p < len) {
                int ch = bytes[p] & 0xFF;
                if (ch != '\\') {
                    TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, ch, 1, true);
                    p++;
                    continue;
                }

                int backslashPos = p;
                p++;
                if (p >= len) {
                    if (!finalData) {
                        p = backslashPos;
                        break;
                    }
                    if (rawMode) {
                        TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\\', 1, true);
                        break;
                    }
                    ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, encodingName, currentSrcObj,
                                    backslashPos, p, T_UE_END_OF_STRING);
                    TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                    p = res.newPos;
                    if (res.srcObjChanged) {
                        Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                        if (releaseBuffer) {
                            PyBufferRelease.getUncached().execute(null, currentBuffer);
                        }
                        currentBuffer = newBuf;
                        releaseBuffer = true;
                        currentSrcObj = res.newSrcObj;
                        bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                        len = bufferLib.getBufferLength(currentBuffer);
                        bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                    }
                    continue;
                }

                int esc = bytes[p] & 0xFF;
                p++;
                if (rawMode) {
                    if (esc != 'u' && esc != 'U') {
                        TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\\', 1, true);
                        TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, esc, 1, true);
                        continue;
                    }
                } else {
                    switch (esc) {
                        case '\n':
                            continue;
                        case '\\':
                        case '\'':
                        case '\"':
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, esc, 1, true);
                            continue;
                        case 'a':
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\u0007', 1, true);
                            continue;
                        case 'b':
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\b', 1, true);
                            continue;
                        case 'f':
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\f', 1, true);
                            continue;
                        case 'n':
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\n', 1, true);
                            continue;
                        case 'r':
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\r', 1, true);
                            continue;
                        case 't':
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\t', 1, true);
                            continue;
                        case 'v':
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\u000b', 1, true);
                            continue;
                        case '0':
                        case '1':
                        case '2':
                        case '3':
                        case '4':
                        case '5':
                        case '6':
                        case '7': {
                            int code = esc - '0';
                            if (p < len) {
                                int c1 = bytes[p] & 0xFF;
                                if (c1 >= '0' && c1 <= '7') {
                                    code = (code << 3) + (c1 - '0');
                                    p++;
                                    if (p < len) {
                                        int c2 = bytes[p] & 0xFF;
                                        if (c2 >= '0' && c2 <= '7') {
                                            code = (code << 3) + (c2 - '0');
                                            p++;
                                        }
                                    }
                                }
                            }
                            if (code > 0377 && invalidEscape != null && invalidEscape[0] == -1) {
                                invalidEscape[0] = code;
                                invalidEscape[1] = 1;
                            }
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, code, 1, true);
                            continue;
                        }
                        case 'N': {
                            if (p >= len) {
                                if (!finalData) {
                                    p = backslashPos;
                                    break;
                                }
                                ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, encodingName, currentSrcObj,
                                                backslashPos, p, T_UE_MALFORMED_N);
                                TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                                p = res.newPos;
                                if (res.srcObjChanged) {
                                    Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                    if (releaseBuffer) {
                                        PyBufferRelease.getUncached().execute(null, currentBuffer);
                                    }
                                    currentBuffer = newBuf;
                                    releaseBuffer = true;
                                    currentSrcObj = res.newSrcObj;
                                    bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                    len = bufferLib.getBufferLength(currentBuffer);
                                    bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                                }
                                continue;
                            }
                            if ((bytes[p] & 0xFF) != '{') {
                                ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, encodingName, currentSrcObj,
                                                backslashPos, p, T_UE_MALFORMED_N);
                                TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                                p = res.newPos;
                                if (res.srcObjChanged) {
                                    Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                    if (releaseBuffer) {
                                        PyBufferRelease.getUncached().execute(null, currentBuffer);
                                    }
                                    currentBuffer = newBuf;
                                    releaseBuffer = true;
                                    currentSrcObj = res.newSrcObj;
                                    bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                    len = bufferLib.getBufferLength(currentBuffer);
                                    bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                                }
                                continue;
                            }
                            p++;
                            int nameStart = p;
                            while (p < len && (bytes[p] & 0xFF) != '}') {
                                p++;
                            }
                            if (p >= len) {
                                if (!finalData) {
                                    p = backslashPos;
                                    break;
                                }
                                ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, encodingName, currentSrcObj,
                                                backslashPos, p, T_UE_MALFORMED_N);
                                TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                                p = res.newPos;
                                if (res.srcObjChanged) {
                                    Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                    if (releaseBuffer) {
                                        PyBufferRelease.getUncached().execute(null, currentBuffer);
                                    }
                                    currentBuffer = newBuf;
                                    releaseBuffer = true;
                                    currentSrcObj = res.newSrcObj;
                                    bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                    len = bufferLib.getBufferLength(currentBuffer);
                                    bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                                }
                                continue;
                            }
                            int nameLen = p - nameStart;
                            p++; // consume '}'
                            TruffleString errorReason = null;
                            int resolvedCp = -1;
                            if (nameLen == 0) {
                                errorReason = T_UE_MALFORMED_N;
                            } else {
                                resolvedCp = StringUtils.getCodePoint(new String(bytes, nameStart, nameLen, StandardCharsets.US_ASCII));
                                if (resolvedCp < 0) {
                                    errorReason = T_UE_UNKNOWN_NAME;
                                }
                            }
                            if (errorReason != null) {
                                ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, encodingName, currentSrcObj,
                                                backslashPos, p, errorReason);
                                TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                                p = res.newPos;
                                if (res.srcObjChanged) {
                                    Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                                    if (releaseBuffer) {
                                        PyBufferRelease.getUncached().execute(null, currentBuffer);
                                    }
                                    currentBuffer = newBuf;
                                    releaseBuffer = true;
                                    currentSrcObj = res.newSrcObj;
                                    bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                                    len = bufferLib.getBufferLength(currentBuffer);
                                    bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                                }
                                continue;
                            }
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, resolvedCp, 1, true);
                            continue;
                        }
                        case 'x':
                        case 'u':
                        case 'U':
                            break;
                        default:
                            if (invalidEscape != null && invalidEscape[0] == -1) {
                                invalidEscape[0] = esc;
                                invalidEscape[1] = 0;
                            }
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, '\\', 1, true);
                            TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, esc, 1, true);
                            continue;
                    }
                    if (p == backslashPos) {
                        break;
                    }
                }

                // Hex escape: 'x' (2), 'u' (4), 'U' (8)
                int digits = esc == 'x' ? 2 : (esc == 'u' ? 4 : 8);
                long value = 0;
                int found = 0;
                while (found < digits && p < len) {
                    int d = digitValue(bytes[p]);
                    if (d >= 16) {
                        break;
                    }
                    value = (value << 4) | d;
                    found++;
                    p++;
                }
                if (found < digits) {
                    if (p >= len && !finalData) {
                        p = backslashPos;
                        break;
                    }
                    TruffleString reason = digits == 2 ? T_UE_TRUNCATED_X : (digits == 4 ? T_UE_TRUNCATED_U4 : T_UE_TRUNCATED_U8);
                    ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, encodingName, currentSrcObj,
                                    backslashPos, p, reason);
                    TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                    p = res.newPos;
                    if (res.srcObjChanged) {
                        Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                        if (releaseBuffer) {
                            PyBufferRelease.getUncached().execute(null, currentBuffer);
                        }
                        currentBuffer = newBuf;
                        releaseBuffer = true;
                        currentSrcObj = res.newSrcObj;
                        bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                        len = bufferLib.getBufferLength(currentBuffer);
                        bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                    }
                    continue;
                }
                if (value > 0x10FFFFL) {
                    TruffleString reason = rawMode ? T_RUE_OUT_OF_RANGE : T_UE_ILLEGAL_UNICODE;
                    ErrorHandlers.DecodingErrorHandlerResult res = CallDecodingErrorHandlerNodeGen.getUncached().execute(null, node, handlerCache, errors, encodingName, currentSrcObj,
                                    backslashPos, p, reason);
                    TruffleStringBuilder.AppendStringNode.getUncached().execute(out, res.str);
                    p = res.newPos;
                    if (res.srcObjChanged) {
                        Object newBuf = PyObjectGetBuffer.getUncached().executeReadonly(null, res.newSrcObj);
                        if (releaseBuffer) {
                            PyBufferRelease.getUncached().execute(null, currentBuffer);
                        }
                        currentBuffer = newBuf;
                        releaseBuffer = true;
                        currentSrcObj = res.newSrcObj;
                        bufferLib = PythonBufferAccessLibrary.getFactory().getUncached(currentBuffer);
                        len = bufferLib.getBufferLength(currentBuffer);
                        bytes = bufferLib.getInternalOrCopiedByteArray(currentBuffer);
                    }
                    continue;
                }
                TruffleStringBuilder.AppendCodePointNode.getUncached().execute(out, (int) value, 1, true);
            }

            TruffleString decoded = TruffleStringBuilder.ToStringNode.getUncached().execute(out, false);
            return new Object[]{decoded, finalData ? originalLen : p};
        } finally {
            if (releaseBuffer) {
                PyBufferRelease.getUncached().execute(null, currentBuffer);
            }
        }
    }

    @Builtin(name = "raw_unicode_escape_encode", minNumOfPositionalArgs = 1, parameterNames = {"str", "errors"})
    @GenerateNodeFactory
    abstract static class RawUnicodeEscapeEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isString(obj)")
        static Object encode(Object obj, Object errors,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached CastToTruffleStringNode castStrNode,
                        @Cached CastToTruffleStringNode castErrorsNode,
                        @Cached PRaiseNode raiseNode) {
            checkErrorsOrDefault(inliningTarget, errors, castErrorsNode, raiseNode);
            TruffleString input = castStrNode.execute(inliningTarget, obj);
            Object[] items = encodeRawUnicodeEscape(input);
            return PFactory.createTuple(language, new Object[]{PFactory.createBytes(language, (byte[]) items[0]), items[1]});
        }

        @Fallback
        static Object fallback(Object obj, @SuppressWarnings("unused") Object errors,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.CANT_CONVERT_TO_STR_IMPLICITLY, obj);
        }

        @TruffleBoundary
        private static Object[] encodeRawUnicodeEscape(TruffleString input) {
            int len = input.codePointLengthUncached(TS_ENCODING);
            if (len == 0) {
                return new Object[]{PythonUtils.EMPTY_BYTE_ARRAY, 0};
            }
            ByteArrayBuffer out = new ByteArrayBuffer(len);
            byte[] tmp = new byte[10];
            for (int i = 0; i < len; i++) {
                int cp = input.codePointAtIndexUncached(i, TS_ENCODING);
                if (cp <= 0xFF) {
                    out.append(cp);
                } else {
                    int n = BytesUtils.unicodeNonAsciiEscape(cp, 0, tmp, true);
                    for (int j = 0; j < n; j++) {
                        out.append(tmp[j]);
                    }
                }
            }
            return new Object[]{out.getByteArray(), len};
        }
    }

    @Builtin(name = "raw_unicode_escape_decode", minNumOfPositionalArgs = 1, parameterNames = {"data", "errors", "final"})
    @GenerateNodeFactory
    abstract static class RawUnicodeEscapeDecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object decode(VirtualFrame frame, Object obj, Object errorsObj, Object ffinal,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyUnicodeCheckNode unicodeCheckNode,
                        @Cached CodecsEncodeToJavaBytesNode encodeUtf8Node,
                        @Cached CastToTruffleStringNode castErrorsNode,
                        @Cached PyObjectIsTrueNode isTrueNode,
                        @Cached PyObjectGetBuffer getBuffer,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached PyBufferRelease releaseBuffer,
                        @Cached PRaiseNode raiseNode) {
            TruffleString errors = checkErrorsOrDefault(inliningTarget, errorsObj, castErrorsNode, raiseNode);
            boolean finalData = ffinal == PNone.NO_VALUE || isTrueNode.execute(frame, ffinal);
            Object targetObj = unicodeCheckNode.execute(inliningTarget, obj)
                            ? PFactory.createBytes(language, encodeUtf8Node.execute(frame, obj, T_UTF8, T_STRICT))
                            : obj;
            Object buffer = getBuffer.executeReadonly(frame, targetObj);
            try {
                Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
                try {
                    Object[] items = decodeUnicodeEscapeCommon(inliningTarget, targetObj, buffer, errors, finalData, true, null);
                    return PFactory.createTuple(language, items);
                } finally {
                    BoundaryCallContext.exit(frame, boundaryCallData, savedState);
                }
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }
    }

    @Builtin(name = "unicode_escape_encode", minNumOfPositionalArgs = 1, parameterNames = {"str", "errors"})
    @GenerateNodeFactory
    public abstract static class UnicodeEscapeEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isString(obj)")
        static Object encode(Object obj, Object errors,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached CastToTruffleStringNode castStrNode,
                        @Cached CastToTruffleStringNode castErrorsNode,
                        @Cached PRaiseNode raiseNode) {
            checkErrorsOrDefault(inliningTarget, errors, castErrorsNode, raiseNode);
            TruffleString input = castStrNode.execute(inliningTarget, obj);
            Object[] items = encodeUnicodeEscape(input);
            return PFactory.createTuple(language, new Object[]{PFactory.createBytes(language, (byte[]) items[0]), items[1]});
        }

        @Fallback
        static Object fallback(Object obj, @SuppressWarnings("unused") Object errors,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.CANT_CONVERT_TO_STR_IMPLICITLY, obj);
        }

        @TruffleBoundary
        private static Object[] encodeUnicodeEscape(TruffleString input) {
            int len = input.codePointLengthUncached(TS_ENCODING);
            if (len == 0) {
                return new Object[]{PythonUtils.EMPTY_BYTE_ARRAY, 0};
            }
            ByteArrayBuffer out = new ByteArrayBuffer(len);
            byte[] tmp = new byte[10];
            for (int i = 0; i < len; i++) {
                int cp = input.codePointAtIndexUncached(i, TS_ENCODING);
                int n = BytesUtils.unicodeEscape(cp, 0, tmp);
                for (int j = 0; j < n; j++) {
                    out.append(tmp[j]);
                }
            }
            return new Object[]{out.getByteArray(), len};
        }
    }

    @Builtin(name = "unicode_escape_decode", minNumOfPositionalArgs = 1, parameterNames = {"data", "errors", "final"})
    @GenerateNodeFactory
    abstract static class UnicodeEscapeDecodeNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object decode(VirtualFrame frame, Object obj, Object errorsObj, Object ffinal,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyUnicodeCheckNode unicodeCheckNode,
                        @Cached CodecsEncodeToJavaBytesNode encodeUtf8Node,
                        @Cached CastToTruffleStringNode castErrorsNode,
                        @Cached PyObjectIsTrueNode isTrueNode,
                        @Cached PyObjectGetBuffer getBuffer,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData,
                        @Cached WarnNode warnNode,
                        @Cached PyBufferRelease releaseBuffer,
                        @Cached PRaiseNode raiseNode) {
            TruffleString errors = checkErrorsOrDefault(inliningTarget, errorsObj, castErrorsNode, raiseNode);
            boolean finalData = ffinal == PNone.NO_VALUE || isTrueNode.execute(frame, ffinal);
            Object targetObj = unicodeCheckNode.execute(inliningTarget, obj)
                            ? PFactory.createBytes(language, encodeUtf8Node.execute(frame, obj, T_UTF8, T_STRICT))
                            : obj;
            Object buffer = getBuffer.executeReadonly(frame, targetObj);
            int[] invalidEscape = new int[]{-1, 0};
            Object[] items;
            try {
                Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
                try {
                    items = decodeUnicodeEscapeCommon(inliningTarget, targetObj, buffer, errors, finalData, false, invalidEscape);
                } finally {
                    BoundaryCallContext.exit(frame, boundaryCallData, savedState);
                }
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
            if (invalidEscape[0] != -1) {
                emitInvalidEscapeWarning(frame, warnNode, invalidEscape[0], invalidEscape[1] != 0);
            }
            return PFactory.createTuple(language, items);
        }
    }

    @Builtin(name = "latin_1_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class Latin1EscapeEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsEncodeNode encode) {
            return encode.execute(frame, obj, T_LATIN_1, errors);
        }
    }

    @Builtin(name = "latin_1_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class Latin1EscapeDecodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_LATIN_1, errors, true);
        }
    }

    @Builtin(name = "ascii_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class AsciiEscapeEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsEncodeNode encode) {
            return encode.execute(frame, obj, T_ASCII, errors);
        }
    }

    @Builtin(name = "ascii_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"})
    @GenerateNodeFactory
    abstract static class AsciiDecodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object decode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsDecodeNode decode) {
            return decode.execute(frame, obj, T_ASCII, errors, true);
        }
    }

    @Builtin(name = "charmap_encode", minNumOfPositionalArgs = 1, parameterNames = {"str", "errors", "mapping"})
    @ArgumentClinic(name = "str", conversion = ArgumentClinic.ClinicConversion.TString)
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @GenerateNodeFactory
    abstract static class CharmapEncodeNode extends PythonTernaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.CharmapEncodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        Object doIt(VirtualFrame frame, TruffleString str, TruffleString errors, Object mapping,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached TruffleString.CodePointLengthNode codePointLengthNode,
                        @Cached PyUnicodeEncodeCharmapNode encodeCharmapNode) {
            int len = codePointLengthNode.execute(str, TS_ENCODING);
            PBytes result = PFactory.createBytes(language, encodeCharmapNode.execute(frame, inliningTarget, str, errors, mapping));
            return PFactory.createTuple(language, new Object[]{result, len});
        }
    }

    @Builtin(name = "charmap_decode", minNumOfPositionalArgs = 1, parameterNames = {"data", "errors", "mapping"})
    @ArgumentClinic(name = "errors", conversion = ArgumentClinic.ClinicConversion.TString, defaultValue = "T_STRICT", useDefaultForNone = true)
    @GenerateNodeFactory
    abstract static class CharmapDecodeNode extends PythonTernaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.CharmapDecodeNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        Object doIt(VirtualFrame frame, Object data, TruffleString errors, Object mapping,
                        @Bind Node inliningTarget,
                        @Bind PythonContext context,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                        @Cached PyUnicodeDecodeCharmapNode pyUnicodeDecodeCharmapNode,
                        @Cached PyBufferRelease releaseBuffer) {
            Object dataBuffer = getBuffer.executeReadonly(frame, data);
            int len;
            try {
                len = bufferLib.getBufferLength(dataBuffer);
            } finally {
                releaseBuffer.execute(frame, dataBuffer);
            }
            TruffleString result = len == 0 ? T_EMPTY_STRING : pyUnicodeDecodeCharmapNode.execute(frame, data, errors, mapping);
            return PFactory.createTuple(context.getLanguage(inliningTarget), new Object[]{result, len});
        }
    }

    @Builtin(name = "readbuffer_encode", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    abstract static class ReadbufferEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        static Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyUnicodeCheckNode unicodeCheckNode,
                        @Cached PyUnicodeCheckNode errorsCheckNode,
                        @Cached CodecsEncodeToJavaBytesNode encodeUtf8Node,
                        @Cached PyObjectGetBuffer getBuffer,
                        @CachedLibrary(limit = "3") PythonBufferAccessLibrary bufferLib,
                        @Cached PyBufferRelease releaseBuffer,
                        @Cached PRaiseNode raiseNode) {
            if (errors != PNone.NO_VALUE && errors != PNone.NONE && !errorsCheckNode.execute(inliningTarget, errors)) {
                throw raiseNode.raise(inliningTarget, TypeError, T_READBUFFER_ARG2_ERR, errors);
            }
            byte[] resultBytes;
            if (unicodeCheckNode.execute(inliningTarget, obj)) {
                resultBytes = encodeUtf8Node.execute(frame, obj, T_UTF8, T_STRICT);
            } else {
                Object buffer = getBuffer.executeReadonly(frame, obj);
                try {
                    resultBytes = bufferLib.getCopiedByteArray(buffer);
                } finally {
                    releaseBuffer.execute(frame, buffer);
                }
            }
            return PFactory.createTuple(language, new Object[]{PFactory.createBytes(language, resultBytes), resultBytes.length});
        }
    }

    @Builtin(name = "mbcs_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"}, os = PythonOS.PLATFORM_WIN32)
    @GenerateNodeFactory
    abstract static class MBCSEncodeNode extends PythonBinaryBuiltinNode {
        @Specialization
        Object encode(VirtualFrame frame, Object obj, Object errors,
                        @Cached CodecsEncodeNode encode,
                        @Cached WarnNode warnNode) {
            Object res = encode.execute(frame, obj, T_CP437, errors);
            warnNode.execute(frame, null, RuntimeWarning, toTruffleStringUncached("mbcs_encode assumes cp437"), 1);
            return res;
        }
    }

    @Builtin(name = "mbcs_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "ffinal"}, os = PythonOS.PLATFORM_WIN32)
    @GenerateNodeFactory
    abstract static class MBCSDecodeNode extends PythonTernaryBuiltinNode {
        @SuppressWarnings("unused")
        @Specialization
        Object decode(VirtualFrame frame, Object obj, Object errors, Object ffinal,
                        @Cached CodecsDecodeNode decode,
                        @Cached WarnNode warnNode) {
            Object res = decode.execute(frame, obj, T_CP437, errors, ffinal);
            warnNode.execute(frame, null, RuntimeWarning, toTruffleStringUncached("mbcs_decode assumes cp437"), 1);
            return res;
        }
    }

    @Builtin(name = "oem_encode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors"}, os = PythonOS.PLATFORM_WIN32)
    @GenerateNodeFactory
    abstract static class OEMEncodeNode extends PythonBinaryBuiltinNode {
        @SuppressWarnings("unused")
        @Specialization
        @TruffleBoundary
        Object encode(Object obj, Object errors) {
            throw PRaiseNode.raiseStatic(this, NotImplementedError, toTruffleStringUncached("oem_encode"));
        }
    }

    @Builtin(name = "oem_decode", minNumOfPositionalArgs = 1, parameterNames = {"obj", "errors", "ffinal"}, os = PythonOS.PLATFORM_WIN32)
    @GenerateNodeFactory
    abstract static class OEMDecodeNode extends PythonTernaryBuiltinNode {
        @SuppressWarnings("unused")
        @Specialization
        static Object decode(Object obj, Object errors, Object ffinal,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, NotImplementedError, toTruffleStringUncached("oem_decode"));
        }
    }

    @Builtin(name = "code_page_encode", minNumOfPositionalArgs = 1, parameterNames = {"code_page", "string", "errors"}, os = PythonOS.PLATFORM_WIN32)
    @GenerateNodeFactory
    abstract static class CodePageEncodeNode extends PythonTernaryBuiltinNode {
        @SuppressWarnings("unused")
        @Specialization
        static Object encode(Object code_page, Object string, Object errors,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, NotImplementedError, toTruffleStringUncached("code_page_encode"));
        }
    }

    @Builtin(name = "code_page_decode", minNumOfPositionalArgs = 1, parameterNames = {"code_page", "string", "errors", "ffinal"}, os = PythonOS.PLATFORM_WIN32)
    @GenerateNodeFactory
    abstract static class CodePageDecodeNode extends PythonQuaternaryBuiltinNode {
        @SuppressWarnings("unused")
        @Specialization
        static Object decode(Object code_page, Object obj, Object errors, Object ffinal,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, NotImplementedError, toTruffleStringUncached("code_page_decode"));
        }
    }

    @Builtin(name = "charmap_build", minNumOfPositionalArgs = 1, parameterNames = {"map"})
    @ArgumentClinic(name = "map", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    abstract static class CharmapBuildNode extends PythonUnaryClinicBuiltinNode {

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return CodecsModuleBuiltinsClinicProviders.CharmapBuildNodeClinicProviderGen.INSTANCE;
        }

        @Specialization
        Object doIt(VirtualFrame frame, TruffleString map,
                        @Bind Node inliningTarget,
                        @Cached PyUnicodeBuildEncodingMapNode buildEncodingMapNode) {
            return buildEncodingMapNode.execute(frame, inliningTarget, map);
        }
    }

    static class TruffleDecoder {
        private final CharsetDecoder decoder;
        private ByteBuffer inputBuffer;
        private CharBuffer outputBuffer;
        private final TruffleStringBuilderUTF32 resultBuilder;
        private CoderResult coderResult;
        private boolean flushed;

        @TruffleBoundary
        public TruffleDecoder(Charset charset, byte[] input, int inputLen, CodingErrorAction errorAction) {
            this.inputBuffer = ByteBuffer.wrap(input, 0, inputLen);
            this.decoder = charset.newDecoder().onMalformedInput(errorAction).onUnmappableCharacter(errorAction);
            this.outputBuffer = CharBuffer.allocate(Math.max(16, (int) (inputLen * decoder.averageCharsPerByte())));
            this.resultBuilder = TruffleStringBuilder.createUTF32();
        }

        private void flushOutputCharsToBuilder() {
            if (outputBuffer.position() > 0) {
                outputBuffer.flip();
                TruffleString chunk = toTruffleStringUncached(outputBuffer.toString());
                TruffleStringBuilder.AppendStringNode.getUncached().execute(resultBuilder, chunk);
                outputBuffer.clear();
            }
        }

        @TruffleBoundary
        public boolean decodingStep(boolean finalData) {
            while (true) {
                coderResult = decoder.decode(inputBuffer, outputBuffer, finalData);
                if (finalData && coderResult.isUnderflow()) {
                    flushed = true;
                    coderResult = decoder.flush(outputBuffer);
                }

                if (coderResult.isUnderflow()) {
                    flushOutputCharsToBuilder();
                    return true;
                }

                if (coderResult.isOverflow()) {
                    grow();
                } else if (coderResult.isError()) {
                    flushOutputCharsToBuilder();
                    return false;
                }
            }
        }

        private void grow() {
            int newCapacity = 2 * outputBuffer.capacity() + 1;
            // Overflow check - (2 * Integer.MAX_VALUE + 1 == -1) => overflown result cannot be
            // positive
            if (newCapacity < 0) {
                throw new OutOfMemoryError();
            }
            CharBuffer newBuffer = CharBuffer.allocate(newCapacity);
            outputBuffer.flip();
            newBuffer.put(outputBuffer);
            outputBuffer = newBuffer;
        }

        @TruffleBoundary
        public TruffleString getErrorReason() {
            if (coderResult.isMalformed()) {
                return ErrorMessages.MALFORMED_INPUT;
            } else if (coderResult.isUnmappable()) {
                return ErrorMessages.UNMAPPABLE_CHARACTER;
            } else {
                throw new IllegalArgumentException("Unicode error constructed from non-error result");
            }
        }

        @TruffleBoundary
        public TruffleString getString() {
            flushOutputCharsToBuilder();
            return TruffleStringBuilder.ToStringNode.getUncached().execute(resultBuilder, false);
        }

        @TruffleBoundary
        public int getInputPosition() {
            return inputBuffer.position();
        }

        @TruffleBoundary
        public int getErrorLength() {
            return coderResult.length();
        }

        @TruffleBoundary
        public void setNewInput(byte[] bytes, int offset, int length, int newPosition) {
            inputBuffer = ByteBuffer.wrap(bytes, offset, length);
            inputBuffer.position(newPosition);
            decoder.reset();
            flushed = false;
        }

        public void replace(int skipInput, char[] chars) {
            replace(skipInput, chars, 0, chars.length);
        }

        @TruffleBoundary
        public void setInputPosition(int position) {
            inputBuffer.position(position);
            if (flushed) {
                decoder.reset();
                flushed = false;
            }
        }

        @TruffleBoundary
        public void replace(TruffleString str) {
            flushOutputCharsToBuilder();
            TruffleStringBuilder.AppendStringNode.getUncached().execute(resultBuilder, str);
        }

        @TruffleBoundary
        public void replace(String str) {
            replace(toTruffleStringUncached(str));
        }

        @TruffleBoundary
        public void replace(int skipInput, char[] chars, int offset, int length) {
            replace(toTruffleStringUncached(new String(chars, offset, length)));
            inputBuffer.position(inputBuffer.position() + skipInput);
        }

    }
}
