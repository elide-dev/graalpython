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
package com.oracle.graal.python.builtins.modules.io;

import static com.oracle.graal.python.builtins.modules.io.BufferedIOUtil.SEEK_CUR;
import static com.oracle.graal.python.builtins.modules.io.IONodes.T_FLUSH;
import static com.oracle.graal.python.builtins.modules.io.IONodes.T_SEEK;
import static com.oracle.graal.python.builtins.modules.io.IONodes.T_WRITE;

import java.lang.ref.WeakReference;
import java.util.Arrays;

import com.oracle.graal.python.lib.PyObjectCallMethodObjArgs;
import com.oracle.graal.python.runtime.PosixSupport.PosixException;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.object.PFactory;

/**
 * Hold the unwritten bytes and the next I/O layer until the wrapper flushes or is collected.
 * A raw FileIO can be reinitialized, and borrowed descriptors can be closed by their owner.
 */
public abstract class PendingWriter extends WeakReference<Object> {
    final PFileIO raw;
    private final int openGeneration;

    private PendingWriter(Object writer, PFileIO raw, PythonContext context) {
        super(writer, context.getPendingWriterQueue());
        this.raw = raw;
        this.openGeneration = raw.getOpenGeneration();
    }

    public final boolean borrows(int fd) {
        return !raw.isCloseFD() && raw.getFD() == fd;
    }

    public final boolean sameFile(long[] stat) {
        return raw.sameFile(stat);
    }

    public final void flush(PythonContext context) {
        if (raw.isClosed() || raw.getOpenGeneration() != openGeneration) {
            return;
        }
        try {
            if (!raw.isCloseFD() && !raw.matchesBorrowedDescriptor(context)) {
                return;
            }
            Object writer = get();
            if (writer != null) {
                PyObjectCallMethodObjArgs.executeUncached(writer, T_FLUSH);
            } else {
                flushCollected(context);
            }
        } catch (PException | PosixException ignored) {
            // Best effort, as on interpreter shutdown. Explicit flushes still report errors.
        }
    }

    abstract void flushCollected(PythonContext context);

    static final class Text extends PendingWriter {
        private final PBuffered buffer;
        private final PendingBytesOutputStream bytes;

        Text(PTextIO writer, PBuffered buffer, PendingBytesOutputStream bytes, PythonContext context) {
            super(writer, writer.getFileIO(), context);
            this.buffer = buffer;
            this.bytes = bytes;
        }

        @Override
        void flushCollected(PythonContext context) {
            PyObjectCallMethodObjArgs.executeUncached(buffer, T_WRITE, PFactory.createBytes(context.getLanguage(), bytes.getBuffer(), bytes.getCount()));
            PyObjectCallMethodObjArgs.executeUncached(buffer, T_FLUSH);
        }
    }

    static final class Binary extends PendingWriter {
        private final PBuffered.BufferState state;

        Binary(PBuffered writer, PBuffered.BufferState state, PythonContext context) {
            super(writer, writer.getFileIORaw(), context);
            this.state = state;
        }

        @Override
        void flushCollected(PythonContext context) {
            int start = state.writePos;
            int end = state.writeEnd;
            if (start >= end) {
                return;
            }
            // Same rewind as BufferedWriterNodes.FlushUnlockedNode, including read-ahead.
            long rewind = (state.rawPos >= 0 ? state.rawPos : state.pos) - start;
            if (rewind != 0) {
                PyObjectCallMethodObjArgs.executeUncached(raw, T_SEEK, -rewind, SEEK_CUR);
            }
            while (start < end) {
                byte[] data = start == 0 ? state.buffer : Arrays.copyOfRange(state.buffer, start, end);
                Object written = PyObjectCallMethodObjArgs.executeUncached(raw, T_WRITE, PFactory.createBytes(context.getLanguage(), data, end - start));
                if (!(written instanceof Number n) || n.intValue() <= 0) {
                    return;
                }
                start += n.intValue();
            }
            // BufferedRandom.flush also restores the logical position after an in-buffer seek.
            if (state.pos != end) {
                PyObjectCallMethodObjArgs.executeUncached(raw, T_SEEK, (long) state.pos - end, SEEK_CUR);
            }
        }
    }
}
