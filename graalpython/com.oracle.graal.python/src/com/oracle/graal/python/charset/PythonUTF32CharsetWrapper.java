/*
 * Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.charset;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;

import com.oracle.graal.python.util.PythonUtils;

public class PythonUTF32CharsetWrapper extends Charset {
    private final ByteOrder byteOrder;
    private final boolean skipBom;
    private final Charset delegate;

    public PythonUTF32CharsetWrapper(Charset delegate, ByteOrder byteOrder) {
        this(delegate, byteOrder, false);
    }

    public PythonUTF32CharsetWrapper(Charset delegate, ByteOrder byteOrder, boolean skipBom) {
        super("x-python-UTF32" + (byteOrder == ByteOrder.BIG_ENDIAN ? "BE" : "LE") + (skipBom ? "-BOM" : ""), PythonUtils.EMPTY_STRING_ARRAY);
        this.byteOrder = byteOrder;
        this.skipBom = skipBom;
        this.delegate = delegate;
    }

    @Override
    public boolean contains(Charset cs) {
        return delegate.contains(cs);
    }

    @Override
    public CharsetDecoder newDecoder() {
        return new DecoderWrapper(this, byteOrder, skipBom);
    }

    @Override
    public CharsetEncoder newEncoder() {
        return delegate.newEncoder();
    }

    private static final class DecoderWrapper extends CharsetDecoder {
        private final ByteOrder defaultByteOrder;
        private final boolean skipBom;
        private ByteOrder currentByteOrder;
        private boolean bomChecked;

        private DecoderWrapper(Charset charset, ByteOrder byteOrder, boolean skipBom) {
            super(charset, 0.25f, 1.0f);
            this.defaultByteOrder = byteOrder;
            this.skipBom = skipBom;
            this.currentByteOrder = byteOrder;
            this.bomChecked = !skipBom;
        }

        private static int readUnit(ByteBuffer in, int pos, ByteOrder order) {
            int b0 = in.get(pos) & 0xFF;
            int b1 = in.get(pos + 1) & 0xFF;
            int b2 = in.get(pos + 2) & 0xFF;
            int b3 = in.get(pos + 3) & 0xFF;
            return order == ByteOrder.LITTLE_ENDIAN
                            ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24))
                            : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
        }

        @Override
        protected CoderResult decodeLoop(ByteBuffer in, CharBuffer out) {
            while (in.remaining() >= 4) {
                int pos = in.position();
                if (!bomChecked) {
                    int b0 = in.get(pos) & 0xFF;
                    int b1 = in.get(pos + 1) & 0xFF;
                    int b2 = in.get(pos + 2) & 0xFF;
                    int b3 = in.get(pos + 3) & 0xFF;
                    bomChecked = true;
                    if (b0 == 0x00 && b1 == 0x00 && b2 == 0xFE && b3 == 0xFF) {
                        currentByteOrder = ByteOrder.BIG_ENDIAN;
                        in.position(pos + 4);
                        continue;
                    } else if (b0 == 0xFF && b1 == 0xFE && b2 == 0x00 && b3 == 0x00) {
                        currentByteOrder = ByteOrder.LITTLE_ENDIAN;
                        in.position(pos + 4);
                        continue;
                    }
                }
                int cp = readUnit(in, pos, currentByteOrder);
                if (cp < 0 || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
                    return CoderResult.malformedForLength(4);
                }
                if (cp <= 0xFFFF) {
                    if (!out.hasRemaining()) {
                        return CoderResult.OVERFLOW;
                    }
                    in.position(pos + 4);
                    out.put((char) cp);
                } else {
                    if (out.remaining() < 2) {
                        return CoderResult.OVERFLOW;
                    }
                    in.position(pos + 4);
                    out.put(Character.highSurrogate(cp));
                    out.put(Character.lowSurrogate(cp));
                }
            }
            return CoderResult.UNDERFLOW;
        }

        @Override
        protected void implReset() {
            currentByteOrder = defaultByteOrder;
            bomChecked = !skipBom;
        }
    }
}
