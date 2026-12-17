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

import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.junit.Test;

import com.oracle.graal.python.runtime.ElidePosixSupport;
import com.oracle.graal.python.runtime.PythonClock;

public class PythonClockTest {

    static final class Clock implements PythonClock {
        long epoch;
        long elapsed;
        long cpu = -1;

        Clock(long epoch) {
            this.epoch = epoch;
        }

        @Override
        public long epochNanos() {
            return epoch;
        }

        @Override
        public long monotonicNanos() {
            return elapsed;
        }

        @Override
        public long processTimeNanos() {
            return cpu;
        }

        @Override
        public void sleepNanos(long nanos) {
            elapsed += nanos;
            epoch += nanos;
        }
    }

    @Test
    public void isolatedClocks() {
        Clock a = new Clock(-1);
        Clock b = new Clock(42);
        b.cpu = 1250000000L;
        try (Engine engine = Engine.create()) {
            Context.Builder builder = Context.newBuilder("python").engine(engine).timeZone(ZoneId.of("UTC")).allowAllAccess(true);
            try (Context first = a.createContext(builder); Context second = b.createContext(builder); Context normal = builder.build()) {
                first.eval("python", """
                                import time, datetime
                                assert time.time_ns() == -1
                                assert time.gmtime().tm_year == 1969
                                assert str(datetime.date.today()) == '1969-12-31'
                                assert datetime.datetime.now().microsecond == 999999
                                assert datetime.datetime.now(datetime.timezone.utc).year == 1969
                                before = time.process_time_ns()
                                time.sleep(0.25)
                                assert time.process_time_ns() == before
                                assert time.perf_counter_ns() == time.monotonic_ns() == 250000000
                                assert time.thread_time_ns() == 250000000
                                assert time.time_ns() == 249999999
                                """);
                assertEquals(42L, second.eval("python", "__import__('time').time_ns()").asLong());
                assertTrue(normal.eval("python", "__import__('time').time_ns()").asLong() > 1000000000L);
                second.eval("python", "import time; time.sleep(2); assert time.process_time() == 1.25");
                b.cpu++;
                assertEquals(b.cpu, second.eval("python", "time.process_time_ns()").asLong());
                a.epoch = 123;
                assertEquals(123L, first.eval("python", "time.time_ns()").asLong());
            }
        }
    }

    @Test
    public void implicitSeedsOnly() {
        AtomicLong seeds = new AtomicLong(41);
        try (Context context = new Clock(1).createContext(Context.newBuilder("python").allowAllAccess(true), seeds::getAndIncrement)) {
            context.eval("python", """
                            import random, _random
                            assert random.getstate() == random.Random(41).getstate()
                            random.seed()
                            assert random.getstate() == random.Random(x=42).getstate()
                            r = random.Random()
                            assert r.getstate() == random.Random(43).getstate()
                            r.seed(None)
                            assert r.getstate() == random.Random(44).getstate()
                            r.seed(100)
                            state = r.getstate()
                            draws = [r.random(), r.getrandbits(63)]
                            r.setstate(state)
                            assert draws == [r.random(), r.getrandbits(63)]
                            raw = _random.Random()
                            assert raw.getstate() == _random.Random(45).getstate()
                            raw.seed(None)
                            assert raw.getstate() == _random.Random(46).getstate()
                            class Inherited(_random.Random):
                                pass
                            assert Inherited().getstate() == _random.Random(47).getstate()
                            class Custom(_random.Random):
                                def __init__(self):
                                    pass
                            # As in CPython, the initializer owns seeding.
                            assert Custom().getstate() == (0,) * 625
                            random.SystemRandom().random()
                            """);
            assertEquals(48, seeds.get());
        }
    }

    @Test
    public void composeWithPosix() {
        TestElidePosixSupport host = new TestElidePosixSupport(123);
        Clock clock = new Clock(700);
        Context.Builder builder = Context.newBuilder("python").allowAllAccess(true);
        try (Context context = clock.createContext(builder, () -> 17L, b -> ElidePosixSupport.createContext(b, host))) {
            context.eval("python", """
                            import _random, posix, time
                            assert posix.getpid() == 123
                            assert time.time_ns() == 700
                            time.sleep(0.5)
                            assert time.time_ns() == 500000700
                            assert _random.Random().getstate() == _random.Random(17).getstate()
                            """);
            assertEquals(0, host.slept);
        }
    }

    @Test
    public void restoreBindingsAfterNestedInitializationAndFailure() {
        Clock outer = new Clock(101);
        Clock nested = new Clock(202);
        try (Engine engine = Engine.create()) {
            Context.Builder builder = Context.newBuilder("python").engine(engine).allowAllAccess(true);
            try (Context context = outer.createContext(builder, () -> -12345678901L, b -> {
                try (Context inner = nested.createContext(b, Context.Builder::build)) {
                    assertEquals(202, inner.eval("python", "__import__('time').time_ns()").asLong());
                }
                assertThrows(IllegalStateException.class, () -> nested.createContext(b, () -> 23L, ignored -> {
                    throw new IllegalStateException("build failed");
                }));
                return b.build();
            })) {
                context.eval("python", """
                                import _random, time
                                assert time.time_ns() == 101
                                assert _random.Random().getstate() == _random.Random(-12345678901).getstate()
                                """);
            }
            try (Context normal = builder.build()) {
                assertTrue(normal.eval("python", "__import__('time').time_ns()").asLong() > 1000000000L);
            }
        }
    }
}
