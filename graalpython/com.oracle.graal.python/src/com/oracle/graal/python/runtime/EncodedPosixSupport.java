/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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
// skip GIL
package com.oracle.graal.python.runtime;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

/**
 * Filesystem and string representations shared by the native and embedder backends. Paths retain
 * the filesystem-encoded bytes, including non-UTF-8 names on POSIX, or UTF-16LE on Windows.
 * The arrays are borrowed, have no trailing terminator and must not be modified or retained after
 * the operation. Use the same factories for results such as getcwd and readlinkat.
 */
public abstract class EncodedPosixSupport extends PosixSupport {
    EncodedPosixSupport() {
    }

    /** The three strings use the filesystem encoding. */
    public static class EncodedPwdResult extends PwdResult {
        public final Buffer name;
        public final Buffer dir;
        public final Buffer shell;

        public EncodedPwdResult(Buffer name, long uid, long gid, Buffer dir, Buffer shell) {
            super(uid, gid);
            this.name = name;
            this.dir = dir;
            this.shell = shell;
        }
    }

    // ------------------
    // Raw representations used by PosixSupportNodes. These methods deliberately do not create or
    // decode TruffleStrings.

    @TruffleBoundary
    public final Object createRawPath(byte[] data, boolean wide) {
        return wide ? checkWidePath(data) : checkNarrowPath(data);
    }

    @Override
    @TruffleBoundary
    public final Object createCStringFromBytes(byte[] bytes) {
        return checkCString(bytes);
    }

    public final Object createRawWideString(byte[] data) {
        return checkWideString(data);
    }

    public final byte[] getRawPathData(Object path) {
        return ((NativePath) path).data;
    }

    public final boolean isWidePath(Object path) {
        return ((NativePath) path) instanceof WidePath;
    }

    public final byte[] getRawStringData(Object string) {
        if (string instanceof NativePath path) {
            return path.data;
        }
        return string instanceof WideString wide ? wide.data : ((Buffer) string).data;
    }

    public final boolean isWideString(Object string) {
        return string instanceof WideString || string instanceof WidePath;
    }

    public final int getRawStringLength(Object string) {
        return string instanceof Buffer buffer ? (int) buffer.length : getRawStringData(string).length;
    }

    private static Buffer checkCString(byte[] path) {
        for (byte b : path) {
            if (b == 0) {
                return null;
            }
        }
        // TODO we keep a byte[] provided by the caller, who can potentially change it, making our
        // check for embedded nulls pointless. Maybe we should copy it and while on it, might as
        // well add the terminating null character, avoiding the copy we do later in pathToCString.
        return Buffer.wrap(path);
    }

    private static NarrowPath checkNarrowPath(byte[] path) {
        for (byte b : path) {
            if (b == 0) {
                return null;
            }
        }
        return new NarrowPath(path);
    }

    private static WidePath checkWidePath(byte[] path) {
        if ((path.length & 1) != 0) {
            return null;
        }
        for (int i = 0; i < path.length; i += 2) {
            if (path[i] == 0 && path[i + 1] == 0) {
                return null;
            }
        }
        return new WidePath(path);
    }

    private static WideString checkWideString(byte[] string) {
        if ((string.length & 1) != 0) {
            return null;
        }
        for (int i = 0; i < string.length; i += 2) {
            if (string[i] == 0 && string[i + 1] == 0) {
                return null;
            }
        }
        return new WideString(string);
    }

    // ------------------
    // Objects/handles/pointers

    abstract static class NativePath {
        final byte[] data;

        NativePath(byte[] data) {
            this.data = data;
        }
    }

    static final class NarrowPath extends NativePath {
        NarrowPath(byte[] data) {
            super(data);
        }
    }

    static final class WidePath extends NativePath {
        WidePath(byte[] data) {
            super(data);
        }
    }

    static final class WideString {
        final byte[] data;

        WideString(byte[] data) {
            this.data = data;
        }
    }
}
