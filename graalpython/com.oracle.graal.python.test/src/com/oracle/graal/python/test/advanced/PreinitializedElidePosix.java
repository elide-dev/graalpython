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
package com.oracle.graal.python.test.advanced;

import org.graalvm.polyglot.Context;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.graal.python.runtime.PythonClock;
import com.oracle.graal.python.test.interop.TestElidePosixSupport;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

/**
 * Run in a fresh JVM with -Dpolyglot.image-build-time.PreinitializeContexts=python and
 * -Dpolyglot.python.PosixModuleBackend=elide. Exercise both values of -Dpython.PreInitializeBuiltins
 * and both the default and "restricted" modes. Bind the host callbacks only during restoration.
 */
public final class PreinitializedElidePosix {
    private PreinitializedElidePosix() {
    }

    public static void main(String[] args) {
        boolean restricted = args.length == 1 && args[0].equals("restricted");
        TestElidePosixSupport host = new TestElidePosixSupport(901) {
            @Override
            public boolean acceptsAccess(Access access) {
                return restricted ? !access.nativeAccess() && !access.fileIO() && !access.socketIO() && !access.createProcess() : super.acceptsAccess(access);
            }

            @Override
            @TruffleBoundary
            public Capabilities getCapabilities() {
                return restricted ? Capabilities.EMULATED : Capabilities.NATIVE;
            }
        };
        PythonClock clock = new PythonClock() {
            @Override
            public long epochNanos() {
                return 1234;
            }

            @Override
            public long monotonicNanos() {
                return 5678;
            }

            @Override
            public void sleepNanos(long nanos) {
                throw new AssertionError("Unexpected sleep");
            }
        };
        Context.Builder builder = Context.newBuilder("python").allowExperimentalOptions(true).option("engine.RequirePreinitializedContext", "true").allowAllAccess(!restricted);
        try (Context context = ElidePosixSupport.createContext(builder, host, b -> clock.createContext(b, () -> 42L))) {
            context.eval("python", """
                            import os, __graalpython__, time, _random
                            assert __graalpython__.posix_module_backend() == 'elide'
                            assert os.getpid() == 901
                            assert time.time_ns() == 1234 and time.perf_counter_ns() == 0
                            assert _random.Random().getstate() == _random.Random(42).getstate()
                            if os.name == 'posix':
                                import mmap, resource, pwd
                                assert mmap.PAGESIZE == resource.getpagesize() == 8192
                                assert resource.getrlimit(resource.RLIMIT_STACK) == (23, 42)
                                assert not hasattr(pwd, 'getpwall')
                                assert pwd.getpwuid(101).pw_name == 'user'
                            """);
            if (!restricted) {
                context.eval("python", "if os.name == 'posix': assert os.geteuid() == 102");
            } else {
                context.eval("python", "assert not hasattr(os, 'geteuid')");
            }
        }
    }
}
