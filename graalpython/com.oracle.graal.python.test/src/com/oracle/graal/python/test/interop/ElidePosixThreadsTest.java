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

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.Test;

import com.oracle.graal.python.runtime.ElidePosixSupport;

public class ElidePosixThreadsTest {

    @Test
    public void guestThreadsOptInPerContext() {
        checkWorkers(new TestElidePosixSupport(), false);
        checkWorkers(new TestElidePosixSupport() {
            @Override
            public boolean useVirtualThreads() {
                return true;
            }
        }, true);
    }

    private static void checkWorkers(ElidePosixSupport host, boolean virtual) {
        try (Context context = ElidePosixSupport.createContext(Context.newBuilder("python").allowAllAccess(true), host)) {
            context.getBindings("python").putMember("is_virtual", (ProxyExecutable) args -> Thread.currentThread().isVirtual());
            assertEquals(Thread.currentThread().isVirtual(), context.eval("python", "is_virtual()").asBoolean());
            context.eval("python", """
                            import _thread
                            results = []
                            def work():
                                results.append(is_virtual())
                            worker = _thread.start_joinable_thread(work, daemon=False)
                            worker.join(10)
                            assert worker.is_done()
                            done = _thread.allocate_lock()
                            done.acquire()
                            def detached():
                                work()
                                done.release()
                            _thread.start_new_thread(detached, ())
                            assert done.acquire(timeout=10)
                            """);
            assertEquals(virtual, context.eval("python", "results[0]").asBoolean());
            assertEquals(virtual, context.eval("python", "results[1]").asBoolean());
            if (virtual) {
                // Initialization would install native TLS on all workers even if the caller is a
                // platform thread. Reject it before accessing the library or changing C API state.
                context.eval("python", """
                                import _imp
                                class Spec:
                                    name = 'virtual_thread_probe'
                                    origin = 'virtual_thread_probe.so'
                                for _ in range(2):
                                    try:
                                        _imp.create_dynamic(Spec())
                                    except ImportError as e:
                                        assert 'useVirtualThreads()' in str(e), str(e)
                                    else:
                                        raise AssertionError('native import was accepted')
                                """);
            }
        }
    }
}
