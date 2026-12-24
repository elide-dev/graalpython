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

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.BinasciiError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.MemoryError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;
import static com.oracle.graal.python.nodes.PGuards.isAscii;
import static com.oracle.graal.python.nodes.PGuards.isString;
import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;
import static com.oracle.graal.python.util.PythonUtils.crc32;
import static com.oracle.graal.python.util.PythonUtils.crcHqx;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.ClinicConverterFactory;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.buffer.PythonBufferAccessLibrary;
import com.oracle.graal.python.builtins.objects.bytes.PBytes;
import com.oracle.graal.python.builtins.objects.str.PString;
import com.oracle.graal.python.lib.PyBufferRelease;
import com.oracle.graal.python.lib.PyObjectCheckBuffer;
import com.oracle.graal.python.lib.PyObjectGetBuffer;
import com.oracle.graal.python.lib.PyObjectSizeNode;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonQuaternaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentCastNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.util.CastToTruffleStringNode;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.runtime.sequence.storage.ByteSequenceStorage;
import com.oracle.graal.python.util.ByteArrayBuilder;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.library.CachedLibrary;
import com.oracle.truffle.api.library.ExportLibrary;
import com.oracle.truffle.api.library.ExportMessage;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.strings.TruffleString.CodeRange;

@CoreFunctions(defineModule = "binascii")
public final class BinasciiModuleBuiltins extends PythonBuiltins {

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return BinasciiModuleBuiltinsFactory.getFactories();
    }

    abstract static class AsciiBufferConverter extends ArgumentCastNode {
        @Specialization(guards = "checkBufferNode.execute(value)", limit = "1")
        static Object doObject(VirtualFrame frame, Object value,
                        @Cached PyObjectCheckBuffer checkBufferNode,
                        @Cached PyObjectGetBuffer getBuffer) {
            return getBuffer.executeReadonly(frame, value);
        }

        @ExportLibrary(PythonBufferAccessLibrary.class)
        static final class AsciiStringBuffer {
            private final TruffleString str;

            AsciiStringBuffer(TruffleString str) {
                assert str.getCodeRangeUncached(TS_ENCODING) == CodeRange.ASCII;
                this.str = str;
            }

            @ExportMessage
            @SuppressWarnings("static-method")
            boolean isBuffer() {
                return true;
            }

            @ExportMessage
            int getBufferLength(
                            @Cached TruffleString.CodePointLengthNode codePointLengthNode) {
                return codePointLengthNode.execute(str, TS_ENCODING);
            }

            @ExportMessage
            byte readByte(int byteOffset,
                            @Cached TruffleString.CodePointAtIndexUTF32Node codePointAtIndexNode) {
                int ch = codePointAtIndexNode.execute(str, byteOffset);
                assert 0 <= ch && ch < 128;    // guaranteed because str is ASCII
                return (byte) ch;
            }
        }

        @Specialization(guards = "isAscii(value, getCodeRangeNode)")
        static Object asciiString(TruffleString value,
                        @Shared("getCodeRange") @Cached @SuppressWarnings("unused") TruffleString.GetCodeRangeNode getCodeRangeNode) {
            return new AsciiStringBuffer(value);
        }

        @Specialization(guards = "!isAscii(value, getCodeRangeNode)")
        static Object nonAsciiString(@SuppressWarnings("unused") TruffleString value,
                        @Bind Node inliningTarget,
                        @Shared("getCodeRange") @Cached @SuppressWarnings("unused") TruffleString.GetCodeRangeNode getCodeRangeNode) {
            throw PRaiseNode.raiseStatic(inliningTarget, ValueError, ErrorMessages.STRING_ARG_SHOULD_CONTAIN_ONLY_ASCII);
        }

        @Specialization
        static Object string(PString value,
                        @Bind Node inliningTarget,
                        @Cached CastToTruffleStringNode cast,
                        @Shared("getCodeRange") @Cached @SuppressWarnings("unused") TruffleString.GetCodeRangeNode getCodeRangeNode,
                        @Cached InlinedConditionProfile asciiProfile) {
            TruffleString ts = cast.execute(inliningTarget, value);
            if (asciiProfile.profile(inliningTarget, isAscii(ts, getCodeRangeNode))) {
                return asciiString(ts, getCodeRangeNode);
            } else {
                return nonAsciiString(ts, inliningTarget, getCodeRangeNode);
            }
        }

        @Fallback
        static Object error(@SuppressWarnings("unused") Object value,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.ARG_SHOULD_BE_BYTES_BUFFER_OR_ASCII_NOT_P, value);
        }

        @ClinicConverterFactory
        @NeverDefault
        public static AsciiBufferConverter create() {
            return BinasciiModuleBuiltinsFactory.AsciiBufferConverterNodeGen.create();
        }
    }

    @Builtin(name = "a2b_base64", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"data"}, keywordOnlyNames = {"strict_mode"})
    @ArgumentClinic(name = "data", conversionClass = AsciiBufferConverter.class)
    @ArgumentClinic(name = "strict_mode", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false")
    @GenerateNodeFactory
    abstract static class A2bBase64Node extends PythonBinaryClinicBuiltinNode {
        @Specialization(limit = "3")
        PBytes doConvert(VirtualFrame frame, Object buffer, boolean strictMode,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Bind PythonLanguage language,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                ByteSequenceStorage storage = b64decode(bufferLib.getInternalOrCopiedByteArray(buffer), bufferLib.getBufferLength(buffer), strictMode);
                return PFactory.createBytes(language, storage);
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        private static int base64Value(byte ch) {
            if (ch >= 'A' && ch <= 'Z') {
                return ch - 'A';
            } else if (ch >= 'a' && ch <= 'z') {
                return ch - 'a' + 26;
            } else if (ch >= '0' && ch <= '9') {
                return ch - '0' + 52;
            } else if (ch == '+') {
                return 62;
            } else if (ch == '/') {
                return 63;
            }
            return -1;
        }

        @TruffleBoundary
        private ByteSequenceStorage b64decode(byte[] data, int dataLen, boolean strictMode) {
            // The JDK decoders stop at padding. Python checks the rest of the input, even
            // continuing the same group across misplaced padding in non-strict mode.
            byte[] output = new byte[dataLen - dataLen / 4];
            int written = 0;
            int chars = 0;
            int padding = 0;
            int bits = 0;
            int pending = 0;
            for (int i = 0; i < dataLen; i++) {
                int position = chars % 4;
                if (data[i] == '=') {
                    padding++;
                    if (strictMode) {
                        if (position == 1) {
                            // The incomplete group takes precedence over padding errors.
                            break;
                        }
                        if (position == 0 || padding > 4 - position) {
                            throw PRaiseNode.raiseStatic(this, BinasciiError, i == 0 ? ErrorMessages.LEADING_PADDING_NOT_ALLOWED : ErrorMessages.EXCESS_PADDING_NOT_ALLOWED);
                        }
                    }
                    continue;
                }
                int value = base64Value(data[i]);
                if (value < 0) {
                    if (strictMode) {
                        throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.ONLY_BASE64_DATA_IS_ALLOWED);
                    }
                    continue;
                }
                if (strictMode && padding > 0) {
                    throw PRaiseNode.raiseStatic(this, BinasciiError, position + padding == 4 ? ErrorMessages.EXCESS_DATA_AFTER_PADDING : ErrorMessages.DISCONTINUOUS_PADDING_NOT_ALLOWED);
                }
                padding = 0;
                chars++;
                pending = (pending << 6) | value;
                bits += 6;
                if (bits >= 8) {
                    bits -= 8;
                    output[written++] = (byte) (pending >>> bits);
                }
            }
            int remainder = chars % 4;
            if (remainder == 1) {
                throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.INVALID_BASE64_ENCODED_STRING, chars);
            }
            if (remainder != 0 && padding < 4 - remainder) {
                throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.INCORRECT_PADDING);
            }
            return new ByteSequenceStorage(output, written);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.A2bBase64NodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "a2b_uu", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"data"})
    @ArgumentClinic(name = "data", conversionClass = AsciiBufferConverter.class)
    @GenerateNodeFactory
    abstract static class A2bUuNode extends PythonUnaryClinicBuiltinNode {
        @Specialization(limit = "3")
        PBytes decode(VirtualFrame frame, Object buffer,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Bind PythonLanguage language,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                return PFactory.createBytes(language, decodeLine(bufferLib.getInternalOrCopiedByteArray(buffer), bufferLib.getBufferLength(buffer)));
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @TruffleBoundary
        private byte[] decodeLine(byte[] data, int length) {
            if (length == 0) {
                throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.MISSING_LENGTH_BYTE);
            }
            // The length is a six-bit value even for a non-ASCII first byte.
            byte[] output = new byte[(data[0] - ' ') & 63];
            int i = 1;
            int bits = 0;
            int pending = 0;
            for (int written = 0; written < output.length; written++) {
                while (bits < 8) {
                    // Missing sextets and line endings contribute zero bits.
                    int ch = i < length ? data[i++] : ' ';
                    if (ch == '\n' || ch == '\r') {
                        ch = ' ';
                    } else if (ch < ' ' || ch > '`') {
                        throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.ILLEGAL_CHAR);
                    }
                    pending = (pending << 6) | ((ch - ' ') & 63);
                    bits += 6;
                }
                bits -= 8;
                output[written] = (byte) (pending >>> bits);
            }
            for (; i < length; i++) {
                byte ch = data[i];
                if (ch != ' ' && ch != '`' && ch != '\n' && ch != '\r') {
                    throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.TRAILING_GARBAGE);
                }
            }
            return output;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.A2bUuNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "b2a_uu", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"data"}, keywordOnlyNames = {"backtick"})
    @ArgumentClinic(name = "data", conversion = ArgumentClinic.ClinicConversion.ReadableBuffer)
    @ArgumentClinic(name = "backtick", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false")
    @GenerateNodeFactory
    abstract static class B2aUuNode extends PythonBinaryClinicBuiltinNode {
        @Specialization(limit = "3")
        PBytes encode(VirtualFrame frame, Object buffer, boolean backtick,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Bind PythonLanguage language,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                int length = bufferLib.getBufferLength(buffer);
                if (length > 45) {
                    throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.AT_MOST_45_BYTES_AT_ONCE);
                }
                return PFactory.createBytes(language, encodeLine(bufferLib.getInternalOrCopiedByteArray(buffer), length, backtick));
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @TruffleBoundary
        private static byte[] encodeLine(byte[] data, int length, boolean backtick) {
            byte[] output = new byte[2 + (length + 2) / 3 * 4];
            output[0] = encodeValue(length, backtick);
            int written = 1;
            for (int i = 0; i < length; i += 3) {
                int group = (data[i] & 0xff) << 16;
                if (i + 1 < length) {
                    group |= (data[i + 1] & 0xff) << 8;
                }
                if (i + 2 < length) {
                    group |= data[i + 2] & 0xff;
                }
                for (int shift = 18; shift >= 0; shift -= 6) {
                    output[written++] = encodeValue((group >>> shift) & 63, backtick);
                }
            }
            output[written] = '\n';
            return output;
        }

        private static byte encodeValue(int value, boolean backtick) {
            return (byte) (backtick && value == 0 ? '`' : ' ' + value);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.B2aUuNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "a2b_qp", minNumOfPositionalArgs = 1, parameterNames = {"data", "header"})
    @ArgumentClinic(name = "data", conversionClass = AsciiBufferConverter.class)
    @ArgumentClinic(name = "header", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false")
    @GenerateNodeFactory
    abstract static class A2bQpNode extends PythonBinaryClinicBuiltinNode {
        @Specialization(limit = "3")
        static PBytes decode(VirtualFrame frame, Object buffer, boolean header,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Bind PythonLanguage language,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                return PFactory.createBytes(language, decodeQuotedPrintable(bufferLib.getInternalOrCopiedByteArray(buffer), bufferLib.getBufferLength(buffer), header));
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @TruffleBoundary
        private static ByteSequenceStorage decodeQuotedPrintable(byte[] data, int length, boolean header) {
            byte[] output = new byte[length];
            int written = 0;
            for (int i = 0; i < length; i++) {
                byte ch = data[i];
                if (ch == '=') {
                    if (i + 1 == length) {
                        break;
                    }
                    byte next = data[i + 1];
                    if (next == '\n' || next == '\r') {
                        // A soft line break starting with CR discards the rest of that line.
                        while (i < length && data[i] != '\n') {
                            i++;
                        }
                        continue;
                    } else if (next == '=') {
                        i++;
                    } else if (i + 2 < length) {
                        int high = Character.digit(next, 16);
                        int low = Character.digit(data[i + 2], 16);
                        if (high >= 0 && low >= 0) {
                            ch = (byte) (high * 16 + low);
                            i += 2;
                        }
                    }
                } else if (header && ch == '_') {
                    ch = ' ';
                }
                output[written++] = ch;
            }
            return new ByteSequenceStorage(output, written);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.A2bQpNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "b2a_qp", minNumOfPositionalArgs = 1, parameterNames = {"data", "quotetabs", "istext", "header"})
    @ArgumentClinic(name = "data", conversion = ArgumentClinic.ClinicConversion.ReadableBuffer)
    @ArgumentClinic(name = "quotetabs", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false")
    @ArgumentClinic(name = "istext", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "true")
    @ArgumentClinic(name = "header", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false")
    @GenerateNodeFactory
    abstract static class B2aQpNode extends PythonQuaternaryClinicBuiltinNode {
        private static final int LINE_LIMIT = 76;
        private static final String HEX = "0123456789ABCDEF";

        @Specialization(limit = "3")
        static PBytes encode(VirtualFrame frame, Object buffer, boolean quoteTabs, boolean isText, boolean header,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Bind PythonLanguage language,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                byte[] data = bufferLib.getInternalOrCopiedByteArray(buffer);
                return PFactory.createBytes(language, encodeQuotedPrintable(data, bufferLib.getBufferLength(buffer), quoteTabs, isText, header));
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        private static boolean useCRLF(byte[] data, int length) {
            for (int i = 0; i < length; i++) {
                if (data[i] == '\n') {
                    return i > 0 && data[i - 1] == '\r';
                }
            }
            return false;
        }

        private static void newline(ByteArrayBuilder output, boolean crlf) {
            if (crlf) {
                output.add((byte) '\r');
            }
            output.add((byte) '\n');
        }

        private static void quote(ByteArrayBuilder output, int ch) {
            output.add((byte) '=');
            output.add((byte) HEX.charAt(ch >>> 4));
            output.add((byte) HEX.charAt(ch & 15));
        }

        @TruffleBoundary
        private static byte[] encodeQuotedPrintable(byte[] data, int length, boolean quoteTabs, boolean isText, boolean header) {
            ByteArrayBuilder output = new ByteArrayBuilder(length);
            // Both normal and soft line breaks follow the first newline in the input.
            boolean crlf = useCRLF(data, length);
            int column = 0;
            for (int i = 0; i < length; i++) {
                int ch = data[i] & 0xff;
                int next = i + 1 < length ? data[i + 1] & 0xff : -1;
                if (isText && (ch == '\n' || ch == '\r' && next == '\n')) {
                    newline(output, crlf);
                    if (ch == '\r') {
                        i++;
                    }
                    column = 0;
                    continue;
                }
                boolean space = ch == ' ' || ch == '\t';
                boolean singleDot = ch == '.' && column == 0 && (next <= 0 || next == '\r' || next == '\n');
                boolean encode;
                if (space) {
                    encode = quoteTabs || next < 0;
                } else {
                    boolean control = ch < 32 && (!isText || ch != '\r');
                    encode = control || ch > 126 || ch == '=' || header && ch == '_' || singleDot;
                }
                // Reserve the last column for a soft break, except for a final literal.
                if (encode ? column + 3 >= LINE_LIMIT : column + 1 >= LINE_LIMIT && next >= 0 && next != '\n') {
                    output.add((byte) '=');
                    newline(output, crlf);
                    column = 0;
                }
                if (encode) {
                    quote(output, ch);
                    column += 3;
                } else {
                    // Escape whitespace immediately before a text line break after wrapping.
                    boolean beforeNewline = next == '\n' || next == '\r' && i + 2 < length && data[i + 2] == '\n';
                    if (header && ch == ' ') {
                        output.add((byte) '_');
                    } else if (space && isText && beforeNewline) {
                        quote(output, ch);
                    } else {
                        output.add((byte) ch);
                    }
                    column++;
                }
            }
            return output.toArray();
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.B2aQpNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "a2b_hex", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"data"})
    @ArgumentClinic(name = "data", conversionClass = AsciiBufferConverter.class)
    @GenerateNodeFactory
    abstract static class A2bHexNode extends PythonUnaryClinicBuiltinNode {
        @Specialization(limit = "3")
        PBytes a2b(VirtualFrame frame, Object buffer,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Bind PythonLanguage language,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                byte[] bytes = a2b(bufferLib.getInternalOrCopiedByteArray(buffer), bufferLib.getBufferLength(buffer));
                return PFactory.createBytes(language, bytes);
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @TruffleBoundary
        private byte[] a2b(byte[] bytes, int length) {
            if (length % 2 != 0) {
                throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.ODD_LENGTH_STRING);
            }
            byte[] output = new byte[length / 2];
            for (int i = 0; i < length / 2; i++) {
                output[i] = (byte) (digitValue((char) bytes[i * 2]) * 16 + digitValue((char) bytes[i * 2 + 1]));
            }
            return output;
        }

        private int digitValue(char b) {
            if (b >= '0' && b <= '9') {
                return b - '0';
            } else if (b >= 'a' && b <= 'f') {
                return b - 'a' + 10;
            } else if (b >= 'A' && b <= 'F') {
                return b - 'A' + 10;
            } else {
                throw PRaiseNode.raiseStatic(this, BinasciiError, ErrorMessages.NON_HEX_DIGIT_FOUND);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.A2bHexNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "b2a_base64", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"data"}, keywordOnlyNames = {"newline"})
    @ArgumentClinic(name = "data", conversion = ArgumentClinic.ClinicConversion.ReadableBuffer)
    @ArgumentClinic(name = "newline", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "true", useDefaultForNone = true)
    @GenerateNodeFactory
    abstract static class B2aBase64Node extends PythonClinicBuiltinNode {
        @TruffleBoundary
        private PBytes b2a(byte[] data, int lenght, boolean newline, PythonLanguage language) {
            ByteBuffer encoded;
            try {
                encoded = Base64.getEncoder().encode(ByteBuffer.wrap(data, 0, lenght));
            } catch (IllegalArgumentException e) {
                throw PRaiseNode.raiseStatic(this, BinasciiError, e);
            }
            if (newline) {
                byte[] encodedWithNL = Arrays.copyOf(encoded.array(), encoded.limit() + 1);
                encodedWithNL[encodedWithNL.length - 1] = '\n';
                return PFactory.createBytes(language, encodedWithNL);
            }
            return PFactory.createBytes(language, encoded.array(), encoded.limit());
        }

        @Specialization(limit = "3")
        PBytes b2aBuffer(VirtualFrame frame, Object buffer, boolean newline,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Bind PythonLanguage language,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                return b2a(bufferLib.getInternalOrCopiedByteArray(buffer), bufferLib.getBufferLength(buffer), newline, language);
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.B2aBase64NodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "b2a_hex", minNumOfPositionalArgs = 1, parameterNames = {"data", "sep", "bytes_per_sep"})
    @ArgumentClinic(name = "data", conversion = ArgumentClinic.ClinicConversion.ReadableBuffer)
    @ArgumentClinic(name = "bytes_per_sep", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "1")
    @GenerateNodeFactory
    abstract static class B2aHexNode extends PythonTernaryClinicBuiltinNode {

        @CompilationFinal(dimensions = 1) private static final byte[] HEX_DIGITS = {'0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'};

        @Specialization(limit = "3")
        static PBytes b2a(VirtualFrame frame, Object buffer, Object sep, int bytesPerSep,
                        @Bind Node inliningTarget,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Bind PythonLanguage language,
                        @Cached PyObjectSizeNode sizeNode,
                        @Cached CastToTruffleStringNode toStringNode,
                        @Cached TruffleString.CodePointAtIndexUTF32Node codePointNode,
                        @CachedLibrary(limit = "2") PythonBufferAccessLibrary sepLib,
                        @Cached PRaiseNode raiseNode,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                byte separator = 0;
                int group = 0;
                int length = bufferLib.getBufferLength(buffer);
                if (sep != PNone.NO_VALUE) {
                    if (sizeNode.execute(frame, inliningTarget, sep) != 1) {
                        throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.SEP_MUST_BE_LENGTH_1);
                    }
                    if (sep instanceof PBytes) {
                        separator = sepLib.readByte(sep, 0);
                    } else if (isString(sep)) {
                        int ch = codePointNode.execute(toStringNode.execute(inliningTarget, sep), 0);
                        // The binary APIs accept a single Latin-1 byte, unlike bytes.hex().
                        if (ch > 0xff) {
                            throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.SEP_MUST_BE_ASCII);
                        }
                        separator = (byte) ch;
                    } else {
                        throw raiseNode.raise(inliningTarget, TypeError, ErrorMessages.SEP_MUST_BE_STR_OR_BYTES);
                    }
                    if (bytesPerSep > -length && bytesPerSep < length) {
                        group = bytesPerSep;
                    }
                }
                int count = group == 0 ? 0 : (length - 1) / Math.abs(group);
                if (length > (Integer.MAX_VALUE - count) / 2) {
                    throw raiseNode.raise(inliningTarget, MemoryError);
                }
                return b2a(bufferLib.getInternalOrCopiedByteArray(buffer), length, separator, group, count, language);
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @TruffleBoundary
        private static PBytes b2a(byte[] bytes, int length, byte separator, int group, int count, PythonLanguage language) {
            byte[] output = new byte[length * 2 + count];
            // Positive widths count from the right, negative widths from the left.
            int nextSeparator = group < 0 ? -group : length - count * group;
            int written = 0;
            for (int i = 0; i < length; i++) {
                if (i == nextSeparator) {
                    output[written++] = separator;
                    nextSeparator += Math.abs(group);
                }
                int v = bytes[i] & 0xff;
                output[written++] = HEX_DIGITS[v >> 4];
                output[written++] = HEX_DIGITS[v & 0xf];
            }
            return PFactory.createBytes(language, output);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.B2aHexNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "crc32", minNumOfPositionalArgs = 1, parameterNames = {"data", "crc"})
    @ArgumentClinic(name = "data", conversion = ArgumentClinic.ClinicConversion.ReadableBuffer)
    @ArgumentClinic(name = "crc", conversion = ArgumentClinic.ClinicConversion.Long, defaultValue = "0")
    @GenerateNodeFactory
    abstract static class Crc32Node extends PythonBinaryClinicBuiltinNode {

        @Specialization(limit = "3")
        static long b2a(VirtualFrame frame, Object buffer, long crc,
                        @Bind Node inliningTarget,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                return crc32(inliningTarget, (int) crc, bufferLib.getInternalOrCopiedByteArray(buffer), 0, bufferLib.getBufferLength(buffer));
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.Crc32NodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "crc_hqx", minNumOfPositionalArgs = 2, parameterNames = {"data", "crc"})
    @ArgumentClinic(name = "data", conversion = ArgumentClinic.ClinicConversion.ReadableBuffer)
    @ArgumentClinic(name = "crc", conversion = ArgumentClinic.ClinicConversion.Long)
    @GenerateNodeFactory
    abstract static class CrcHqxNode extends PythonBinaryClinicBuiltinNode {

        @Specialization(limit = "3")
        static long b2a(VirtualFrame frame, Object buffer, long crc,
                        @Bind Node inliningTarget,
                        @CachedLibrary("buffer") PythonBufferAccessLibrary bufferLib,
                        @Cached PyBufferRelease releaseBuffer) {
            try {
                return crcHqx(inliningTarget, (int) crc, bufferLib.getInternalOrCopiedByteArray(buffer), 0, bufferLib.getBufferLength(buffer));
            } finally {
                releaseBuffer.execute(frame, buffer);
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.CrcHqxNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "hexlify", minNumOfPositionalArgs = 1, parameterNames = {"data", "sep", "bytes_per_sep"})
    @ArgumentClinic(name = "data", conversion = ArgumentClinic.ClinicConversion.ReadableBuffer)
    @ArgumentClinic(name = "bytes_per_sep", conversion = ArgumentClinic.ClinicConversion.Int, defaultValue = "1")
    @GenerateNodeFactory
    abstract static class HexlifyNode extends B2aHexNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.HexlifyNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "unhexlify", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 1, parameterNames = {"data"})
    @ArgumentClinic(name = "data", conversionClass = AsciiBufferConverter.class)
    @GenerateNodeFactory
    abstract static class UnhexlifyNode extends A2bHexNode {
        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return BinasciiModuleBuiltinsClinicProviders.UnhexlifyNodeClinicProviderGen.INSTANCE;
        }
    }
}
