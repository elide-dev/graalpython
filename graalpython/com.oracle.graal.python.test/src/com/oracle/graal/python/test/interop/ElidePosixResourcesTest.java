/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.test.interop;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.io.File;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.PolyglotException;
import org.junit.Test;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.UnsupportedSpecializationException;

public class ElidePosixResourcesTest {
    private static Context.Builder builder() {
        return Context.newBuilder("python").allowAllAccess(true);
    }

    @Test
    public void hostResourcesArePerContext() {
        assumeFalse(File.separatorChar == '\\');
        TestElidePosixSupport other = new TestElidePosixSupport() {
            @Override
            @TruffleBoundary
            public int getPageSize() {
                return 16384;
            }

            @Override
            @TruffleBoundary
            public ResourceLimit getrlimit(int resource) throws PosixException {
                if (resource < 0) {
                    throw new PosixErrnoException(22, strerror(22));
                }
                if (resource == 0) {
                    throw new PosixErrnoException(13, strerror(13));
                }
                return new ResourceLimit(resource, Long.MAX_VALUE);
            }
        };
        try (Engine engine = Engine.create();
                        Context a = ElidePosixSupport.createContext(builder().engine(engine), new TestElidePosixSupport());
                        Context b = ElidePosixSupport.createContext(builder().engine(engine), other)) {
            a.eval("python", """
                            import resource, mmap
                            assert resource.getpagesize() == mmap.PAGESIZE == mmap.ALLOCATIONGRANULARITY == 8192
                            assert resource.getrlimit(resource.RLIMIT_NOFILE) == (23, 42)
                            """);
            b.eval("python", """
                            import resource, mmap
                            assert resource.getpagesize() == mmap.PAGESIZE == mmap.ALLOCATIONGRANULARITY == 16384
                            assert resource.getrlimit(resource.RLIMIT_STACK) == (resource.RLIMIT_STACK, resource.RLIM_INFINITY)
                            try:
                                resource.getrlimit(-1)
                            except ValueError:
                                pass
                            else:
                                raise AssertionError('invalid resource accepted')
                            try:
                                resource.getrlimit(resource.RLIMIT_CPU)
                            except PermissionError as e:
                                assert e.errno == 13
                            else:
                                raise AssertionError('host denial bypassed')
                            """);
            assertEquals(8192, a.eval("python", "mmap.PAGESIZE").asInt());
        }
    }

    @Test
    public void unexpectedBuiltinFailuresRunPythonHandlers() {
        assumeFalse(File.separatorChar == '\\');
        TestElidePosixSupport host = new TestElidePosixSupport() {
            @Override
            @TruffleBoundary
            public ResourceLimit getrlimit(int resource) {
                switch (resource) {
                    case 0 -> throw new UnsupportedSpecializationException(null, null, resource);
                    case 1 -> throw new NullPointerException();
                    case 2 -> throw new ClassCastException();
                    case 3 -> throw new IndexOutOfBoundsException();
                    default -> throw new IllegalStateException("unexpected host failure");
                }
            }
        };
        try (Context context = ElidePosixSupport.createContext(builder(), host)) {
            context.eval("python", """
                            import resource
                            events = []
                            for index in range(4):
                                try:
                                    resource.getrlimit(index)
                                except SystemError as exc:
                                    assert exc.__traceback__ is not None
                                    events.append(index)
                                finally:
                                    events.append('finally')
                            assert events == [0, 'finally', 1, 'finally', 2, 'finally', 3, 'finally'], events
                            """);
            PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval("python", """
                            try:
                                resource.getrlimit(4)
                            except BaseException:
                                pass
                            """));
            assertTrue(failure.isInternalError());
        }
    }

    @Test
    public void defaultResourcesRemainUnchanged() {
        assumeFalse(File.separatorChar == '\\');
        try (Context context = builder().build()) {
            context.eval("python", """
                            import mmap, resource
                            assert resource.getpagesize() == mmap.PAGESIZE == mmap.ALLOCATIONGRANULARITY == 4096
                            assert resource.getrlimit(resource.RLIMIT_NOFILE) == (resource.RLIM_INFINITY,) * 2
                            """);
        }
    }
}
