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
package com.oracle.graal.python.test.advanced;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Source;

/**
 * Run each of "isolated", "site" and "held" in a separate process. Use "shared-virtual" and
 * "shared-platform" to stress simultaneous first use on a shared engine. Build the native image with
 * python.PreInitializeBuiltins=true, polyglot.image-build-time.PreinitializeContexts=python and
 * polyglot.python.NoSiteFlag=true.
 */
public final class PreinitializedSysFlags {
    private PreinitializedSysFlags() {
    }

    private static void checkSharedImports(boolean virtual) throws Exception {
        int workers = 16;
        Source source = Source.create("python", """
                        import dataclasses, json, traceback, sys
                        @dataclasses.dataclass
                        class Item:
                            value: int
                        def fail():
                            raise ValueError(Item(42))
                        try:
                            fail()
                        except ValueError as error:
                            assert error.args[0].value == 42
                            assert sys.exception() is error
                            assert traceback.extract_tb(error.__traceback__)[-1].name == "fail"
                        else:
                            raise AssertionError("missing exception")
                        """);
        try (Engine engine = Engine.newBuilder("python").allowExperimentalOptions(true).option("engine.DisableCodeSharing", "false").build();
                        var executor = virtual ? Executors.newVirtualThreadPerTaskExecutor() : Executors.newFixedThreadPool(workers)) {
            CountDownLatch ready = new CountDownLatch(workers);
            var futures = new ArrayList<Future<?>>();
            for (int i = 0; i < workers; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!ready.await(1, TimeUnit.MINUTES)) {
                        throw new AssertionError("workers did not start");
                    }
                    try (Context context = Context.newBuilder("python").engine(engine).allowAllAccess(true).option("python.DontWriteBytecodeFlag", "true").build()) {
                        context.eval(source);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(2, TimeUnit.MINUTES);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if ("shared-virtual".equals(args[0]) || "shared-platform".equals(args[0])) {
            checkSharedImports("shared-virtual".equals(args[0]));
            return;
        }
        boolean isolated = switch (args[0]) {
            case "isolated" -> true;
            case "site", "held" -> false;
            default -> throw new IllegalArgumentException(args[0]);
        };
        boolean held = "held".equals(args[0]);
        String flag = Boolean.toString(isolated);
        try (Context context = Context.newBuilder("python").allowAllAccess(true).allowExperimentalOptions(true) //
                        .option("engine.RequirePreinitializedContext", "true") //
                        .option("python.HoldCollectorActions", Boolean.toString(held)) //
                        .option("python.IsolateFlag", flag) //
                        .option("python.SafePathFlag", flag) //
                        .option("python.NoUserSiteFlag", flag) //
                        .option("python.IgnoreEnvironmentFlag", flag) //
                        .option("python.NoSiteFlag", flag) //
                        .option("python.ForceImportSite", Boolean.toString(!isolated)) //
                        .option("python.Executable", "test-python") //
                        .option("python.VenvlauncherCommand", "test-launcher") //
                        .option("python.WarnOptions", "ignore::UserWarning") //
                        .option("python.DontWriteBytecodeFlag", "true").build()) {
            context.eval("python", """
                            import __graalpython__, os, subprocess, sys
                            assert not __graalpython__.in_preinitialization
                            for name in ('prefix', 'exec_prefix', 'base_prefix', 'base_exec_prefix'):
                                path = getattr(sys, name)
                                assert os.path.isabs(path), (name, path)
                            import gc, time, weakref
                            class Target: pass
                            target = Target()
                            events = []
                            ref = weakref.ref(target, lambda _: events.append('callback'))
                            finalizer = weakref.finalize(target, events.append, 'finalize')
                            del target
                            for _ in range(50):
                                gc.collect()
                                time.sleep(0.02)
                                if len(events) == 2:
                                    break
                            assert ref() is None
                            f = sys.flags
                            opts = subprocess._args_from_interpreter_flags()
                            assert __graalpython__.executable_list == [sys.executable] == ['test-python']
                            assert __graalpython__.venvlauncher_command == 'test-launcher'
                            assert "ignore::UserWarning" in sys.warnoptions and "-Wignore::UserWarning" in opts
                            assert sys.dont_write_bytecode and f.dont_write_bytecode and '-B' in opts
                            """);
            context.eval("python", held ? "assert events == [] and finalizer.alive, events" : "assert sorted(events) == ['callback', 'finalize'], events");
            context.eval("python", isolated ? """
                            assert (f.isolated, f.safe_path, f.no_user_site, f.ignore_environment) == (1, True, 1, 1)
                            assert '-I' in opts and '-S' in opts
                            """ : """
                            assert f.no_site == 0 and 'site' in sys.modules
                            assert '-S' not in opts
                            """);
        }
    }
}
