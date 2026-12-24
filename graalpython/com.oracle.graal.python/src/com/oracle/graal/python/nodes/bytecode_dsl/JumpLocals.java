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
package com.oracle.graal.python.nodes.bytecode_dsl;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.RuntimeWarning;
import static com.oracle.graal.python.nodes.ErrorMessages.ASSIGNING_NONE_TO_UNBOUND_LOCALS;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import com.oracle.graal.python.builtins.modules.WarningsModuleBuiltins.WarnNode;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.bytecode.BytecodeFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.strings.TruffleString;

final class JumpLocals {
    private JumpLocals() {
    }

    static void initialize(VirtualFrame caller, PBytecodeDSLRootNode root, BytecodeFrame locals, WarnNode warn) {
        BytecodeDSLCodeUnit code = root.getCodeUnit();
        int count = countUnbound(code, locals);
        if (count > 0) {
            warn.warnFormat(caller, RuntimeWarning, ASSIGNING_NONE_TO_UNBOUND_LOCALS, count, count == 1 ? "" : "s");
            bindUnbound(code, locals);
        }
    }

    @TruffleBoundary
    private static int countUnbound(BytecodeDSLCodeUnit code, BytecodeFrame locals) {
        // Only fast locals can be unbound here. The prolog moves captured arguments into
        // cells and clears their original slots. Empty cells must remain empty.
        Set<TruffleString> cells = code.cellvars.length == 0 ? Set.of() : new HashSet<>(Arrays.asList(code.cellvars));
        // In CPython 3.13 an inlined comprehension also has hidden fast locals.
        // GraalPy isolates them in a separate frame, so only the warning count changes.
        Set<TruffleString> hidden = new HashSet<>();
        for (Object constant : code.constants) {
            if (constant instanceof BytecodeDSLCodeUnit inner && inner.argCount == 1 && !inner.isGenerator() && !inner.isAsyncGenerator() &&
                            inner.varnames.length > 1 && inner.varnames[0].toJavaStringUncached().equals(".0")) {
                hidden.addAll(Arrays.asList(inner.varnames).subList(1, inner.varnames.length));
            }
        }
        hidden.removeAll(Arrays.asList(code.varnames));
        int count = hidden.size();
        for (int slot = 0; slot < code.varnames.length; slot++) {
            if (PBytecodeDSLRootNode.getLocalValueOrNull(locals, slot) == null && !cells.contains(code.varnames[slot])) {
                count++;
            }
        }
        return count;
    }

    @TruffleBoundary
    private static void bindUnbound(BytecodeDSLCodeUnit code, BytecodeFrame locals) {
        Set<TruffleString> cells = code.cellvars.length == 0 ? Set.of() : new HashSet<>(Arrays.asList(code.cellvars));
        // The warning can raise or a warning handler can bind a local via frame.f_locals.
        // Recheck bindings before filling the remaining unbound slots.
        for (int slot = 0; slot < code.varnames.length; slot++) {
            if (PBytecodeDSLRootNode.getLocalValueOrNull(locals, slot) == null && !cells.contains(code.varnames[slot])) {
                locals.setLocalValue(slot, PNone.NONE);
            }
        }
    }
}
