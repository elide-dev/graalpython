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
package com.oracle.graal.python.builtins.objects.frame;

import static com.oracle.graal.python.nodes.SpecialMethodNames.J___REVERSED__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T_KEYS;
import static com.oracle.graal.python.nodes.StringLiterals.T_ELLIPSIS_IN_BRACES;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.HashNotImplemented;
import com.oracle.graal.python.annotations.Slot;
import com.oracle.graal.python.annotations.Slot.SlotKind;
import com.oracle.graal.python.annotations.Slot.SlotSignature;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.PNotImplemented;
import com.oracle.graal.python.builtins.objects.cell.PCell;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.GetItemWithHashNode;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.PopItemWithHashNode;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.SetItemWithHashNode;
import com.oracle.graal.python.builtins.objects.common.HashingStorage;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageGetIterator;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIterator;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorKey;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorNext;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageIteratorValue;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageLen;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageSetItem;
import com.oracle.graal.python.builtins.objects.common.SequenceStorageNodes;
import com.oracle.graal.python.builtins.objects.dict.DictNodes;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.function.PKeyword;
import com.oracle.graal.python.builtins.objects.list.PList;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotBinaryFunc.MpSubscriptBuiltinNode;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotBinaryOp.BinaryOpBuiltinNode;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotLen.LenBuiltinNode;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotMpAssSubscript.MpAssSubscriptBuiltinNode;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotRichCompare.RichCmpBuiltinNode;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotSqContains.SqContainsBuiltinNode;
import com.oracle.graal.python.lib.PyDictCheckNode;
import com.oracle.graal.python.lib.PyDictMerge;
import com.oracle.graal.python.lib.PyObjectGetItem;
import com.oracle.graal.python.lib.PyObjectGetIter;
import com.oracle.graal.python.lib.PyObjectHashNode;
import com.oracle.graal.python.lib.PyObjectLookupAttr;
import com.oracle.graal.python.lib.PyObjectReprAsTruffleStringNode;
import com.oracle.graal.python.lib.PyObjectRichCompare;
import com.oracle.graal.python.lib.PyObjectRichCompareBool;
import com.oracle.graal.python.lib.RichCmpOp;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.builtins.ListNodes;
import com.oracle.graal.python.nodes.bytecode_dsl.BytecodeDSLFrameInfo;
import com.oracle.graal.python.nodes.bytecode_dsl.PBytecodeDSLRootNode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.frame.GetFrameLocalsNode.CopyExtraLocalsNode;
import com.oracle.graal.python.nodes.frame.ReadFrameNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.runtime.CallerFlags;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.runtime.sequence.storage.SequenceStorage;
import com.oracle.graal.python.util.ArrayBuilder;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.bytecode.BytecodeFrame;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedLoopConditionProfile;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendClasses = PythonBuiltinClassType.PFrameLocalsProxy)
@HashNotImplemented
public final class FrameLocalsProxyBuiltins extends PythonBuiltins {
    public static final TpSlots SLOTS = FrameLocalsProxyBuiltinsSlotsGen.SLOTS;

    private static final TruffleString ERR_EXPECT_FRAME = tsLiteral("expect frame, not %p");

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return FrameLocalsProxyBuiltinsFactory.getFactories();
    }

    private static int findSlot(VirtualFrame frame, Node inliningTarget, PFrameLocalsProxy self, Object key, long keyHash,
                    TruffleString.HashCodeNode stringHashNode, PyObjectRichCompareBool equals) {
        BytecodeFrame bytecodeFrame = self.getBytecodeFrame();
        if (bytecodeFrame == null) {
            return -1;
        }
        BytecodeDSLFrameInfo info = (BytecodeDSLFrameInfo) bytecodeFrame.getFrameDescriptorInfo();
        // Cell parameters occur in both varnames and cellvars. The function prologue moves their
        // value to the cell slot and clears the regular slot, so prefer the later cell slot.
        for (int i = info.getVariableCount() - 1; i >= 0; i--) {
            TruffleString varName = info.getVariableName(i);
            if (PyObjectHashNode.hash(varName, stringHashNode) == keyHash && equals.executeEq(frame, inliningTarget, varName, key)) {
                return i;
            }
        }
        return -1;
    }

    private static Object getSlotValue(PFrameLocalsProxy self, int slot) {
        Object value = getLocalValue(self.getBytecodeFrame(), slot);
        if (value instanceof PCell cell) {
            value = cell.getRef();
        }
        return value;
    }

    private static void writeSlotValue(PFrameLocalsProxy self, int slot, Object value) {
        Object current = getLocalValue(self.getBytecodeFrame(), slot);
        if (current instanceof PCell cell) {
            cell.setRef(value);
        } else {
            setLocalValue(self.getBytecodeFrame(), slot, value);
        }
    }

    // FIXME: Truffle has a PE-constant assertion for the BytecodeFrame BCI which isn't even used for us
    @TruffleBoundary
    private static Object getLocalValue(BytecodeFrame bytecodeFrame, int slot) {
        return PBytecodeDSLRootNode.getLocalValueOrNull(bytecodeFrame, slot);
    }

    @TruffleBoundary
    private static void setLocalValue(BytecodeFrame bytecodeFrame, int slot, Object value) {
        bytecodeFrame.setLocalValue(slot, value);
    }

    private static Object lookup(VirtualFrame frame, Node inliningTarget, PFrameLocalsProxy self, Object key,
                    PyObjectHashNode hashNode, TruffleString.HashCodeNode stringHashNode,
                    PyObjectRichCompareBool equals, GetItemWithHashNode getItemWithHash) {
        long keyHash = hashNode.execute(frame, inliningTarget, key);
        int slot = findSlot(frame, inliningTarget, self, key, keyHash, stringHashNode, equals);
        if (slot >= 0) {
            Object value = getSlotValue(self, slot);
            if (value != null) {
                return value;
            }
        }
        PDict extra = self.getFrame().getExtraLocals();
        return extra == null ? null : getItemWithHash.execute(frame, inliningTarget, extra, key, keyHash);
    }

    private static void putItem(VirtualFrame frame, Node inliningTarget, PythonLanguage language, PFrameLocalsProxy self, Object key, Object value,
                    PyObjectHashNode hashNode, TruffleString.HashCodeNode stringHashNode,
                    PyObjectRichCompareBool equals, SetItemWithHashNode setItemWithHash) {
        long keyHash = hashNode.execute(frame, inliningTarget, key);
        int slot = findSlot(frame, inliningTarget, self, key, keyHash, stringHashNode, equals);
        if (slot >= 0) {
            writeSlotValue(self, slot, value);
        } else {
            PDict extra = extras(self, language);
            setItemWithHash.execute(frame, inliningTarget, extra, key, keyHash, value);
        }
    }

    private static PDict extras(PFrameLocalsProxy self, PythonLanguage language) {
        PFrame pFrame = self.getFrame();
        PDict result = pFrame.getExtraLocals();
        if (result == null) {
            result = PFactory.createDict(language);
            pFrame.setExtraLocals(result);
        }
        return result;
    }

    private static PDict snapshot(VirtualFrame frame, PFrameLocalsProxy self, PythonLanguage language, Node inliningTarget, HashingStorageSetItem setItem, CopyExtraLocalsNode copyExtraLocals) {
        PDict result = PFactory.createDict(language);
        BytecodeFrame bytecodeFrame = self.getBytecodeFrame();
        BytecodeDSLFrameInfo info = bytecodeFrame == null ? null : (BytecodeDSLFrameInfo) bytecodeFrame.getFrameDescriptorInfo();
        int varCount = info == null ? 0 : info.getVariableCount();
        for (int i = 0; i < varCount; i++) {
            Object value = getSlotValue(self, i);
            if (value != null) {
                result.setDictStorage(setItem.execute(inliningTarget, result.getDictStorage(), info.getVariableName(i), value));
            }
        }
        LoopNode.reportLoopCount(inliningTarget, varCount);
        PDict extra = self.getFrame().getExtraLocals();
        if (extra != null) {
            copyExtraLocals.execute(frame, inliningTarget, extra, result);
        }
        return result;
    }

    private enum SnapshotEntryKind {
        KEYS,
        VALUES,
        ITEMS
    }

    private static Object[] snapshotEntries(VirtualFrame frame, PFrameLocalsProxy self, PythonLanguage language, Node inliningTarget, HashingStorageSetItem setItem,
                    CopyExtraLocalsNode copyExtraLocals, SnapshotEntryKind kind,
                    HashingStorageGetIterator getIterator,
                    HashingStorageIteratorNext iteratorNext,
                    HashingStorageIteratorKey iteratorKey,
                    HashingStorageIteratorValue iteratorValue) {
        PDict snapshot = snapshot(frame, self, language, inliningTarget, setItem, copyExtraLocals);
        HashingStorage storage = snapshot.getDictStorage();
        HashingStorageIterator iterator = getIterator.execute(inliningTarget, storage);
        ArrayBuilder<Object> result = new ArrayBuilder<>();
        try {
            while (iteratorNext.execute(inliningTarget, storage, iterator)) {
                TruffleSafepoint.poll(inliningTarget);
                Object key = iteratorKey.execute(inliningTarget, storage, iterator);
                Object value = iteratorValue.execute(inliningTarget, storage, iterator);
                result.add(switch (kind) {
                    case KEYS -> key;
                    case VALUES -> value;
                    case ITEMS -> PFactory.createTuple(language, new Object[]{key, value});
                    default -> throw CompilerDirectives.shouldNotReachHere();
                });
            }
        } finally {
            LoopNode.reportLoopCount(inliningTarget, result.size());
        }
        return result.toObjectArray();
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class MergeIntoProxyNode extends Node {
        abstract void execute(VirtualFrame frame, Node inliningTarget, PythonLanguage language, PFrameLocalsProxy self, Object other);

        @Specialization
        static void merge(VirtualFrame frame, Node inliningTarget, PythonLanguage language, PFrameLocalsProxy self, Object other,
                        @Cached PyObjectLookupAttr lookupKeys,
                        @Cached CallNode callKeys,
                        @Cached ListNodes.FastConstructListNode materializeKeys,
                        @Cached SequenceStorageNodes.GetItemScalarNode getKey,
                        @Cached PyObjectGetItem getItem,
                        @Cached PyDictMerge.FromSeq2Node mergeFromSeq2,
                        @Cached HashingStorageSetItem storageSetItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals,
                        @Cached HashingStorageGetIterator getIterator,
                        @Cached HashingStorageIteratorNext iteratorNext,
                        @Cached HashingStorageIteratorKey iteratorKey,
                        @Cached HashingStorageIteratorValue iteratorValue,
                        @Cached PyObjectHashNode hashNode,
                        @Cached TruffleString.HashCodeNode stringHashNode,
                        @Cached PyObjectRichCompareBool equals,
                        @Cached SetItemWithHashNode setItemWithHash,
                        @Cached InlinedLoopConditionProfile loopProfile) {
            if (other instanceof PFrameLocalsProxy otherProxy) {
                if (self.getFrame() == otherProxy.getFrame()) {
                    return;
                }
                PDict snap = snapshot(frame, otherProxy, language, inliningTarget, storageSetItem, copyExtraLocals);
                copyDictIntoProxy(frame, inliningTarget, language, self, snap, getIterator, iteratorNext, iteratorKey, iteratorValue, hashNode, stringHashNode, equals, setItemWithHash);
            } else {
                Object keysMethod = lookupKeys.execute(frame, inliningTarget, other, T_KEYS);
                if (keysMethod != PNone.NO_VALUE) {
                    PList keys = materializeKeys.execute(frame, inliningTarget, callKeys.execute(frame, keysMethod));
                    SequenceStorage keysStorage = keys.getSequenceStorage();
                    int keysLen = keysStorage.length();
                    loopProfile.profileCounted(inliningTarget, keysLen);
                    for (int i = 0; loopProfile.inject(inliningTarget, i < keysLen); i++) {
                        Object key = getKey.execute(inliningTarget, keysStorage, i);
                        Object value = getItem.execute(frame, inliningTarget, other, key);
                        putItem(frame, inliningTarget, language, self, key, value, hashNode, stringHashNode, equals, setItemWithHash);
                    }
                    LoopNode.reportLoopCount(inliningTarget, keysLen);
                } else {
                    PDict temp = PFactory.createDict(language);
                    mergeFromSeq2.execute(frame, inliningTarget, temp, other);
                    copyDictIntoProxy(frame, inliningTarget, language, self, temp, getIterator, iteratorNext, iteratorKey, iteratorValue, hashNode, stringHashNode, equals, setItemWithHash);
                }
            }
        }

        private static void copyDictIntoProxy(VirtualFrame frame, Node inliningTarget, PythonLanguage language, PFrameLocalsProxy self, PDict source,
                        HashingStorageGetIterator getIterator,
                        HashingStorageIteratorNext iteratorNext,
                        HashingStorageIteratorKey iteratorKey,
                        HashingStorageIteratorValue iteratorValue,
                        PyObjectHashNode hashNode,
                        TruffleString.HashCodeNode stringHashNode,
                        PyObjectRichCompareBool equals,
                        SetItemWithHashNode setItemWithHash) {
            HashingStorage storage = source.getDictStorage();
            HashingStorageIterator iterator = getIterator.execute(inliningTarget, storage);
            int count = 0;
            while (iteratorNext.execute(inliningTarget, storage, iterator)) {
                TruffleSafepoint.poll(inliningTarget);
                Object key = iteratorKey.execute(inliningTarget, storage, iterator);
                Object value = iteratorValue.execute(inliningTarget, storage, iterator);
                putItem(frame, inliningTarget, language, self, key, value, hashNode, stringHashNode, equals, setItemWithHash);
                count++;
            }
            LoopNode.reportLoopCount(inliningTarget, count);
        }
    }

    @Slot(value = SlotKind.tp_new, isComplex = true)
    @SlotSignature(name = "FrameLocalsProxy", minNumOfPositionalArgs = 2, maxNumOfPositionalArgs = 2, callerFlags = CallerFlags.NEEDS_MATERIALIZED_LOCALS)
    @GenerateNodeFactory
    abstract static class NewNode extends PythonBinaryBuiltinNode {
        @Specialization
        static PFrameLocalsProxy doFrame(VirtualFrame frame, @SuppressWarnings("unused") Object cls, PFrame targetFrame,
                        @Bind PythonLanguage language,
                        @Cached ReadFrameNode readFrameNode) {
            PFrame fresh = readFrameNode.ensureFresh(frame, targetFrame, CallerFlags.NEEDS_MATERIALIZED_LOCALS);
            return PFactory.createFrameLocalsProxy(language, fresh);
        }

        @Fallback
        static Object doError(@SuppressWarnings("unused") Object cls, Object obj,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, PythonBuiltinClassType.TypeError, ERR_EXPECT_FRAME, obj);
        }
    }

    @Slot(value = SlotKind.mp_subscript, isComplex = true)
    @GenerateNodeFactory
    abstract static class GetItemNode extends MpSubscriptBuiltinNode {
        @Specialization
        static Object get(VirtualFrame frame, PFrameLocalsProxy self, Object key,
                        @Bind Node inliningTarget,
                        @Cached PyObjectHashNode hashNode,
                        @Cached TruffleString.HashCodeNode stringHashNode,
                        @Cached PyObjectRichCompareBool equals,
                        @Cached GetItemWithHashNode getItemWithHash,
                        @Cached PRaiseNode raise) {
            Object value = lookup(frame, inliningTarget, self, key, hashNode, stringHashNode, equals, getItemWithHash);
            if (value != null) {
                return value;
            }
            throw raise.raise(inliningTarget, PythonBuiltinClassType.KeyError, new Object[]{key});
        }
    }

    @Builtin(name = "get", minNumOfPositionalArgs = 2, maxNumOfPositionalArgs = 3)
    @GenerateNodeFactory
    abstract static class GetNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object get(VirtualFrame frame, PFrameLocalsProxy self, Object key, Object defaultValue,
                        @Bind Node inliningTarget,
                        @Cached PyObjectHashNode hashNode,
                        @Cached TruffleString.HashCodeNode stringHashNode,
                        @Cached PyObjectRichCompareBool equals,
                        @Cached GetItemWithHashNode getItemWithHash) {
            Object value = lookup(frame, inliningTarget, self, key, hashNode, stringHashNode, equals, getItemWithHash);
            if (value == null) {
                return defaultValue == PNone.NO_VALUE ? PNone.NONE : defaultValue;
            }
            return value;
        }
    }

    @Slot(value = SlotKind.mp_ass_subscript, isComplex = true)
    @GenerateNodeFactory
    abstract static class SetItemNode extends MpAssSubscriptBuiltinNode {
        @Specialization
        static void set(VirtualFrame frame, PFrameLocalsProxy self, Object key, Object value,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyObjectHashNode hashNode,
                        @Cached TruffleString.HashCodeNode stringHashNode,
                        @Cached PyObjectRichCompareBool equals,
                        @Cached SetItemWithHashNode setItemWithHash,
                        @Cached PopItemWithHashNode popItemWithHash,
                        @Cached PRaiseNode raise) {
            long keyHash = hashNode.execute(frame, inliningTarget, key);
            int slot = findSlot(frame, inliningTarget, self, key, keyHash, stringHashNode, equals);
            if (slot >= 0) {
                if (value == PNone.NO_VALUE) {
                    throw raise.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.CANNOT_REMOVE_LOCAL_VARIABLES_FROM_FRAME_LOCALS_PROXY);
                }
                writeSlotValue(self, slot, value);
            } else if (value == PNone.NO_VALUE) {
                PDict extra = self.getFrame().getExtraLocals();
                if (extra == null || popItemWithHash.execute(frame, inliningTarget, extra, key, keyHash) == null) {
                    throw raise.raise(inliningTarget, PythonBuiltinClassType.KeyError, new Object[]{key});
                }
            } else {
                PDict extra = extras(self, language);
                setItemWithHash.execute(frame, inliningTarget, extra, key, keyHash, value);
            }
        }
    }

    @Builtin(name = "pop", minNumOfPositionalArgs = 2, maxNumOfPositionalArgs = 3)
    @GenerateNodeFactory
    abstract static class PopNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object pop(VirtualFrame frame, PFrameLocalsProxy self, Object key, Object defaultValue,
                        @Bind Node inliningTarget,
                        @Cached PyObjectHashNode hashNode,
                        @Cached TruffleString.HashCodeNode stringHashNode,
                        @Cached PyObjectRichCompareBool equals,
                        @Cached PopItemWithHashNode popItemWithHash,
                        @Cached PRaiseNode raise) {
            long keyHash = hashNode.execute(frame, inliningTarget, key);
            int slot = findSlot(frame, inliningTarget, self, key, keyHash, stringHashNode, equals);
            if (slot >= 0) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.CANNOT_REMOVE_LOCAL_VARIABLES_FROM_FRAME_LOCALS_PROXY);
            }
            PDict extra = self.getFrame().getExtraLocals();
            Object removed = extra == null ? null : popItemWithHash.execute(frame, inliningTarget, extra, key, keyHash);
            if (removed != null) {
                return removed;
            }
            if (defaultValue == PNone.NO_VALUE) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.KeyError, new Object[]{key});
            }
            return defaultValue;
        }
    }

    @Builtin(name = "setdefault", minNumOfPositionalArgs = 2, maxNumOfPositionalArgs = 3)
    @GenerateNodeFactory
    abstract static class SetDefaultNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object setDefault(VirtualFrame frame, PFrameLocalsProxy self, Object key, Object defaultValue,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyObjectHashNode hashNode,
                        @Cached TruffleString.HashCodeNode stringHashNode,
                        @Cached PyObjectRichCompareBool equals,
                        @Cached GetItemWithHashNode getItemWithHash,
                        @Cached SetItemWithHashNode setItemWithHash) {
            Object resolvedDefault = defaultValue == PNone.NO_VALUE ? PNone.NONE : defaultValue;
            long keyHash = hashNode.execute(frame, inliningTarget, key);
            int slot = findSlot(frame, inliningTarget, self, key, keyHash, stringHashNode, equals);
            if (slot >= 0) {
                Object existing = getSlotValue(self, slot);
                if (existing != null) {
                    return existing;
                }
                writeSlotValue(self, slot, resolvedDefault);
                return resolvedDefault;
            }
            PDict extra = self.getFrame().getExtraLocals();
            if (extra != null) {
                Object existing = getItemWithHash.execute(frame, inliningTarget, extra, key, keyHash);
                if (existing != null) {
                    return existing;
                }
            }
            setItemWithHash.execute(frame, inliningTarget, extras(self, language), key, keyHash, resolvedDefault);
            return resolvedDefault;
        }
    }

    @Builtin(name = "update", minNumOfPositionalArgs = 1, takesVarArgs = true, takesVarKeywordArgs = true)
    @GenerateNodeFactory
    abstract static class UpdateNode extends PythonBuiltinNode {
        @Specialization
        static Object update(VirtualFrame frame, PFrameLocalsProxy self, Object[] args, PKeyword[] kwargs,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached MergeIntoProxyNode mergeNode,
                        @Cached PyObjectHashNode hashNode,
                        @Cached TruffleString.HashCodeNode stringHashNode,
                        @Cached PyObjectRichCompareBool equals,
                        @Cached SetItemWithHashNode setItemWithHash,
                        @Cached PRaiseNode raise) {
            if (args.length > 1) {
                throw raise.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.EXPECTED_AT_MOST_D_ARGS_GOT_D, "update", 1, args.length);
            }
            if (args.length == 1) {
                mergeNode.execute(frame, inliningTarget, language, self, args[0]);
            }
            for (int i = 0; i < kwargs.length; i++) {
                PKeyword kw = kwargs[i];
                putItem(frame, inliningTarget, language, self, kw.getName(), kw.getValue(), hashNode, stringHashNode, equals, setItemWithHash);
            }
            LoopNode.reportLoopCount(inliningTarget, kwargs.length);
            return PNone.NONE;
        }
    }

    @Slot(value = SlotKind.mp_length, isComplex = true)
    @GenerateNodeFactory
    abstract static class LenNode extends LenBuiltinNode {
        @Specialization
        static int len(PFrameLocalsProxy self,
                        @Bind Node inliningTarget,
                        @Cached HashingStorageLen storageLen) {
            return count(self, inliningTarget, storageLen);
        }

        private static int count(PFrameLocalsProxy self, Node inliningTarget, HashingStorageLen storageLen) {
            int count = 0;
            BytecodeFrame bytecodeFrame = self.getBytecodeFrame();
            BytecodeDSLFrameInfo info = bytecodeFrame == null ? null : (BytecodeDSLFrameInfo) bytecodeFrame.getFrameDescriptorInfo();
            int varCount = info == null ? 0 : info.getVariableCount();
            for (int i = 0; i < varCount; i++) {
                if (getSlotValue(self, i) != null) {
                    count++;
                }
            }
            LoopNode.reportLoopCount(inliningTarget, Math.max(0, varCount));
            PDict extra = self.getFrame().getExtraLocals();
            return count + (extra == null ? 0 : storageLen.execute(inliningTarget, extra.getDictStorage()));
        }
    }

    @Slot(value = SlotKind.tp_iter, isComplex = true)
    @GenerateNodeFactory
    abstract static class IterNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object iter(VirtualFrame frame, PFrameLocalsProxy self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyObjectGetIter getIter,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals) {
            return getIter.execute(frame, inliningTarget, snapshot(frame, self, language, inliningTarget, setItem, copyExtraLocals));
        }
    }

    @Builtin(name = J___REVERSED__, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ReversedNode extends PythonUnaryBuiltinNode {
        @Specialization
        static PList reversed(VirtualFrame frame, PFrameLocalsProxy self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals,
                        @Cached HashingStorageGetIterator getIterator,
                        @Cached HashingStorageIteratorNext iteratorNext,
                        @Cached HashingStorageIteratorKey iteratorKey,
                        @Cached HashingStorageIteratorValue iteratorValue) {
            Object[] keys = snapshotEntries(frame, self, language, inliningTarget, setItem, copyExtraLocals, SnapshotEntryKind.KEYS, getIterator, iteratorNext, iteratorKey, iteratorValue);
            for (int i = 0, j = keys.length - 1; i < j; i++, j--) {
                Object tmp = keys[i];
                keys[i] = keys[j];
                keys[j] = tmp;
            }
            return PFactory.createList(language, keys);
        }
    }

    @Builtin(name = "copy", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class CopyNode extends PythonUnaryBuiltinNode {
        @Specialization
        static PDict copy(VirtualFrame frame, PFrameLocalsProxy self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals) {
            return snapshot(frame, self, language, inliningTarget, setItem, copyExtraLocals);
        }
    }

    @Builtin(name = "keys", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class KeysNode extends PythonUnaryBuiltinNode {
        @Specialization
        static PList keys(VirtualFrame frame, PFrameLocalsProxy self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals,
                        @Cached HashingStorageGetIterator getIterator,
                        @Cached HashingStorageIteratorNext iteratorNext,
                        @Cached HashingStorageIteratorKey iteratorKey,
                        @Cached HashingStorageIteratorValue iteratorValue) {
            return PFactory.createList(language, snapshotEntries(frame, self, language, inliningTarget, setItem, copyExtraLocals, SnapshotEntryKind.KEYS, getIterator, iteratorNext, iteratorKey,
                            iteratorValue));
        }
    }

    @Builtin(name = "values", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ValuesNode extends PythonUnaryBuiltinNode {
        @Specialization
        static PList values(VirtualFrame frame, PFrameLocalsProxy self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals,
                        @Cached HashingStorageGetIterator getIterator,
                        @Cached HashingStorageIteratorNext iteratorNext,
                        @Cached HashingStorageIteratorKey iteratorKey,
                        @Cached HashingStorageIteratorValue iteratorValue) {
            return PFactory.createList(language, snapshotEntries(frame, self, language, inliningTarget, setItem, copyExtraLocals, SnapshotEntryKind.VALUES, getIterator, iteratorNext, iteratorKey,
                            iteratorValue));
        }
    }

    @Builtin(name = "items", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ItemsNode extends PythonUnaryBuiltinNode {
        @Specialization
        static PList items(VirtualFrame frame, PFrameLocalsProxy self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals,
                        @Cached HashingStorageGetIterator getIterator,
                        @Cached HashingStorageIteratorNext iteratorNext,
                        @Cached HashingStorageIteratorKey iteratorKey,
                        @Cached HashingStorageIteratorValue iteratorValue) {
            return PFactory.createList(language, snapshotEntries(frame, self, language, inliningTarget, setItem, copyExtraLocals, SnapshotEntryKind.ITEMS, getIterator, iteratorNext, iteratorKey,
                            iteratorValue));
        }
    }

    @Slot(value = SlotKind.sq_contains, isComplex = true)
    @GenerateNodeFactory
    abstract static class ContainsNode extends SqContainsBuiltinNode {
        @Specialization
        static boolean contains(VirtualFrame frame, PFrameLocalsProxy self, Object key,
                        @Bind Node inliningTarget,
                        @Cached PyObjectHashNode hashNode,
                        @Cached TruffleString.HashCodeNode stringHashNode,
                        @Cached PyObjectRichCompareBool equals,
                        @Cached GetItemWithHashNode getItemWithHash) {
            return lookup(frame, inliningTarget, self, key, hashNode, stringHashNode, equals, getItemWithHash) != null;
        }
    }

    @Slot(value = SlotKind.nb_or, isComplex = true)
    @GenerateNodeFactory
    abstract static class OrNode extends BinaryOpBuiltinNode {
        @Specialization
        static Object or(VirtualFrame frame, Object self, Object other,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyDictCheckNode isDictNode,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals,
                        @Cached DictNodes.UpdateNode updateNode) {
            boolean selfOk = self instanceof PFrameLocalsProxy || isDictNode.execute(inliningTarget, self);
            boolean otherOk = other instanceof PFrameLocalsProxy || isDictNode.execute(inliningTarget, other);
            if (!selfOk || !otherOk) {
                return PNotImplemented.NOT_IMPLEMENTED;
            }
            PDict result;
            if (self instanceof PFrameLocalsProxy selfProxy) {
                result = snapshot(frame, selfProxy, language, inliningTarget, setItem, copyExtraLocals);
            } else {
                result = PFactory.createDict(language);
                updateNode.execute(frame, result, self);
            }
            if (other instanceof PFrameLocalsProxy otherProxy) {
                PDict otherSnap = snapshot(frame, otherProxy, language, inliningTarget, setItem, copyExtraLocals);
                updateNode.execute(frame, result, otherSnap);
            } else {
                updateNode.execute(frame, result, other);
            }
            return result;
        }
    }

    @Slot(value = SlotKind.nb_inplace_or, isComplex = true)
    @GenerateNodeFactory
    abstract static class IOrNode extends PythonBinaryBuiltinNode {
        @Specialization
        static Object ior(VirtualFrame frame, PFrameLocalsProxy self, Object other,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyDictCheckNode isDictNode,
                        @Cached PyObjectLookupAttr lookupKeys,
                        @Cached MergeIntoProxyNode mergeNode) {
            if (other instanceof PFrameLocalsProxy || isDictNode.execute(inliningTarget, other) ||
                            lookupKeys.execute(frame, inliningTarget, other, T_KEYS) != PNone.NO_VALUE) {
                mergeNode.execute(frame, inliningTarget, language, self, other);
                return self;
            }
            return PNotImplemented.NOT_IMPLEMENTED;
        }
    }

    @Slot(value = SlotKind.tp_repr, isComplex = true)
    @GenerateNodeFactory
    abstract static class ReprNode extends PythonUnaryBuiltinNode {
        @Specialization
        static TruffleString repr(VirtualFrame frame, PFrameLocalsProxy self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyObjectReprAsTruffleStringNode repr,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals) {
            PythonContext context = PythonContext.get(inliningTarget);
            if (!context.reprEnter(self)) {
                return T_ELLIPSIS_IN_BRACES;
            }
            try {
                return repr.execute(frame, inliningTarget, snapshot(frame, self, language, inliningTarget, setItem, copyExtraLocals));
            } finally {
                context.reprLeave(self);
            }
        }
    }

    @Slot(value = SlotKind.tp_richcompare, isComplex = true)
    @GenerateNodeFactory
    abstract static class RichCompareNode extends RichCmpBuiltinNode {
        @Specialization
        static Object compare(VirtualFrame frame, PFrameLocalsProxy self, Object other, RichCmpOp op,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached PyDictCheckNode isDictNode,
                        @Cached PyObjectRichCompare compare,
                        @Cached HashingStorageSetItem setItem,
                        @Cached CopyExtraLocalsNode copyExtraLocals) {
            if (!op.isEqOrNe()) {
                return PNotImplemented.NOT_IMPLEMENTED;
            }
            if (other instanceof PFrameLocalsProxy otherProxy) {
                return (self.getFrame() == otherProxy.getFrame()) == op.isEq();
            }
            if (isDictNode.execute(inliningTarget, other)) {
                return compare.execute(frame, inliningTarget, snapshot(frame, self, language, inliningTarget, setItem, copyExtraLocals), other, op);
            }
            return PNotImplemented.NOT_IMPLEMENTED;
        }
    }
}
