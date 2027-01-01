/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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

import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

import com.oracle.truffle.api.bytecode.serialization.ByteBufferDataInput;
import com.oracle.truffle.api.bytecode.serialization.SerializationUtils;

/**
 * Compact integers in the builder and execution streams of a bytecode DSL code unit. Only the
 * generated DSL operations use this encoding. Embedded Python constants use the underlying streams
 * directly, just like the outer marshal format. Each integer is independent, so reparsing needs no
 * previous decoder state.
 */
final class CompactBytecodeIO {
    private CompactBytecodeIO() {
    }

    static final class Output implements DataOutput {
        final DataOutputStream raw;

        Output(ByteArrayOutputStream bytes) {
            raw = new DataOutputStream(bytes);
        }

        @Override
        public void writeShort(int value) throws IOException {
            writeInt((short) value);
        }

        @Override
        public void writeInt(int value) throws IOException {
            // Zigzag maps small negative sentinels and small positive indices to one byte.
            int bits = (value << 1) ^ (value >> 31);
            while ((bits & ~0x7f) != 0) {
                raw.writeByte(bits | 0x80);
                bits >>>= 7;
            }
            raw.writeByte(bits);
        }

        @Override
        public void write(int value) throws IOException {
            raw.write(value);
        }

        @Override
        public void write(byte[] bytes) throws IOException {
            raw.write(bytes);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            raw.write(bytes, offset, length);
        }

        @Override
        public void writeBoolean(boolean value) throws IOException {
            raw.writeBoolean(value);
        }

        @Override
        public void writeByte(int value) throws IOException {
            raw.writeByte(value);
        }

        @Override
        public void writeChar(int value) throws IOException {
            raw.writeChar(value);
        }

        @Override
        public void writeLong(long value) throws IOException {
            raw.writeLong(value);
        }

        @Override
        public void writeFloat(float value) throws IOException {
            raw.writeFloat(value);
        }

        @Override
        public void writeDouble(double value) throws IOException {
            raw.writeDouble(value);
        }

        @Override
        public void writeBytes(String value) throws IOException {
            raw.writeBytes(value);
        }

        @Override
        public void writeChars(String value) throws IOException {
            raw.writeChars(value);
        }

        @Override
        public void writeUTF(String value) throws IOException {
            raw.writeUTF(value);
        }
    }

    static final class Input implements DataInput {
        final ByteBufferDataInput raw;

        Input(byte[] bytes) {
            raw = SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(bytes));
        }

        Input(byte[] bytes, int offset, int length) {
            raw = SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(bytes, offset, length));
        }

        @Override
        public short readShort() throws IOException {
            int value = readInt();
            if (value != (short) value) {
                throw new IOException("Invalid short in GraalPy bytecode");
            }
            return (short) value;
        }

        @Override
        public int readUnsignedShort() throws IOException {
            return Short.toUnsignedInt(readShort());
        }

        @Override
        public int readInt() throws IOException {
            int bits = raw.readUnsignedByte();
            if (bits >= 0x80) {
                bits &= 0x7f;
                for (int shift = 7;; shift += 7) {
                    int next = raw.readUnsignedByte();
                    // No redundant final zero, excess bits or continuation after the fifth byte.
                    if (next == 0 || (shift == 28 && next > 0x0f)) {
                        throw new IOException("Invalid integer in GraalPy bytecode");
                    }
                    bits |= (next & 0x7f) << shift;
                    if (next < 0x80) {
                        break;
                    }
                }
            }
            return (bits >>> 1) ^ -(bits & 1);
        }

        @Override
        public void readFully(byte[] bytes) throws IOException {
            raw.readFully(bytes);
        }

        @Override
        public void readFully(byte[] bytes, int offset, int length) throws IOException {
            raw.readFully(bytes, offset, length);
        }

        @Override
        public int skipBytes(int count) throws IOException {
            return raw.skipBytes(count);
        }

        @Override
        public boolean readBoolean() throws IOException {
            return raw.readBoolean();
        }

        @Override
        public byte readByte() throws IOException {
            return raw.readByte();
        }

        @Override
        public int readUnsignedByte() throws IOException {
            return raw.readUnsignedByte();
        }

        @Override
        public char readChar() throws IOException {
            return raw.readChar();
        }

        @Override
        public long readLong() throws IOException {
            return raw.readLong();
        }

        @Override
        public float readFloat() throws IOException {
            return raw.readFloat();
        }

        @Override
        public double readDouble() throws IOException {
            return raw.readDouble();
        }

        @Override
        @SuppressWarnings("deprecation")
        public String readLine() throws IOException {
            return raw.readLine();
        }

        @Override
        public String readUTF() throws IOException {
            return raw.readUTF();
        }
    }
}
