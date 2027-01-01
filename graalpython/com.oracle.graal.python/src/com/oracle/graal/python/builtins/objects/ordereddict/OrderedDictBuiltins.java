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
package com.oracle.graal.python.builtins.objects.ordereddict;

import static com.oracle.graal.python.builtins.PythonBuiltinClassType.KeyError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.RuntimeError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.TypeError;
import static com.oracle.graal.python.builtins.PythonBuiltinClassType.ValueError;
import static com.oracle.graal.python.nodes.SpecialAttributeNames.J___DICT__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J_ITEMS;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J_KEYS;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J_VALUES;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J___REDUCE__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J___REVERSED__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.J___SIZEOF__;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T_ITEMS;
import static com.oracle.graal.python.nodes.SpecialMethodNames.T_KEYS;
import static com.oracle.graal.python.nodes.StringLiterals.T_ELLIPSIS;
import static com.oracle.graal.python.nodes.StringLiterals.T_EMPTY_PARENS;
import static com.oracle.graal.python.nodes.StringLiterals.T_LBRACE;
import static com.oracle.graal.python.nodes.StringLiterals.T_LPAREN;
import static com.oracle.graal.python.nodes.StringLiterals.T_RBRACE;
import static com.oracle.graal.python.nodes.StringLiterals.T_RPAREN;

import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.ArgumentClinic;
import com.oracle.graal.python.annotations.Builtin;
import com.oracle.graal.python.annotations.Slot;
import com.oracle.graal.python.annotations.Slot.SlotKind;
import com.oracle.graal.python.annotations.Slot.SlotSignature;
import com.oracle.graal.python.builtins.CoreFunctions;
import com.oracle.graal.python.builtins.PythonBuiltinClassType;
import com.oracle.graal.python.builtins.PythonBuiltins;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.PNotImplemented;
import com.oracle.graal.python.builtins.objects.common.EconomicMapStorage;
import com.oracle.graal.python.builtins.objects.common.EmptyStorage;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.DelItemNode;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.GetItemWithHashNode;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.PopItemWithHashNode;
import com.oracle.graal.python.builtins.objects.common.HashingCollectionNodes.SetItemWithHashNode;
import com.oracle.graal.python.builtins.objects.common.HashingStorage;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes;
import com.oracle.graal.python.builtins.objects.common.HashingStorageNodes.HashingStorageGetItemWithHash;
import com.oracle.graal.python.builtins.objects.common.PHashingCollection.StorageChangedException;
import com.oracle.graal.python.builtins.objects.common.SequenceStorageNodes;
import com.oracle.graal.python.builtins.objects.dict.DictReprBuiltin.ReprOrderedDictItemsNode;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.function.PKeyword;
import com.oracle.graal.python.builtins.objects.list.PList;
import com.oracle.graal.python.builtins.objects.ordereddict.POrderedDict.ODictNode;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.builtins.objects.type.TypeNodes;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotBinaryOp.BinaryOpBuiltinNode;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotMpAssSubscript.MpAssSubscriptBuiltinNode;
import com.oracle.graal.python.builtins.objects.type.slots.TpSlotRichCompare.RichCmpBuiltinNode;
import com.oracle.graal.python.lib.IteratorExhausted;
import com.oracle.graal.python.lib.PyIterNextNode;
import com.oracle.graal.python.lib.PyObjectCallMethodObjArgs;
import com.oracle.graal.python.lib.PyObjectGetItem;
import com.oracle.graal.python.lib.PyObjectGetIter;
import com.oracle.graal.python.lib.PyObjectGetStateNode;
import com.oracle.graal.python.lib.PyObjectHashNode;
import com.oracle.graal.python.lib.PyObjectLookupAttr;
import com.oracle.graal.python.lib.PyObjectRichCompareBool;
import com.oracle.graal.python.lib.PyObjectSetItem;
import com.oracle.graal.python.lib.PySequenceContainsNode;
import com.oracle.graal.python.lib.RichCmpOp;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PGuards;
import com.oracle.graal.python.nodes.PNodeWithContext;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.object.GetClassNode;
import com.oracle.graal.python.nodes.object.GetOrCreateDictNode;
import com.oracle.graal.python.nodes.object.SetDictNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.runtime.sequence.storage.SequenceStorage;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.strings.TruffleStringBuilder;
import com.oracle.truffle.api.strings.TruffleStringBuilderUTF32;

@CoreFunctions(extendClasses = PythonBuiltinClassType.POrderedDict)
public class OrderedDictBuiltins extends PythonBuiltins {
    public static final TpSlots SLOTS = OrderedDictBuiltinsSlotsGen.SLOTS;

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return OrderedDictBuiltinsFactory.getFactories();
    }

    @Slot(value = SlotKind.tp_init, isComplex = true)
    @SlotSignature(minNumOfPositionalArgs = 1, takesVarArgs = true, takesVarKeywordArgs = true)
    @Builtin(name = "update", minNumOfPositionalArgs = 1, takesVarArgs = true, takesVarKeywordArgs = true)
    @GenerateNodeFactory
    abstract static class InitNode extends PythonBuiltinNode {
        @Specialization
        static PNone update(VirtualFrame frame, PDict self, Object[] args, PKeyword[] kwargs,
                        @Bind Node inliningTarget,
                        @Cached UpdateFromArgsNode update,
                        @Cached PRaiseNode raiseNode) {
            Object mapping = PNone.NO_VALUE;
            if (args.length == 1) {
                mapping = args[0];
            } else if (args.length > 1) {
                throw raiseNode.raise(inliningTarget, TypeError, ErrorMessages.EXPECTED_AT_MOST_D_ARGS_GOT_D, 1, args.length);
            }
            update.execute(frame, inliningTarget, self, mapping, kwargs);
            return PNone.NONE;
        }
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class SetOrderedDictItemWithHashNode extends Node {
        abstract void execute(VirtualFrame frame, Node inliningTarget, POrderedDict self, Object key, long hash, Object value);

        @Specialization
        static void setitem(VirtualFrame frame, Node inliningTarget, POrderedDict self, Object key, long hash, Object value,
                        @Cached SetItemWithHashNode setItemWithHash,
                        @Cached HashingStorageGetItemWithHash getOrderNode,
                        @Cached GetItemWithHashNode getItem,
                        @Cached InlinedConditionProfile emptyProfile,
                        @Cached InlinedBranchProfile insertedProfile,
                        @Cached InlinedBranchProfile retryProfile) {
            setItemWithHash.execute(frame, inliningTarget, self, key, hash, value);
            while (true) {
                HashingStorage storage = self.nodes.getDictStorage();
                try {
                    if (getOrderNode.execute(frame, inliningTarget, storage, key, hash, self.nodes) == null) {
                        insertedProfile.enter(inliningTarget);
                        ODictNode node = new ODictNode(key, hash);
                        EconomicMapStorage map = emptyProfile.profile(inliningTarget, storage == EmptyStorage.INSTANCE) ? EconomicMapStorage.create(1) : (EconomicMapStorage) storage;
                        HashingStorage updated = map.putKnownAbsent(key, hash, node);
                        if (updated != storage) {
                            self.nodes.setDictStorage(updated);
                        }
                        self.append(node);
                    }
                    return;
                } catch (StorageChangedException e) {
                    retryProfile.enter(inliningTarget);
                    TruffleSafepoint.poll(inliningTarget);
                    // A reentrant clear can discard the main entry as well as the order index.
                    if (getItem.execute(frame, inliningTarget, self, key, hash) == null) {
                        return;
                    }
                }
            }
        }
    }

    @Slot(value = SlotKind.mp_ass_subscript, isComplex = true)
    @GenerateNodeFactory
    abstract static class SetItemNode extends MpAssSubscriptBuiltinNode {
        // @Exclusive for truffle-interpreted-performance
        @Specialization(guards = "!isNoValue(value)")
        static void setitem(VirtualFrame frame, POrderedDict self, Object key, Object value,
                        @Bind Node inliningTarget,
                        @Exclusive @Cached PyObjectHashNode hashNode,
                        @Cached SetOrderedDictItemWithHashNode setOrderedItem) {
            long hash = hashNode.execute(frame, inliningTarget, key);
            setOrderedItem.execute(frame, inliningTarget, self, key, hash, value);
        }

        @Specialization(guards = "isNoValue(value)")
        static void delitem(VirtualFrame frame, POrderedDict self, Object key, @SuppressWarnings("unused") Object value,
                        @Bind Node inliningTarget,
                        @Exclusive @Cached PyObjectHashNode hashNode,
                        @Cached DelItemNode delItem,
                        @Cached PopItemWithHashNode removeNode,
                        @Cached PRaiseNode raiseNode) {
            long hash = hashNode.execute(frame, inliningTarget, key);
            ODictNode node = (ODictNode) removeNode.execute(frame, inliningTarget, self.nodes, key, hash);
            if (node == null) {
                throw raiseNode.raise(inliningTarget, KeyError, new Object[]{key});
            }
            self.remove(node);
            // TODO with hash
            delItem.execute(frame, inliningTarget, self, key);
        }
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class UpdateMappingNode extends PNodeWithContext {
        abstract void execute(VirtualFrame frame, Node inliningTarget, Object target, Object mapping, Object keysMethod);

        @Specialization
        static void doMerge(VirtualFrame frame, Node inliningTarget, Object target, Object mapping, Object keysMethod,
                        @Cached CallNode callKeys,
                        @Cached PyObjectGetIter getIter,
                        @Cached PyIterNextNode next,
                        @Cached PyObjectGetItem getItem,
                        @Cached PyObjectSetItem setItem) {
            Object keys = callKeys.execute(frame, keysMethod);
            Object iterator = getIter.execute(frame, inliningTarget, keys);
            int loopCount = 0;
            try {
                while (true) {
                    TruffleSafepoint.poll(inliningTarget);
                    Object key;
                    try {
                        key = next.execute(frame, inliningTarget, iterator);
                    } catch (IteratorExhausted e) {
                        break;
                    }
                    if (loopCount < Integer.MAX_VALUE) {
                        loopCount++;
                    }
                    Object value = getItem.execute(frame, inliningTarget, mapping, key);
                    setItem.execute(frame, inliningTarget, target, key, value);
                }
            } finally {
                LoopNode.reportLoopCount(inliningTarget, loopCount);
            }
        }
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class UpdateFromSequenceNode extends PNodeWithContext {
        abstract void execute(VirtualFrame frame, Node inliningTarget, Object target, Object iterable);

        @Specialization
        static void doIterable(VirtualFrame frame, Node inliningTarget, Object target, Object iterable,
                        @Cached PyObjectGetIter getIter,
                        @Cached PyIterNextNode next,
                        @Cached SetItemFromSequenceNode setItemFromSequence) {
            Object iterator = getIter.execute(frame, inliningTarget, iterable);
            int loopCount = 0;
            try {
                while (true) {
                    TruffleSafepoint.poll(inliningTarget);
                    Object element;
                    try {
                        element = next.execute(frame, inliningTarget, iterator);
                    } catch (IteratorExhausted e) {
                        break;
                    }
                    if (loopCount < Integer.MAX_VALUE) {
                        loopCount++;
                    }
                    setItemFromSequence.execute(frame, inliningTarget, target, element);
                }
            } finally {
                LoopNode.reportLoopCount(inliningTarget, loopCount);
            }
        }
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class SetItemFromSequenceNode extends PNodeWithContext {
        abstract void execute(VirtualFrame frame, Node inliningTarget, Object target, Object element);

        @Specialization
        static void doGeneric(VirtualFrame frame, Node inliningTarget, Object target, Object element,
                        @Cached SequenceStorageNodes.GetItemScalarNode getItem,
                        @Cached PyObjectGetIter getIter,
                        @Cached PyIterNextNode next,
                        @Cached PyObjectSetItem setItem,
                        @Cached InlinedBranchProfile tupleProfile,
                        @Cached InlinedBranchProfile listProfile,
                        @Cached PRaiseNode raiseNode) {
            Object key, value;
            SequenceStorage storage = null;
            if (element instanceof PTuple tuple && PGuards.isBuiltinTuple(tuple)) {
                tupleProfile.enter(inliningTarget);
                storage = tuple.getSequenceStorage();
            } else if (element instanceof PList list && PGuards.isBuiltinList(list)) {
                listProfile.enter(inliningTarget);
                storage = list.getSequenceStorage();
            }
            if (storage != null) {
                int length = storage.length();
                if (length == 0) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEED_MORE_THAN_D_VALUES_TO_UNPACK, 0);
                } else if (length == 1) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEED_MORE_THAN_D_VALUES_TO_UNPACK, 1);
                } else if (length > 2) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.TOO_MANY_VALUES_TO_UNPACK, 2);
                }
                key = getItem.execute(inliningTarget, storage, 0);
                value = getItem.execute(inliningTarget, storage, 1);
            } else {
                // Acts as a profile
                Object iterator = getIter.execute(frame, inliningTarget, element);
                try {
                    key = next.execute(frame, inliningTarget, iterator);
                } catch (IteratorExhausted e) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEED_MORE_THAN_D_VALUES_TO_UNPACK, 0);
                }
                try {
                    value = next.execute(frame, inliningTarget, iterator);
                } catch (IteratorExhausted e) {
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.NEED_MORE_THAN_D_VALUES_TO_UNPACK, 1);
                }
                try {
                    next.execute(frame, inliningTarget, iterator);
                    throw raiseNode.raise(inliningTarget, ValueError, ErrorMessages.TOO_MANY_VALUES_TO_UNPACK, 2);
                } catch (IteratorExhausted e) {
                    // Expected
                }
            }
            setItem.execute(frame, inliningTarget, target, key, value);
        }
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class UpdateFromArgsNode extends Node {
        final void execute(VirtualFrame frame, Node inliningTarget, Object self, Object mapping) {
            execute(frame, inliningTarget, self, mapping, PKeyword.EMPTY_KEYWORDS);
        }

        abstract void execute(VirtualFrame frame, Node inliningTarget, Object self, Object mapping, PKeyword[] kwargs);

        @Specialization
        static void update(VirtualFrame frame, Node inliningTarget, Object self, Object mapping, PKeyword[] kwargs,
                        @Cached PyObjectLookupAttr lookupKeys,
                        @Cached UpdateMappingNode updateMapping,
                        @Cached UpdateFromSequenceNode updateFromSequence,
                        @Cached PyObjectSetItem setItem,
                        @Cached HashingStorageNodes.HashingStorageGetIterator getIterator,
                        @Cached HashingStorageNodes.HashingStorageIteratorNext iteratorNext,
                        @Cached HashingStorageNodes.HashingStorageIteratorKey iteratorKey,
                        @Cached HashingStorageNodes.HashingStorageIteratorValue iteratorValue,
                        @Cached HashingStorageNodes.HashingStorageLen lenNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached InlinedConditionProfile builtinDictProfile) {
            if (mapping != PNone.NO_VALUE) {
                if (builtinDictProfile.profile(inliningTarget, mapping instanceof PDict dict && PGuards.isBuiltinDict(dict))) {
                    PDict dict = (PDict) mapping;
                    HashingStorage storage = dict.getDictStorage();
                    int initialSize = lenNode.execute(inliningTarget, storage);
                    HashingStorageNodes.HashingStorageIterator iterator = getIterator.execute(inliningTarget, storage);
                    int loopCount = 0;
                    try {
                        while (iteratorNext.execute(inliningTarget, storage, iterator)) {
                            TruffleSafepoint.poll(inliningTarget);
                            if (loopCount < Integer.MAX_VALUE) {
                                loopCount++;
                            }
                            Object key = iteratorKey.execute(inliningTarget, storage, iterator);
                            Object value = iteratorValue.execute(inliningTarget, storage, iterator);
                            setItem.execute(frame, inliningTarget, self, key, value);
                            if (initialSize != lenNode.execute(inliningTarget, storage)) {
                                throw raiseNode.raise(inliningTarget, RuntimeError, ErrorMessages.MUTATED_DURING_UPDATE, "dict");
                            }
                        }
                    } finally {
                        LoopNode.reportLoopCount(inliningTarget, loopCount);
                    }
                } else {
                    Object keysAttribute = lookupKeys.execute(frame, inliningTarget, mapping, T_KEYS);
                    if (keysAttribute != PNone.NO_VALUE) {
                        updateMapping.execute(frame, inliningTarget, self, mapping, keysAttribute);
                    } else {
                        updateFromSequence.execute(frame, inliningTarget, self, mapping);
                    }
                }
            }
            for (PKeyword keyword : kwargs) {
                setItem.execute(frame, inliningTarget, self, keyword.getName(), keyword.getValue());
            }
            LoopNode.reportLoopCount(inliningTarget, kwargs.length);
        }
    }

    @Slot(value = SlotKind.nb_or, isComplex = true)
    @GenerateNodeFactory
    abstract static class OrNode extends BinaryOpBuiltinNode {
        @Specialization
        static Object or(VirtualFrame frame, POrderedDict left, PDict right,
                        @Bind Node inliningTarget,
                        @Shared @Cached GetClassNode getClassNode,
                        @Shared @Cached CallNode callNode,
                        @Shared @Cached UpdateFromArgsNode update) {
            Object newDict = callNode.execute(frame, getClassNode.execute(inliningTarget, left), left);
            update.execute(frame, inliningTarget, newDict, right);
            return newDict;
        }

        @Specialization
        static Object or(VirtualFrame frame, PDict left, POrderedDict right,
                        @Bind Node inliningTarget,
                        @Shared @Cached GetClassNode getClassNode,
                        @Shared @Cached CallNode callNode,
                        @Shared @Cached UpdateFromArgsNode update) {
            Object newDict = callNode.execute(frame, getClassNode.execute(inliningTarget, right), left);
            update.execute(frame, inliningTarget, newDict, right);
            return newDict;
        }

        @Fallback
        @SuppressWarnings("unused")
        static Object or(Object self, Object other) {
            return PNotImplemented.NOT_IMPLEMENTED;
        }
    }

    @Slot(value = SlotKind.nb_inplace_or, isComplex = true)
    @GenerateNodeFactory
    abstract static class IOrNode extends PythonBinaryBuiltinNode {
        @Specialization
        static Object or(VirtualFrame frame, POrderedDict self, Object other,
                        @Bind Node inliningTarget,
                        @Cached UpdateFromArgsNode update) {
            update.execute(frame, inliningTarget, self, other);
            return self;
        }
    }

    @Builtin(name = J___REDUCE__, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ReduceNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object reduce(VirtualFrame frame, POrderedDict self,
                        @Bind Node inliningTarget,
                        @Cached GetClassNode getClassNode,
                        @Cached PyObjectGetStateNode getStateNode,
                        @Cached PyObjectCallMethodObjArgs callMethod,
                        @Cached PyObjectGetIter getIter,
                        @Bind PythonLanguage language) {
            Object type = getClassNode.execute(inliningTarget, self);
            Object state = getStateNode.execute(frame, inliningTarget, self);
            Object args = PFactory.createEmptyTuple(language);
            // Might be overridden
            Object items = callMethod.execute(frame, inliningTarget, self, T_ITEMS);
            Object itemsIter = getIter.execute(frame, inliningTarget, items);
            return PFactory.createTuple(language, new Object[]{type, args, state, PNone.NONE, itemsIter});
        }
    }

    @Builtin(name = "setdefault", minNumOfPositionalArgs = 2, parameterNames = {"$self", "key", "default"})
    @ArgumentClinic(name = "default", defaultValue = "PNone.NONE")
    @GenerateNodeFactory
    abstract static class SetDefaultNode extends PythonTernaryClinicBuiltinNode {
        @Specialization
        static Object setdefault(VirtualFrame frame, POrderedDict self, Object key, Object defaultValue,
                        @Bind Node inliningTarget,
                        @Cached PySequenceContainsNode containsNode,
                        @Cached PyObjectGetItem getItem,
                        @Cached PyObjectSetItem setItem) {
            // Defensive implementation because the sequence methods might be overridden
            if (containsNode.execute(frame, inliningTarget, self, key)) {
                return getItem.execute(frame, inliningTarget, self, key);
            } else {
                setItem.execute(frame, inliningTarget, self, key, defaultValue);
                return defaultValue;
            }
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return OrderedDictBuiltinsClinicProviders.SetDefaultNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "pop", minNumOfPositionalArgs = 2, parameterNames = {"$self", "key", "default"})
    @GenerateNodeFactory
    abstract static class PopNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object pop(VirtualFrame frame, POrderedDict self, Object key, Object defaultValue,
                        @Bind Node inliningTarget,
                        @Cached PyObjectHashNode hashNode,
                        @Cached PopItemWithHashNode removeNode,
                        @Cached PRaiseNode raiseNode) {
            long hash = hashNode.execute(frame, inliningTarget, key);
            Object value = null;
            if (self.first != null) {
                ODictNode node = (ODictNode) removeNode.execute(frame, inliningTarget, self.nodes, key, hash);
                if (node != null) {
                    self.remove(node);
                    value = removeNode.execute(frame, inliningTarget, self, key, hash);
                }
            }
            if (value != null) {
                return value;
            } else if (defaultValue != PNone.NO_VALUE) {
                return defaultValue;
            } else {
                throw raiseNode.raise(inliningTarget, KeyError, new Object[]{key});
            }
        }
    }

    @Builtin(name = "popitem", minNumOfPositionalArgs = 1, parameterNames = {"$self", "last"})
    @ArgumentClinic(name = "last", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "true")
    @GenerateNodeFactory
    abstract static class PopItemNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static Object popitem(VirtualFrame frame, POrderedDict self, boolean last,
                        @Bind Node inliningTarget,
                        @Cached PopItemWithHashNode removeNode,
                        @Bind PythonLanguage language,
                        @Cached PRaiseNode raise) {
            ODictNode node = last ? self.last : self.first;
            if (node == null) {
                throw raise.raise(inliningTarget, KeyError, ErrorMessages.IS_EMPTY, "dictionary");
            }
            self.remove(node);
            removeNode.execute(frame, inliningTarget, self.nodes, node.key, node.hash);
            Object value = removeNode.execute(frame, inliningTarget, self, node.key, node.hash);
            if (value == null) {
                throw raise.raise(inliningTarget, KeyError, new Object[]{node.key});
            }
            return PFactory.createTuple(language, new Object[]{node.key, value});
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return OrderedDictBuiltinsClinicProviders.PopItemNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "copy", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class CopyNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object copy(VirtualFrame frame, POrderedDict self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached GetClassNode getClassNode,
                        @Cached TypeNodes.IsSameTypeNode isSameTypeNode,
                        @Cached TypeNodes.GetInstanceShape getInstanceShape,
                        @Cached CallNode callNode,
                        @Cached HashingStorageNodes.HashingStorageLen lenNode,
                        @Cached PyObjectHashNode hashNode,
                        @Cached GetItemWithHashNode getItemWithHash,
                        @Cached SetOrderedDictItemWithHashNode setOrderedItem,
                        @Cached PyObjectGetItem pyGetItem,
                        @Cached PyObjectSetItem pySetItem,
                        @Cached InlinedConditionProfile exactProfile,
                        @Cached PRaiseNode raiseNode) {
            Object type = getClassNode.execute(inliningTarget, self);
            if (exactProfile.profile(inliningTarget, isSameTypeNode.execute(inliningTarget, PythonBuiltinClassType.POrderedDict, type))) {
                POrderedDict copy = PFactory.createOrderedDict(language, type, getInstanceShape.execute(type));
                long savedState = self.state;
                int savedSize = lenNode.execute(inliningTarget, self.getDictStorage());
                for (ODictNode node = self.first; node != null; node = node.next) {
                    Object key = node.key;
                    long hash = hashNode.execute(frame, inliningTarget, key);
                    Object value = getItemWithHash.execute(frame, inliningTarget, self, key, hash);
                    if (value == null) {
                        throw raiseNode.raise(inliningTarget, KeyError, new Object[]{key});
                    }
                    checkUnchanged(inliningTarget, self, savedState, savedSize, lenNode, raiseNode);
                    setOrderedItem.execute(frame, inliningTarget, copy, key, hash, value);
                    checkUnchanged(inliningTarget, self, savedState, savedSize, lenNode, raiseNode);
                }
                return copy;
            } else {
                Object copy = callNode.execute(frame, type);
                long savedState = self.state;
                int savedSize = lenNode.execute(inliningTarget, self.getDictStorage());
                for (ODictNode node = self.first; node != null; node = node.next) {
                    Object key = node.key;
                    Object value = pyGetItem.execute(frame, inliningTarget, self, key);
                    checkUnchanged(inliningTarget, self, savedState, savedSize, lenNode, raiseNode);
                    pySetItem.execute(frame, inliningTarget, copy, key, value);
                    checkUnchanged(inliningTarget, self, savedState, savedSize, lenNode, raiseNode);
                }
                return copy;
            }
        }

        private static void checkUnchanged(Node inliningTarget, POrderedDict self, long savedState, int savedSize,
                        HashingStorageNodes.HashingStorageLen lenNode, PRaiseNode raiseNode) {
            if (self.state != savedState) {
                throw raiseNode.raise(inliningTarget, RuntimeError, POrderedDict.T_ODICT_MUTATED_DURING_ITERATION);
            }
            if (lenNode.execute(inliningTarget, self.getDictStorage()) != savedSize) {
                throw raiseNode.raise(inliningTarget, RuntimeError, ErrorMessages.CHANGED_SIZE_DURING_ITERATION, "OrderedDict");
            }
        }
    }

    @Builtin(name = "clear", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ClearNode extends PythonUnaryBuiltinNode {
        @Specialization
        static PNone clear(POrderedDict self,
                        @Bind Node inliningTarget,
                        @Cached HashingStorageNodes.HashingStorageClear clearNode) {
            HashingStorage storage = clearNode.execute(inliningTarget, self.getDictStorage());
            self.setDictStorage(storage);
            self.clearNodes();
            return PNone.NONE;
        }
    }

    @Builtin(name = "move_to_end", minNumOfPositionalArgs = 2, parameterNames = {"$self", "key", "last"})
    @ArgumentClinic(name = "last", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "true")
    @GenerateNodeFactory
    abstract static class MoveToEndNode extends PythonTernaryClinicBuiltinNode {
        @Specialization
        static PNone move(VirtualFrame frame, POrderedDict self, Object key, boolean last,
                        @Bind Node inliningTarget,
                        @Cached PyObjectHashNode hashNode,
                        @Cached GetItemWithHashNode getNode,
                        @Cached PRaiseNode raiseNode) {
            if (self.first == null) {
                // Empty
                throw raiseNode.raise(inliningTarget, KeyError, new Object[]{key});
            }
            if ((last ? self.last : self.first).key != key) {
                long hash = hashNode.execute(frame, inliningTarget, key);
                ODictNode node = (ODictNode) getNode.execute(frame, inliningTarget, self.nodes, key, hash);
                if (node == null) {
                    throw raiseNode.raise(inliningTarget, KeyError, new Object[]{key});
                }
                if (last) {
                    if (self.last != node) {
                        self.remove(node);
                        self.append(node);
                    }
                } else {
                    if (self.first != node) {
                        self.remove(node);
                        self.prepend(node);
                    }
                }
            }
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return OrderedDictBuiltinsClinicProviders.MoveToEndNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = J_KEYS, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class KeysNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object keys(POrderedDict self,
                        @Bind PythonLanguage language) {
            return PFactory.createOrderedDictKeys(language, self);
        }
    }

    @Builtin(name = J_VALUES, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ValuesNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object values(POrderedDict self,
                        @Bind PythonLanguage language) {
            return PFactory.createOrderedDictValues(language, self);
        }
    }

    @Builtin(name = J_ITEMS, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ItemsNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object items(POrderedDict self,
                        @Bind PythonLanguage language) {
            return PFactory.createOrderedDictItems(language, self);
        }
    }

    @Slot(value = SlotKind.tp_iter, isComplex = true)
    @GenerateNodeFactory
    abstract static class IterNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object iter(POrderedDict self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached HashingStorageNodes.HashingStorageLen lenNode) {
            POrderedDictIterator it = PFactory.createOrderedDictIterator(language, self, POrderedDictIterator.IteratorType.KEYS, false);
            it.size = lenNode.execute(inliningTarget, self.getDictStorage());
            return it;
        }
    }

    @Builtin(name = J___REVERSED__, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class ReversedNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object iter(POrderedDict self,
                        @Bind Node inliningTarget,
                        @Bind PythonLanguage language,
                        @Cached HashingStorageNodes.HashingStorageLen lenNode) {
            POrderedDictIterator it = PFactory.createOrderedDictIterator(language, self, POrderedDictIterator.IteratorType.KEYS, true);
            it.size = lenNode.execute(inliningTarget, self.getDictStorage());
            return it;
        }
    }

    @Slot(value = SlotKind.tp_repr, isComplex = true)
    @GenerateNodeFactory
    abstract static class ReprNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object repr(VirtualFrame frame, POrderedDict self,
                        @Bind Node inliningTarget,
                        @Cached GetClassNode getClassNode,
                        @Cached TypeNodes.GetNameNode getNameNode,
                        @Cached HashingStorageNodes.HashingStorageLen lenNode,
                        @Cached TruffleStringBuilder.AppendStringNode appendStringNode,
                        @Cached TruffleStringBuilder.ToStringNode toStringNode,
                        @Cached ReprOrderedDictItemsNode reprDictItems) {
            TruffleString typeName = getNameNode.execute(inliningTarget, getClassNode.execute(inliningTarget, self));
            if (lenNode.execute(inliningTarget, self.getDictStorage()) == 0) {
                TruffleStringBuilderUTF32 builder = TruffleStringBuilder.createUTF32();
                appendStringNode.execute(builder, typeName);
                appendStringNode.execute(builder, T_EMPTY_PARENS);
                return toStringNode.execute(builder);
            }
            PythonContext context = PythonContext.get(inliningTarget);
            if (!context.reprEnter(self)) {
                return T_ELLIPSIS;
            }
            try {
                TruffleStringBuilderUTF32 builder = TruffleStringBuilder.createUTF32();
                appendStringNode.execute(builder, typeName);
                appendStringNode.execute(builder, T_LPAREN);
                appendStringNode.execute(builder, T_LBRACE);
                reprDictItems.execute(frame, self, builder);
                appendStringNode.execute(builder, T_RBRACE);
                appendStringNode.execute(builder, T_RPAREN);
                return toStringNode.execute(builder);
            } finally {
                context.reprLeave(self);
            }
        }
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class EqHelperNode extends Node {
        abstract boolean execute(VirtualFrame frame, Node inliningTarget, POrderedDict self, PDict other);

        @Specialization
        static boolean cmp(VirtualFrame frame, Node inliningTarget, POrderedDict self, POrderedDict other,
                        @Shared @Cached HashingStorageNodes.HashingStorageEq dictEqNode,
                        @Cached PyObjectRichCompareBool eqNode,
                        @Cached PRaiseNode raiseNode) {
            if (!dictEqNode.execute(frame, inliningTarget, self, other)) {
                return false;
            }
            long lstate = self.state;
            long rstate = other.state;
            ODictNode lnode = self.first;
            ODictNode rnode = other.first;
            int count = 0;
            try {
                while (true) {
                    if (lnode == null && rnode == null) {
                        return true;
                    }
                    if (lnode == null || rnode == null) {
                        return false;
                    }
                    TruffleSafepoint.poll(inliningTarget);
                    count++;
                    boolean res = eqNode.executeEq(frame, inliningTarget, lnode.key, rnode.key);
                    if (self.state != lstate || other.state != rstate) {
                        throw raiseNode.raise(inliningTarget, RuntimeError, POrderedDict.T_ODICT_MUTATED_DURING_ITERATION);
                    }
                    if (!res) {
                        return false;
                    }
                    lnode = lnode.next;
                    rnode = rnode.next;
                }
            } finally {
                LoopNode.reportLoopCount(inliningTarget, count);
            }
        }

        @Fallback
        static boolean cmp(VirtualFrame frame, Node inliningTarget, POrderedDict self, PDict other,
                        @Shared @Cached HashingStorageNodes.HashingStorageEq dictEqNode) {
            return dictEqNode.execute(frame, inliningTarget, self, other);
        }
    }

    @Slot(value = SlotKind.tp_richcompare, isComplex = true)
    @GenerateNodeFactory
    abstract static class EqNode extends RichCmpBuiltinNode {
        @Specialization(guards = "op.isEqOrNe()")
        static boolean cmp(VirtualFrame frame, POrderedDict self, PDict other, RichCmpOp op,
                        @Bind Node inliningTarget,
                        @Cached EqHelperNode eqHelperNode) {
            return eqHelperNode.execute(frame, inliningTarget, self, other) == op.isEq();
        }

        @Fallback
        @SuppressWarnings("unused")
        static Object cmp(Object self, Object other, RichCmpOp op) {
            return PNotImplemented.NOT_IMPLEMENTED;
        }
    }

    @Builtin(name = J___DICT__, minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class DictNode extends PythonBinaryBuiltinNode {
        @Specialization
        static PNone dict(Object self, PDict mapping,
                        @Bind Node inliningTarget,
                        @Cached SetDictNode setDict) {
            setDict.execute(inliningTarget, self, mapping);
            return PNone.NONE;
        }

        @Specialization(guards = "isNoValue(mapping)")
        static Object dict(Object self, @SuppressWarnings("unused") PNone mapping,
                        @Bind Node inliningTarget,
                        @Cached GetOrCreateDictNode getDict) {
            return getDict.execute(inliningTarget, self);
        }

        @Specialization(guards = {"!isNoValue(mapping)", "!isDict(mapping)"})
        static PNone dict(@SuppressWarnings("unused") Object self, Object mapping,
                        @Bind Node inliningTarget) {
            throw PRaiseNode.raiseStatic(inliningTarget, TypeError, ErrorMessages.DICT_MUST_BE_SET_TO_DICT, mapping);
        }
    }

    @Builtin(name = J___SIZEOF__, minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class SizeOfNode extends PythonUnaryBuiltinNode {
        @Specialization
        @TruffleBoundary
        static int sizeof(POrderedDict self) {
            // The constants are made up
            return 300 + self.getNodeCount() * 32;
        }
    }
}
