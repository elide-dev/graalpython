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
import org.graalvm.polyglot.GuestClock;
import org.graalvm.polyglot.PolyglotException;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.graal.python.test.interop.TestElidePosixSupport;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.TruffleLanguage.Env;

/**
 * Run in a fresh JVM with -Dpolyglot.image-build-time.PreinitializeContexts=python and
 * -Dpolyglot.python.PosixModuleBackend=elide. Exercise both values of -Dpython.PreInitializeBuiltins
 * and both the default and "restricted" modes. Bind the host callbacks only during restoration.
 * For "fallback", preinitialize python,test-elide-late instead. For "fallback-js", preinitialize
 * python,js with -Dpolyglot.js.polyglot-builtin=false and include GraalJS on the class path.
 * Pass "fail" after either fallback mode to reject the replacement during setEnv.
 */
public final class PreinitializedElidePosix {
    private static final String LATE = "test-elide-late";
    private static final String REBIND_FAILURE = "Cannot bind replacement host";

    // Truffle visits language roots alphabetically, visiting dependencies before their root.
    // A test root after Python that depends on JS reproduces the ordering of a TypeScript host.
    @TruffleLanguage.Registration(id = LATE, name = "Late patch refusal", dependentLanguages = "js")
    public static final class LateLanguage extends TruffleLanguage<Object> {
        @Override
        protected Object createContext(Env env) {
            return new Object();
        }

        @Override
        protected boolean patchContext(Object context, Env newEnv) {
            return false;
        }
    }

    private PreinitializedElidePosix() {
    }

    public static void main(String[] args) {
        String mode = args.length == 0 ? "default" : args[0];
        boolean restricted = mode.equals("restricted");
        boolean js = mode.equals("fallback-js");
        boolean fallback = js || mode.equals("fallback");
        boolean failReplacement = fallback && args.length == 2 && args[1].equals("fail");
        class Host extends TestElidePosixSupport {
            int bindings;
            int attachments;
            int subscriptions;
            int activeSignal;
            int closures;
            SignalSink sink;

            Host() {
                super(901);
            }

            @Override
            public void setEnv(Env env) {
                if (env.isPreInitialization() || closures != 0 || sink != null) {
                    throw new AssertionError("Unexpected host binding during preinitialization, after close or with a stale sink");
                }
                bindings++;
                if (failReplacement && bindings == 2) {
                    throw new IllegalStateException(REBIND_FAILURE);
                }
            }

            @Override
            @TruffleBoundary
            public void attachSignals(SignalSink attached) {
                if (sink != null || closures != 0) {
                    throw new AssertionError("Overlapping or closed signal registrations");
                }
                sink = attached;
                attachments++;
            }

            @Override
            @TruffleBoundary
            public void handlerChanged(SignalSink source, int signum, boolean handled) {
                if (source != sink || activeSignal != (handled ? 0 : signum)) {
                    throw new AssertionError("Unbalanced signal notifications");
                }
                activeSignal = handled ? signum : 0;
                if (handled) {
                    subscriptions++;
                }
            }

            @Override
            @TruffleBoundary
            public void detachSignals(SignalSink detached) {
                if (sink != detached || activeSignal != 0 || subscriptions != attachments || detached.deliver(2) != SignalDelivery.CLOSED) {
                    throw new AssertionError("Wrong or still active signal registration");
                }
                sink = null;
            }

            @Override
            @TruffleBoundary
            public void contextClosed() {
                if (sink != null) {
                    throw new AssertionError("Host closed with an active signal registration");
                }
                closures++;
            }

            @Override
            public boolean acceptsAccess(Access access) {
                return restricted ? !access.nativeAccess() && !access.fileIO() && !access.socketIO() && !access.createProcess() : super.acceptsAccess(access);
            }

            @Override
            @TruffleBoundary
            public Capabilities getCapabilities() {
                return restricted ? Capabilities.EMULATED : Capabilities.NATIVE;
            }
        }
        Host host = new Host();
        GuestClock clock = new GuestClock() {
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
        Context.Builder builder = fallback ? Context.newBuilder("python", js ? "js" : LATE) : Context.newBuilder("python").option("engine.RequirePreinitializedContext", "true");
        builder.allowExperimentalOptions(true).allowAllAccess(!restricted);
        builder.option("python.AllowSignalHandlers", "true").option("python.InstallSignalHandlers", "true");
        builder.guestClock(clock).randomSeedSupplier(() -> 42L);
        if (js) {
            builder.option("js.polyglot-builtin", "true");
        }
        try (Context context = ElidePosixSupport.createContext(builder, host)) {
            if (failReplacement) {
                throw new AssertionError("Replacement initialization should have failed");
            }
            if (host.bindings != (fallback ? 2 : 1) || host.attachments != host.bindings || host.closures != 0) {
                throw new AssertionError("Unexpected host lifecycle: bindings=" + host.bindings + ", attachments=" + host.attachments + ", closures=" + host.closures);
            }
            if (host.sink == null || host.sink.deliver(-1) != ElidePosixSupport.SignalDelivery.INVALID) {
                throw new AssertionError("Missing live signal registration");
            }
            if (js && !context.eval("js", "typeof Polyglot === 'object'").asBoolean()) {
                throw new AssertionError("Replacement did not honor js.polyglot-builtin");
            }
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
        } catch (PolyglotException e) {
            if (!failReplacement || !e.getMessage().contains(REBIND_FAILURE) || host.bindings != 2 || host.attachments != 1) {
                throw e;
            }
        }
        if (host.sink != null || host.closures != 1) {
            throw new AssertionError("Expected detached signals and one host close, observed " + host.closures + " closes");
        }
    }
}
