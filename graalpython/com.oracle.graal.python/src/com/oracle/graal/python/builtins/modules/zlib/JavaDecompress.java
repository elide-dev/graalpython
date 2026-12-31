/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.builtins.modules.zlib;

import static com.oracle.graal.python.builtins.modules.zlib.ZLibModuleBuiltins.EMPTY_BYTE_ARRAY;
import static com.oracle.graal.python.builtins.modules.zlib.ZLibModuleBuiltins.MAX_WBITS;
import static com.oracle.graal.python.builtins.modules.zlib.ZlibNodes.Z_DATA_ERROR;
import static com.oracle.graal.python.builtins.modules.zlib.ZlibNodes.Z_STREAM_ERROR;
import static com.oracle.graal.python.nodes.ErrorMessages.ERROR_D_S_S;
import static com.oracle.graal.python.nodes.ErrorMessages.WHILE_SETTING_ZDICT;
import static com.oracle.graal.python.runtime.exception.PythonErrorType.ZLibError;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.builtins.objects.bytes.BytesNodes;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.object.Shape;

public class JavaDecompress extends JavaZlibCompObject {

    // Consume optional fields once, even when a long filename or comment arrives byte by byte.
    // Only the fixed fields and the length of the extra field need buffering.
    private static final class GZIPHeader {
        private static final int FHCRC = 2;
        private static final int FEXTRA = 4;
        private static final int FNAME = 8;
        private static final int FCOMMENT = 16;

        private final byte[] fixed = new byte[12];
        private int count;
        private int flags;
        private int extraRemaining;
        private int crcLowByte = -1;

        // Return the payload offset in this chunk, or -1 if we need more input.
        int consume(byte[] data, int length, CRC32 crc, Node node) {
            int offset = 0;
            if (count < 10) {
                while (offset < length && count < 10) {
                    fixed[count++] = data[offset++];
                }
                if ((count >= 2 && (fixed[0] != 0x1f || (fixed[1] & 0xff) != 0x8b)) ||
                                (count >= 4 && (fixed[2] != 8 || (fixed[3] & 0xe0) != 0))) {
                    throw PRaiseNode.raiseStatic(node, ZLibError, ErrorMessages.WHILE_PREPARING_TO_S_DATA, "decompress");
                }
                if (count < 10) {
                    return -1;
                }
                flags = fixed[3];
                if ((flags & FHCRC) != 0) {
                    crc.update(fixed, 0, 10);
                }
            }
            if ((flags & FEXTRA) != 0) {
                while (offset < length && count < 12) {
                    fixed[count++] = data[offset++];
                }
                if (count < 12) {
                    return -1;
                }
                extraRemaining = (fixed[10] & 0xff) | ((fixed[11] & 0xff) << 8);
                flags &= ~FEXTRA;
                if ((flags & FHCRC) != 0) {
                    crc.update(fixed, 10, 2);
                }
            }
            int start = offset;
            int skipped = Math.min(length - offset, extraRemaining);
            offset += skipped;
            extraRemaining -= skipped;
            while (offset < length && (flags & (FNAME | FCOMMENT)) != 0) {
                if (data[offset++] == 0) {
                    flags &= (flags & FNAME) != 0 ? ~FNAME : ~FCOMMENT;
                }
            }
            if ((flags & FHCRC) != 0) {
                crc.update(data, start, offset - start);
            }
            if (extraRemaining > 0 || (flags & (FNAME | FCOMMENT)) != 0) {
                return -1;
            }
            if ((flags & FHCRC) != 0) {
                if (crcLowByte < 0 && offset < length) {
                    crcLowByte = data[offset++] & 0xff;
                }
                if (offset == length) {
                    return -1;
                }
                int expected = crcLowByte | ((data[offset++] & 0xff) << 8);
                if (((int) crc.getValue() & 0xffff) != expected) {
                    throw PRaiseNode.raiseStatic(node, ZLibError, ERROR_D_S_S, Z_DATA_ERROR,
                                    "while decompressing data", "header crc mismatch");
                }
                // The stream uses the same CRC32 for the uncompressed payload.
                crc.reset();
            }
            return offset;
        }
    }

    private static class DecompressStream {

        Inflater inflater;
        boolean gzip;
        int inputOffset;
        final byte[] gzipTrailer;
        final CRC32 gzipCrc;
        int gzipTrailerLength;
        int gzipUnusedLength;
        boolean gzipTrailerComplete;

        private GZIPHeader header;

        DecompressStream(Inflater inflater, boolean gzip) {
            this.inflater = inflater;
            this.gzip = gzip;
            this.inputOffset = 0;
            this.gzipTrailer = inflater == null ? new byte[8] : null;
            this.gzipCrc = inflater == null ? new CRC32() : null;
            this.gzipTrailerLength = 0;
            this.gzipUnusedLength = 0;
            this.gzipTrailerComplete = inflater != null;
            this.header = inflater == null ? new GZIPHeader() : null;
        }
    }

    static boolean isValidWBits(int wbits) {
        return (wbits >= -MAX_WBITS && wbits <= -8) || wbits == 0 || (wbits >= 8 && wbits <= MAX_WBITS) || isGZIP(wbits) || isAutoDetect(wbits);
    }

    private static boolean isGZIP(int wbits) {
        return wbits == 16 || (wbits >= 24 && wbits <= 16 + MAX_WBITS);
    }

    private static boolean isAutoDetect(int wbits) {
        return wbits == 32 || (wbits >= 40 && wbits <= 32 + MAX_WBITS);
    }

    @TruffleBoundary
    private static DecompressStream createStream(int wbits) {
        if (isGZIP(wbits) || isAutoDetect(wbits)) {
            // Automatic mode defers the choice of inflater until the first input byte.
            return new DecompressStream(null, isGZIP(wbits));
        } else {
            Inflater inf = new Inflater(wbits < 0);
            return new DecompressStream(inf, false);
        }
    }

    private final DecompressStream stream;

    public JavaDecompress(Object cls, Shape instanceShape, int wbits, byte[] zdict) {
        super(cls, instanceShape, wbits, zdict);
        this.stream = createStream(wbits);
    }

    private static boolean prepareWrappedStream(DecompressStream stream, byte[] data, int length, boolean force, Node node) {
        assert !isReady(stream);
        if (length > 0) {
            // A zlib header has compression method 8 in the low nibble, so 0x1f can only
            // start a gzip stream. The header parser validates the full signature.
            if (!stream.gzip && data[0] != 0x1f) {
                stream.inflater = new Inflater();
                stream.inflater.setInput(data, 0, length);
                stream.header = null;
                return true;
            }
            stream.gzip = true;
            int offset = stream.header.consume(data, length, stream.gzipCrc, node);
            if (offset >= 0) {
                stream.header = null;
                stream.inflater = new Inflater(true);
                stream.inputOffset = offset;
                stream.inflater.setInput(data, offset, length - offset);
                return true;
            }
        }
        if (force) {
            throw PRaiseNode.raiseStatic(node, ZLibError, ErrorMessages.ERROR_5_WHILE_DECOMPRESSING);
        }
        return false;
    }

    private static long getLittleEndianUnsignedInt(byte[] data, int offset) {
        return (data[offset] & 0xffL) |
                        ((data[offset + 1] & 0xffL) << 8) |
                        ((data[offset + 2] & 0xffL) << 16) |
                        ((data[offset + 3] & 0xffL) << 24);
    }

    private static void validateGZIPTrailer(DecompressStream stream, Node node) {
        assert stream.gzip;
        long expectedCrc = getLittleEndianUnsignedInt(stream.gzipTrailer, 0);
        long expectedSize = getLittleEndianUnsignedInt(stream.gzipTrailer, 4);
        if (stream.gzipCrc.getValue() != expectedCrc) {
            throw PRaiseNode.raiseStatic(node, ZLibError, ERROR_D_S_S, Z_DATA_ERROR,
                            "while decompressing data", "incorrect data check");
        }
        if ((stream.inflater.getBytesWritten() & 0xffffffffL) != expectedSize) {
            throw PRaiseNode.raiseStatic(node, ZLibError, ERROR_D_S_S, Z_DATA_ERROR,
                            "while decompressing data", "incorrect length check");
        }
    }

    private static boolean consumeGZIPTrailer(DecompressStream stream, byte[] data, int offset, int length, Node node) {
        if (!stream.gzip || (!stream.inflater.finished() && !stream.gzipTrailerComplete)) {
            return false;
        }
        if (stream.gzipTrailerComplete) {
            stream.gzipUnusedLength = length;
            return true;
        }
        int trailerBytes = Math.min(stream.gzipTrailer.length - stream.gzipTrailerLength, length);
        PythonUtils.arraycopy(data, offset, stream.gzipTrailer, stream.gzipTrailerLength, trailerBytes);
        stream.gzipTrailerLength += trailerBytes;
        stream.gzipUnusedLength = 0;
        if (stream.gzipTrailerLength == stream.gzipTrailer.length) {
            validateGZIPTrailer(stream, node);
            stream.gzipTrailerComplete = true;
            stream.gzipUnusedLength = length - trailerBytes;
        }
        return true;
    }

    private static boolean isGZIPStreamFinishing(DecompressStream stream, byte[] data, int length, Node node) {
        if (stream.gzip && (stream.inflater.finished() || stream.gzipTrailerComplete)) {
            consumeGZIPTrailer(stream, data, 0, length, node);
            stream.inputOffset = 0;
            return true;
        }
        return false;
    }

    @TruffleBoundary
    private boolean setInflaterInput(byte[] data, int length, Node node) {
        recordCopyInput(data, length);
        if (!isReady()) {
            return prepareWrappedStream(stream, data, length, false, node);
        } else {
            if (isGZIPStreamFinishing(stream, data, length, node)) {
                return false;
            }
        }
        stream.inputOffset = 0;
        stream.inflater.setInput(data, 0, length);
        return true;
    }

    private static boolean needsReplay(DecompressStream stream, long bytesRead, long bytesWritten, boolean finishInflater) {
        return stream.inflater.getBytesRead() < bytesRead || stream.inflater.getBytesWritten() < bytesWritten ||
                        (finishInflater && !stream.inflater.finished());
    }

    private static void replayInflaterInput(JavaDecompress obj, long bytesRead, long bytesWritten, boolean finishInflater, boolean isRAW)
                    throws DataFormatException {
        byte[] result = new byte[ZLibModuleBuiltins.DEF_BUF_SIZE];
        boolean zdictIsSet = isRAW;
        while (needsReplay(obj.stream, bytesRead, bytesWritten, finishInflater) && !obj.stream.inflater.finished()) {
            long remainingBytes = bytesWritten - obj.stream.inflater.getBytesWritten();
            int len = remainingBytes > 0 ? (int) Math.min(result.length, remainingBytes) : result.length;
            int n = obj.stream.inflater.inflate(result, 0, len);
            if (n == 0) {
                if (!zdictIsSet && obj.stream.inflater.needsDictionary() && obj.getZdict().length > 0) {
                    obj.setDictionary();
                    zdictIsSet = true;
                    continue;
                }
                break;
            }
            updateGZIPCrc(obj.stream, result, n);
        }
    }

    @TruffleBoundary
    protected JavaDecompress copy(Node node) {
        assert canCopy();
        boolean isRAW = wbits < 0;
        JavaDecompress obj = PFactory.createJavaZLibCompObjectDecompress(PythonLanguage.get(node), wbits, zdict);
        if (isRAW) {
            obj.setDictionary();
        }
        obj.setUnconsumedTail(getUnconsumedTail());
        obj.setUnusedData(getUnusedData());
        obj.setEof(isEof());
        if (inputData != null) {
            try {
                if (!obj.setInflaterInput(inputData, inputLen, node)) {
                    return obj;
                }
                replayInflaterInput(obj, stream.inflater.getBytesRead(), stream.inflater.getBytesWritten(), stream.inflater.finished(),
                                isRAW);
                if (stream.gzip && stream.inflater.finished() && obj.stream.inflater.finished()) {
                    int remaining = obj.stream.inflater.getRemaining();
                    int remainingOffset = obj.stream.inputOffset + (inputLen - obj.stream.inputOffset - remaining);
                    consumeGZIPTrailer(obj.stream, inputData, remainingOffset, remaining, node);
                }
            } catch (DataFormatException e) {
                // pass
            }
        }
        return obj;
    }

    private static PException invalidData(Node node, DataFormatException error) {
        String message = error.getMessage();
        return PRaiseNode.raiseStatic(node, ZLibError, ERROR_D_S_S, Z_DATA_ERROR, "while decompressing data", message == null ? ErrorMessages.INVALID_INPUT_DATA : message);
    }

    @TruffleBoundary
    private byte[] createByteArray(byte[] bytes, int length, int maxLength, int bufSize, Node nodeForRaise) {

        if (!setInflaterInput(bytes, length, nodeForRaise)) {
            return EMPTY_BYTE_ARRAY;
        }

        int maxLen = maxLength < 0 ? Integer.MAX_VALUE : maxLength;
        byte[] result = maxLen == 0 ? EMPTY_BYTE_ARRAY : getScratchBuffer(Math.min(maxLen, bufSize));

        ByteArrayOutputStream baos = null;
        int singleChunkLen = 0;
        boolean hasFirstChunk = false;
        boolean zdictIsSet = false;
        // Even with max_length=0, inflate can consume a header or finish an empty member.
        while (!stream.inflater.finished()) {
            int totalSoFar = baos != null ? baos.size() : singleChunkLen;
            int writeOffset = (hasFirstChunk && baos == null) ? singleChunkLen : 0;
            int bytesWritten;
            try {
                int len = Math.min(maxLen - totalSoFar, result.length - writeOffset);
                if (hasFirstChunk && baos == null && len == 0 && totalSoFar < maxLen) {
                    baos = new ByteArrayOutputStream(Math.max(result.length * 2, 256));
                    baos.write(result, 0, singleChunkLen);
                    writeOffset = 0;
                    len = Math.min(maxLen - totalSoFar, result.length);
                }
                bytesWritten = stream.inflater.inflate(result, writeOffset, len);
                if (bytesWritten == 0 && !zdictIsSet && stream.inflater.needsDictionary()) {
                    if (getZdict().length > 0) {
                        try {
                            setDictionary();
                        } catch (IllegalArgumentException e) {
                            throw PRaiseNode.raiseStatic(nodeForRaise, ZLibError, ERROR_D_S_S, Z_DATA_ERROR, WHILE_SETTING_ZDICT, ErrorMessages.INVALID_INPUT_DATA);
                        }
                        zdictIsSet = true;
                        continue;
                    } else {
                        throw PRaiseNode.raiseStatic(nodeForRaise, ZLibError, WHILE_SETTING_ZDICT);
                    }
                }
            } catch (DataFormatException e) {
                throw invalidData(nodeForRaise, e);
            }
            if (bytesWritten > 0) {
                if (stream.gzip) {
                    stream.gzipCrc.update(result, writeOffset, bytesWritten);
                }
                if (baos != null) {
                    baos.write(result, 0, bytesWritten);
                } else {
                    singleChunkLen += bytesWritten;
                    hasFirstChunk = true;
                }
            }
            int newTotal = baos != null ? baos.size() : singleChunkLen;
            // Even with no input, inflate must run to report a previous stream error.
            if (newTotal == maxLen || (bytesWritten == 0 && stream.inflater.needsInput())) {
                break;
            }
        }
        if (stream.gzip && stream.inflater.finished()) {
            int remaining = stream.inflater.getRemaining();
            int remainingOffset = stream.inputOffset + (length - stream.inputOffset - remaining);
            consumeGZIPTrailer(stream, bytes, remainingOffset, remaining, nodeForRaise);
        }
        if (baos != null) {
            return baos.toByteArray();
        }
        return singleChunkLen == 0 ? EMPTY_BYTE_ARRAY : Arrays.copyOf(result, singleChunkLen);
    }

    protected byte[] decompress(VirtualFrame frame, byte[] bytes, int length, int maxLength, int bufSize,
                    Node inliningTarget, BytesNodes.ToBytesNode toBytesNode) {
        byte[] result = createByteArray(bytes, length, maxLength, bufSize, inliningTarget);
        if (!isReady()) {
            return result;
        }
        setEof(isFinished());
        int unusedLen = getRemaining();
        int unconsumedTailLen = getUnconsumedTail().getSequenceStorage().length();
        if (unusedLen == 0) {
            if (unconsumedTailLen > 0) {
                setUnconsumedTail(PFactory.createEmptyBytes(PythonLanguage.get(inliningTarget)));
            }
            return result;
        }
        byte[] unusedDataBytes = isEof() ? toBytesNode.execute(frame, getUnusedData()) : EMPTY_BYTE_ARRAY;
        saveUnconsumedInput(bytes, length, unusedLen, unusedDataBytes, unconsumedTailLen, inliningTarget);
        return result;
    }

    protected static byte[] decompress(byte[] bytes, int length, int wbits, int bufsize, Node node) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if (!isValidWBits(wbits)) {
            throw PRaiseNode.raiseStatic(node, ZLibError, ERROR_D_S_S, Z_STREAM_ERROR, "while preparing to decompress data", ErrorMessages.INCONSISTENT_STREAM_STATE_DETAIL);
        }
        byte[] resultArray = new byte[bufsize];
        DecompressStream stream = createStream(wbits);
        try {
            if (!isReady(stream)) {
                prepareWrappedStream(stream, bytes, length, true, node);
            } else {
                stream.inflater.setInput(bytes, 0, length);
            }
            while (!stream.inflater.finished()) {
                int howmany = stream.inflater.inflate(resultArray);
                if (stream.inflater.needsDictionary()) {
                    throw PRaiseNode.raiseStatic(node, ZLibError, WHILE_SETTING_ZDICT);
                }
                if (howmany == 0 && stream.inflater.needsInput() && !stream.inflater.finished()) {
                    throw PRaiseNode.raiseStatic(node, ZLibError, ErrorMessages.ERROR_5_WHILE_DECOMPRESSING);
                }
                updateGZIPCrc(stream, resultArray, howmany);
                baos.write(resultArray, 0, howmany);
            }
            if (stream.gzip) {
                int remaining = stream.inflater.getRemaining();
                int remainingOffset = stream.inputOffset + (length - stream.inputOffset - remaining);
                consumeGZIPTrailer(stream, bytes, remainingOffset, remaining, node);
                if (!stream.gzipTrailerComplete) {
                    throw PRaiseNode.raiseStatic(node, ZLibError, ErrorMessages.ERROR_5_WHILE_DECOMPRESSING);
                }
            }
        } catch (DataFormatException e) {
            throw invalidData(node, e);
        } finally {
            if (isReady(stream)) {
                stream.inflater.end();
            }
        }

        return baos.toByteArray();
    }

    private void saveUnconsumedInput(byte[] data, int length, int unusedLen,
                    byte[] unusedDataBytes, int unconsumedTailLen, Node inliningTarget) {
        byte[] tail = PythonUtils.arrayCopyOfRange(data, Math.max(0, length - unusedLen), length);
        PythonLanguage language = PythonLanguage.get(inliningTarget);
        if (isEof()) {
            if (unconsumedTailLen > 0) {
                setUnconsumedTail(PFactory.createEmptyBytes(language));
            }
            if (unusedDataBytes.length > 0 && tail.length > 0) {
                byte[] newUnusedData = PythonUtils.arrayCopyOf(unusedDataBytes, unusedDataBytes.length + tail.length);
                PythonUtils.arraycopy(tail, 0, newUnusedData, unusedDataBytes.length, tail.length);
                setUnusedData(PFactory.createBytes(language, newUnusedData));
            } else if (tail.length > 0) {
                setUnusedData(PFactory.createBytes(language, tail));
            }
        } else {
            setUnconsumedTail(PFactory.createBytes(language, tail));
        }
    }

    private static boolean isReady(DecompressStream stream) {
        return stream.inflater != null;
    }

    private static void updateGZIPCrc(DecompressStream stream, byte[] data, int length) {
        if (stream.gzip && length > 0) {
            stream.gzipCrc.update(data, 0, length);
        }
    }

    private boolean isReady() {
        return isReady(stream);
    }

    @TruffleBoundary
    protected void setDictionary() {
        if (isReady() && getZdict().length > 0) {
            stream.inflater.setDictionary(getZdict());
        }
    }

    @TruffleBoundary
    private int getRemaining() {
        if (!isReady()) {
            return 0;
        }
        if (stream.gzip) {
            if (stream.gzipTrailerComplete) {
                return stream.gzipUnusedLength;
            }
            if (stream.inflater.finished()) {
                return 0;
            }
        }
        return stream.inflater.getRemaining();
    }

    @TruffleBoundary
    private boolean isFinished() {
        if (!isReady()) {
            return false;
        }
        return stream.gzip ? stream.gzipTrailerComplete : stream.inflater.finished();
    }
}
