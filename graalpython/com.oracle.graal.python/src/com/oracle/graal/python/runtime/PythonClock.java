/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 * Copyright (c) 2013, Regents of the University of California
 *
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without modification, are
 * permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this list of
 * conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice, this list of
 * conditions and the following disclaimer in the documentation and/or other materials provided
 * with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS
 * OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE
 * COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE
 * GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED
 * AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED
 * OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.oracle.graal.python.runtime;

import java.util.function.Function;
import java.util.function.LongSupplier;

import org.graalvm.polyglot.Context;

/**
 * Guest time for a Python context. Callbacks must be thread-safe and must not reenter Python.
 * Scheduling deadlines and I/O timeouts continue to use host time.
 */
public interface PythonClock {
    /** Nanoseconds since the Unix epoch. */
    long epochNanos();

    /** Nondecreasing nanoseconds from an arbitrary origin. */
    long monotonicNanos();

    /**
     * Nonnegative, nondecreasing process CPU time, or -1 to use elapsed time outside sleep.
     * Choose one mode for the lifetime of the context.
     */
    default long processTimeNanos() {
        return -1;
    }

    /** Thread CPU time in nanoseconds. Override to model CPU usage independently. */
    default long threadTimeNanos() {
        return monotonicNanos();
    }

    /** Handle time.sleep, for example by advancing virtual time. Called with the GIL released. */
    void sleepNanos(long nanos);

    /** Initialize Python with this clock. The caller owns the returned context. */
    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    default Context createContext(Context.Builder builder) {
        return createContext(builder, Context.Builder::build);
    }

    /**
     * Compose this clock with another context initializer. The callback must build the supplied
     * builder once on the calling thread and return that context.
     */
    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    default Context createContext(Context.Builder builder, Function<Context.Builder, Context> build) {
        return createContext(builder, null, build);
    }

    /**
     * Supply a Python integer seed for each implicit seed of the ordinary random generator.
     * Explicit seeds, subsequent draws and system randomness do not use the supplier.
     */
    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    default Context createContext(Context.Builder builder, LongSupplier randomSeeds) {
        return createContext(builder, randomSeeds, Context.Builder::build);
    }

    /**
     * Compose this clock and an optional seed supplier with another context initializer. Pass
     * {@code null} for the normal seeding behavior. The callback must build the supplied builder
     * once on the calling thread and return that context.
     */
    @SuppressWarnings("TruffleHostInterop") // Host entry point for context construction.
    default Context createContext(Context.Builder builder, LongSupplier randomSeeds, Function<Context.Builder, Context> build) {
        return PythonContext.createContextWithClock(() -> build.apply(builder), this, randomSeeds);
    }
}
