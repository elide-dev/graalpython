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

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;

import java.util.ArrayList;
import java.util.List;

import com.oracle.graal.python.builtins.modules.WarningsModuleBuiltins.WarnNode;
import com.oracle.graal.python.builtins.objects.frame.PFrame;
import com.oracle.graal.python.builtins.objects.function.PArguments;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.runtime.PythonContext.TraceEvent;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.bytecode.BytecodeLocation;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.bytecode.Instruction;
import com.oracle.truffle.api.bytecode.LocalAccessor;
import com.oracle.truffle.api.exception.AbstractTruffleException;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ControlFlowException;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.TruffleString;

/**
 * A debugger assignment to f_lineno. Validate in the setter so that the trace function can
 * handle errors, but transfer control only when the callback has returned successfully.
 */
public final class LineJump extends ControlFlowException {
    private static final long serialVersionUID = 1L;
    public static final int FOR = 1;
    public static final int ASYNC_FOR = 2;
    public static final int WITH = 3;
    public static final int ASYNC_WITH = 4;
    public static final int EXCEPT = 5;

    private record Block(int kind, LocalAccessor saved, LocalAccessor generator) {
    }

    private record Statement(int bci, int height, List<Block> blocks) {
    }

    private final int line;
    private final transient BytecodeLocation target;
    private final transient List<Block> sourceBlocks;
    private final transient List<Block> targetBlocks;

    private LineJump(int line, BytecodeLocation target, List<Block> sourceBlocks, List<Block> targetBlocks) {
        this.line = line;
        this.target = target;
        this.sourceBlocks = sourceBlocks;
        this.targetBlocks = targetBlocks;
    }

    public int getLine() {
        return line;
    }

    private static TruffleString incompatible(List<Block> source, List<Block> dest) {
        for (int i = 0; i < dest.size(); i++) {
            Block block = dest.get(i);
            if (i >= source.size() || source.get(i).kind != block.kind || (block.kind == EXCEPT && !block.equals(source.get(i)))) {
                return switch (block.kind) {
                    case FOR, ASYNC_FOR -> ErrorMessages.JUMP_INTO_LOOP;
                    case EXCEPT -> ErrorMessages.JUMP_INTO_EXCEPT;
                    default -> ErrorMessages.JUMP_INCOMPATIBLE_STACK;
                };
            }
        }
        return null;
    }

    @TruffleBoundary
    public static LineJump plan(PFrame frame, int requested, TraceEvent event, Node raisingNode) {
        BytecodeNode bytecode = frame.getBytecodeNode();
        int bci = frame.getBci();
        Class<?> op = bytecode.getInstruction(bci).getDescriptor().getOperationClass();
        if (event == TraceEvent.CALL && op != PBytecodeDSLRootNode.ResumeInstrumentedYield.class) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.JUMP_FROM_NEW_FRAME);
        }
        if (event != TraceEvent.LINE && event != TraceEvent.CALL && !(event == TraceEvent.RETURN && op == PBytecodeDSLRootNode.TraceYieldValue.class)) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.JUMP_REQUIRES_LINE);
        }
        if (requested < frame.getCode().getFirstLineNo()) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.JUMP_BEFORE_CODE, requested);
        }
        // A Truffle tag may have a pending onReturnValue callback. Do not strand it by
        // transferring control across a tag boundary.
        if (bytecode.getTagTree() != null) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.JUMP_INCOMPATIBLE_STACK);
        }
        List<Block> source = List.of();
        List<Block> blocks = new ArrayList<>();
        List<Statement> candidates = new ArrayList<>();
        int sourceHeight = 0;
        int expressionLine = Integer.MAX_VALUE;
        int line = Integer.MAX_VALUE;
        for (Instruction instruction : bytecode.getInstructions()) {
            Class<?> operation = instruction.getDescriptor().getOperationClass();
            if (operation == PBytecodeDSLRootNode.JumpBlock.class) {
                var args = instruction.getArguments();
                blocks.add(new Block((int) args.get(0).asConstant(), (LocalAccessor) args.get(1).asConstant(), (LocalAccessor) args.get(2).asConstant()));
            } else if (operation == PBytecodeDSLRootNode.StatementTarget.class) {
                var args = instruction.getArguments();
                int index = instruction.getBytecodeIndex();
                if (index <= bci) {
                    source = List.copyOf(blocks);
                    sourceHeight = args.get(1).asInteger();
                }
                int candidate = (int) args.get(0).asConstant();
                if (candidate >= requested && candidate <= line) {
                    if (candidate < line) {
                        candidates.clear();
                        line = candidate;
                    }
                    candidates.add(new Statement(index, args.get(1).asInteger(), List.copyOf(blocks)));
                }
                blocks.clear();
            } else if (operation == PBytecodeDSLRootNode.TraceLine.class || operation == PBytecodeDSLRootNode.TraceLineWithArgument.class) {
                int traced = (int) instruction.getArguments().get(0).asConstant();
                if (traced >= requested && traced < expressionLine) {
                    expressionLine = traced;
                }
            }
        }
        // A traced subexpression may require operands which are only available halfway
        // through its evaluation. Never silently advance past it to the next statement.
        if (!candidates.isEmpty() && expressionLine < line) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.JUMP_INCOMPATIBLE_STACK);
        }
        if (candidates.isEmpty()) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, ErrorMessages.JUMP_AFTER_CODE, requested);
        }

        // A finally suite can have several copies. Prefer the one retaining the most
        // enclosing state, in particular the active exception while unwinding.
        LineJump best = null;
        TruffleString failure = ErrorMessages.JUMP_INCOMPATIBLE_STACK;
        // Each known block owns one stack item. Extra operands (for instance a live
        // match subject or pending return value) cannot be reconstructed by a jump.
        for (Statement candidate : candidates) {
            TruffleString error = incompatible(source, candidate.blocks);
            if (error != null) {
                failure = error;
            } else if (candidate.height == candidate.blocks.size() && (candidate.height == 0 || sourceHeight == source.size()) &&
                            (best == null || best.targetBlocks.size() < candidate.blocks.size())) {
                best = new LineJump(line, bytecode.getBytecodeLocation(candidate.bci), source, candidate.blocks);
            }
        }
        if (best == null) {
            throw PRaiseNode.raiseStatic(raisingNode, ValueError, failure);
        }
        return best;
    }

    public void initializeLocals(VirtualFrame caller, PFrame frame, WarnNode warn) {
        if (frame.hasMaterializedFrame() && frame.getCustomLocals() == null) {
            PBytecodeDSLRootNode root = (PBytecodeDSLRootNode) target.getBytecodeNode().getRootNode();
            JumpLocals.initialize(caller, root, frame.getBytecodeFrame(), warn);
        }
    }

    int resume(BytecodeNode bytecode, VirtualFrame frame) {
        BytecodeLocation location = target.getBytecodeNode() == bytecode ? target : target.update();
        if (location.getBytecodeNode() != bytecode) {
            throw PRaiseNode.raiseStatic(bytecode, ValueError, ErrorMessages.JUMP_INCOMPATIBLE_STACK);
        }
        for (int i = sourceBlocks.size() - 1; i >= targetBlocks.size(); i--) {
            Block block = sourceBlocks.get(i);
            LocalAccessor slot = block.saved;
            int kind = block.kind;
            if (kind == EXCEPT) {
                Object saved = slot.getObject(bytecode, frame);
                PArguments.setException(frame, (AbstractTruffleException) saved);
                if (!block.generator.equals(slot)) {
                    boolean nested = false;
                    for (int j = 0; j < i; j++) {
                        nested |= sourceBlocks.get(j).kind == EXCEPT;
                    }
                    if (nested) {
                        block.generator.setObject(bytecode, frame, saved);
                    } else {
                        block.generator.clear(bytecode, frame);
                    }
                }
            }
            if (kind == EXCEPT || kind == WITH || kind == ASYNC_WITH) {
                slot.clear(bytecode, frame);
            }
        }
        // A jump between two with suites keeps the already-entered manager on the
        // operand stack. Its exit callable must follow it to the new suite's local.
        for (int i = 0; i < targetBlocks.size(); i++) {
            Block block = sourceBlocks.get(i);
            LocalAccessor dest = targetBlocks.get(i).saved;
            if ((block.kind == WITH || block.kind == ASYNC_WITH) && !block.saved.equals(dest)) {
                dest.setObject(bytecode, frame, block.saved.getObject(bytecode, frame));
                block.saved.clear(bytecode, frame);
            }
        }
        return location.getBytecodeIndex();
    }
}
