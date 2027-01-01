/*
 * Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.builtins.objects.code;

import static com.oracle.graal.python.util.PythonUtils.toInternedTruffleStringUncached;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import com.oracle.graal.python.PythonLanguage;
import com.oracle.graal.python.annotations.Nullable;
import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.bytes.PBytes;
import com.oracle.graal.python.builtins.objects.function.Signature;
import com.oracle.graal.python.builtins.objects.object.PythonBuiltinObject;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.nodes.bytecode_dsl.BytecodeDSLCodeUnit;
import com.oracle.graal.python.nodes.bytecode_dsl.PBytecodeDSLRootNode;
import com.oracle.graal.python.nodes.object.IsForeignObjectNode;
import com.oracle.graal.python.runtime.GilNode;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.graal.python.runtime.sequence.storage.BoolSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.DoubleSequenceStorage;
import com.oracle.graal.python.runtime.sequence.storage.LongSequenceStorage;
import com.oracle.graal.python.util.PythonUtils;
import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.library.ExportLibrary;
import com.oracle.truffle.api.library.ExportMessage;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.object.Shape;
import com.oracle.truffle.api.source.SourceSection;
import com.oracle.truffle.api.strings.TruffleString;

@ExportLibrary(InteropLibrary.class)
public final class PCode extends PythonBuiltinObject {
    public static final int CO_OPTIMIZED = 0x1;
    public static final int CO_NEWLOCALS = 0x2;
    public static final int CO_VARARGS = 0x4;
    public static final int CO_VARKEYWORDS = 0x8;
    public static final int CO_NESTED = 0x10;
    public static final int CO_GENERATOR = 0x20;
    public static final int CO_COROUTINE = 0x80;
    public static final int CO_ITERABLE_COROUTINE = 0x100;
    public static final int CO_ASYNC_GENERATOR = 0x200;

    /* GraalPy-specific */
    public static final int CO_GRAALPYHON_MODULE = 0x1000;

    @CompilationFinal private @Nullable PBytecodeDSLRootNode rootNode;
    private final @Nullable PBytecodeDSLRootNode outerRootNode;
    private final @Nullable BytecodeDSLCodeUnit codeUnit;
    @CompilationFinal private @Nullable RootCallTarget callTarget;
    private final Signature signature;

    // number of local variables
    private int nlocals = -1;
    // is the required stack size (including local variables)
    private int stacksize = -1;
    // is an integer encoding a number of flags for the interpreter.
    // The following flag bits are defined for co_flags: bit 0x04 is set if the function uses the
    // *arguments syntax to accept an arbitrary number of positional arguments; bit 0x08 is set if
    // the function uses the **keywords syntax to accept arbitrary keyword arguments; bit 0x20 is
    // set if the function is a generator.
    private int flags = -1;
    // tuple of constants used in the bytecode
    private Object @Nullable [] constants;
    // tuple containing the literals (builtins/globals) used by the bytecode
    private TruffleString @Nullable [] names;
    // is a tuple containing the names of the local variables (starting with the argument names)
    private TruffleString @Nullable [] varnames;
    // name of file in which this code object was created
    private @Nullable TruffleString filename;
    // name with which this code object was defined
    private @Nullable TruffleString name;
    // qualified name with which this code object was defined
    private @Nullable TruffleString qualname;

    // number of first line in Python source code
    private int firstlineno = -1;
    // is a string encoding the mapping from bytecode offsets to line numbers
    private byte @Nullable [] linetable;
    // tuple of names of free variables (referenced via a function’s closure)
    private TruffleString @Nullable [] freevars;
    // tuple of names of cell variables (referenced by containing scopes)
    private TruffleString @Nullable [] cellvars;

    public PCode(Object cls, Shape instanceShape, PBytecodeDSLRootNode rootNode, Signature signature, int nlocals,
                    int stacksize, int flags, Object @Nullable [] constants, TruffleString @Nullable [] names,
                    TruffleString @Nullable [] varnames, TruffleString @Nullable [] freevars, TruffleString @Nullable [] cellvars,
                    @Nullable TruffleString filename, @Nullable TruffleString name, @Nullable TruffleString qualname,
                    int firstlineno, byte @Nullable [] linetable) {
        super(cls, instanceShape);
        this.nlocals = nlocals;
        this.stacksize = stacksize;
        this.flags = flags;
        this.constants = constants;
        this.names = names;
        this.varnames = varnames;
        this.filename = filename;
        this.name = name;
        this.qualname = qualname;
        this.firstlineno = firstlineno;
        this.linetable = linetable;
        this.freevars = freevars;
        this.cellvars = cellvars;
        this.rootNode = rootNode;
        this.outerRootNode = null;
        this.codeUnit = rootNode != null ? rootNode.getCodeUnit() : null;
        this.signature = signature;
        assert signature != null;
    }

    public PCode(Object cls, Shape instanceShape, PBytecodeDSLRootNode outerRootNode, Signature signature,
                    BytecodeDSLCodeUnit codeUnit, @Nullable TruffleString filename) {
        super(cls, instanceShape);
        assert outerRootNode != null && codeUnit != null && signature != null;
        this.nlocals = codeUnit.varnames.length;
        this.filename = filename;
        this.name = codeUnit.name;
        this.qualname = codeUnit.qualname;
        this.rootNode = null;
        this.outerRootNode = outerRootNode;
        this.codeUnit = codeUnit;
        this.signature = signature;
    }

    private static TruffleString[] extractFreeVars(BytecodeDSLCodeUnit code) {
        return code.freevars.clone();
    }

    private static TruffleString[] extractCellVars(BytecodeDSLCodeUnit code) {
        return code.cellvars.clone();
    }

    @TruffleBoundary
    public static @Nullable TruffleString extractFileName(PBytecodeDSLRootNode rootNode) {
        SourceSection sourceSection = rootNode.getSourceSection();
        if (sourceSection == null) {
            rootNode.getRootNodes().ensureSourceInformation();
            sourceSection = rootNode.getSourceSection();
        }
        String fileName = getSourceSectionFileName(sourceSection);
        if (fileName != null) {
            return toInternedTruffleStringUncached(fileName);
        }
        return toInternedTruffleStringUncached(rootNode.getName());
    }

    @TruffleBoundary
    private static @Nullable String getSourceSectionFileName(@Nullable SourceSection src) {
        if (src == null) {
            return null;
        }
        String path = src.getSource().getPath();
        if (path == null) {
            return src.getSource().getName();
        }
        return path;
    }

    @TruffleBoundary
    private static int extractFirstLineno(BytecodeDSLCodeUnit co) {
        if ((co.flags & CO_GRAALPYHON_MODULE) != 0) {
            return co.startLine == 0 ? 0 : 1;
        }
        return co.startLine;
    }

    @TruffleBoundary
    private static TruffleString extractName(BytecodeDSLCodeUnit co) {
        return co.name;
    }

    @TruffleBoundary
    private static int extractStackSize(PBytecodeDSLRootNode rootNode) {
        return rootNode.getFrameDescriptor().getNumberOfSlots();
    }

    @TruffleBoundary
    private static TruffleString[] extractVarnames(BytecodeDSLCodeUnit code) {
        return code.varnames.clone();
    }

    private Object[] ensureConstants() {
        Object[] cachedConstants = constants;
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, cachedConstants == null)) {
            cachedConstants = new Object[requireCodeUnit().constants.length];
            constants = cachedConstants;
        }
        return cachedConstants;
    }

    @TruffleBoundary
    private Object getOrCreateConstant(int index) {
        Object[] cachedConstants = ensureConstants();
        Object constant = cachedConstants[index];
        if (constant == null) {
            constant = convertConstantToPythonSpace(index);
            cachedConstants[index] = constant;
        }
        return constant;
    }

    @TruffleBoundary
    private static TruffleString[] extractNames(BytecodeDSLCodeUnit code) {
        return code.names.clone();
    }

    @TruffleBoundary
    private static int extractFlags(BytecodeDSLCodeUnit co) {
        return co.flags;
    }

    public PBytecodeDSLRootNode getRootNode() {
        PBytecodeDSLRootNode rn = rootNode;
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, rn == null)) {
            if (CompilerDirectives.inCompiledCode() && CompilerDirectives.isPartialEvaluationConstant(this)) {
                CompilerDirectives.transferToInterpreterAndInvalidate();
            }
            rn = initializeRootNodeImpl();
        }
        return rn;
    }

    @TruffleBoundary
    private PBytecodeDSLRootNode initializeRootNodeImpl() {
        PBytecodeDSLRootNode rn = rootNode;
        if (rn == null) {
            if (outerRootNode == null || codeUnit == null) {
                throw CompilerDirectives.shouldNotReachHere("PCode must have either rootNode or outerRootNode and codeUnit");
            }
            rn = outerRootNode.getOrCreateChildRootNode(codeUnit);
            rootNode = rn;
        }
        return rn;
    }

    public Assumption getCodeStableAssumption() {
        if (codeUnit != null) {
            return codeUnit.getFunctionCodeFinalAssumption();
        }
        return getRootNode().getFunctionCodeFinalAssumption();
    }

    public TruffleString[] getFreeVars() {
        TruffleString[] vars = freevars;
        if (vars == null) {
            vars = extractFreeVars(requireCodeUnit());
            freevars = vars;
        }
        return vars;
    }

    public TruffleString[] getCellVars() {
        TruffleString[] vars = cellvars;
        if (vars == null) {
            vars = extractCellVars(requireCodeUnit());
            cellvars = vars;
        }
        return vars;
    }

    @TruffleBoundary
    public void fixCoFilename(TruffleString filenameArg) {
        filename = PythonUtils.internString(filenameArg);
        /*
         * New code objects inherit the filename from parent, so no need to eagerly construct them
         * here
         */
        if (constants != null) {
            for (Object constant : constants) {
                if (constant instanceof PCode code) {
                    code.filename = filename;
                }
            }
        }
    }

    @TruffleBoundary
    public @Nullable TruffleString getFilename() {
        if (filename == null) {
            filename = extractFileName(getRootNode());
            assert filename == null || PythonUtils.isInterned(filename);
        }
        return filename;
    }

    public int getFirstLineNo() {
        if (firstlineno == -1) {
            firstlineno = extractFirstLineno(requireCodeUnit());
        }
        return firstlineno;
    }

    @TruffleBoundary
    public int lastiToLine(int lasti) {
        if (hasCustomLinetable()) {
            return decodeLinetableLine(lasti);
        }
        PBytecodeDSLRootNode rn = getRootNode();
        BytecodeNode bytecodeNode = rn.getBytecodeNode();
        return rn.bciToLine(PBytecodeDSLRootNode.lastiToBci(lasti, bytecodeNode), bytecodeNode);
    }

    public boolean hasCustomLinetable() {
        return linetable != null && linetable.length > 0;
    }

    private static final class LinetableCursor {
        private static final int PY_CODE_LOCATION_INFO_ONE_LINE0 = 10;
        private static final int PY_CODE_LOCATION_INFO_ONE_LINE1 = 11;
        private static final int PY_CODE_LOCATION_INFO_ONE_LINE2 = 12;
        private static final int PY_CODE_LOCATION_INFO_NO_COLUMNS = 13;
        private static final int PY_CODE_LOCATION_INFO_LONG = 14;
        private static final int PY_CODE_LOCATION_INFO_NONE = 15;

        private final byte[] data;
        private int pos;
        private int computedLine;
        int startAddr;
        int endAddr;
        int line = -1;
        int endLine = -1;
        int column = -1;
        int endColumn = -1;

        LinetableCursor(byte @Nullable [] data, int firstLineno) {
            this.data = data != null ? data : PythonUtils.EMPTY_BYTE_ARRAY;
            this.computedLine = firstLineno;
        }

        private int readByte() {
            return pos < data.length ? (data[pos++] & 0xFF) : 0;
        }

        private int readVarint() {
            int read = readByte();
            int val = read & 63;
            int shift = 0;
            while ((read & 64) != 0 && pos < data.length) {
                read = readByte();
                shift += 6;
                val |= (read & 63) << shift;
            }
            return val;
        }

        private int readSignedVarint() {
            int uval = readVarint();
            return (uval & 1) != 0 ? -(uval >>> 1) : (uval >>> 1);
        }

        boolean nextEntry() {
            if (pos >= data.length) {
                return false;
            }
            int firstByte = readByte();
            int code = (firstByte >> 3) & 15;
            startAddr = endAddr;
            endAddr = startAddr + ((firstByte & 7) + 1) * 2;
            switch (code) {
                case PY_CODE_LOCATION_INFO_NONE:
                    line = endLine = column = endColumn = -1;
                    break;
                case PY_CODE_LOCATION_INFO_LONG:
                    computedLine += readSignedVarint();
                    line = computedLine;
                    endLine = line + readVarint();
                    column = readVarint() - 1;
                    endColumn = readVarint() - 1;
                    break;
                case PY_CODE_LOCATION_INFO_NO_COLUMNS:
                    computedLine += readSignedVarint();
                    line = endLine = computedLine;
                    column = endColumn = -1;
                    break;
                case PY_CODE_LOCATION_INFO_ONE_LINE0:
                case PY_CODE_LOCATION_INFO_ONE_LINE1:
                case PY_CODE_LOCATION_INFO_ONE_LINE2:
                    computedLine += code - 10;
                    line = endLine = computedLine;
                    column = readByte();
                    endColumn = readByte();
                    break;
                default:
                    int secondByte = readByte();
                    line = endLine = computedLine;
                    column = (code << 3) | (secondByte >> 4);
                    endColumn = column + (secondByte & 15);
                    break;
            }
            while (pos < data.length && (data[pos] & 0x80) == 0) {
                pos++;
            }
            return true;
        }
    }

    @TruffleBoundary
    private int decodeLinetableLine(int lasti) {
        if (lasti < 0) {
            return getFirstLineNo();
        }
        LinetableCursor cursor = new LinetableCursor(linetable, getFirstLineNo());
        while (cursor.nextEntry()) {
            if (lasti >= cursor.startAddr && lasti < cursor.endAddr) {
                return cursor.line;
            }
        }
        return -1;
    }

    @TruffleBoundary
    public List<PTuple> decodeLinetableLines(PythonLanguage language) {
        List<PTuple> result = new ArrayList<>();
        LinetableCursor cursor = new LinetableCursor(linetable, getFirstLineNo());
        if (!cursor.nextEntry()) {
            return result;
        }
        int pendingStart = cursor.startAddr;
        int pendingEnd = cursor.endAddr;
        int pendingLine = cursor.line;
        while (cursor.nextEntry()) {
            if (cursor.line == pendingLine) {
                pendingEnd = cursor.endAddr;
            } else {
                result.add(createLineRangeTuple(language, pendingStart, pendingEnd, pendingLine));
                pendingStart = cursor.startAddr;
                pendingEnd = cursor.endAddr;
                pendingLine = cursor.line;
            }
        }
        result.add(createLineRangeTuple(language, pendingStart, pendingEnd, pendingLine));
        return result;
    }

    private static PTuple createLineRangeTuple(PythonLanguage language, int start, int end, int line) {
        if (line < 0) {
            return PFactory.createTuple(language, new Object[]{start, end, PNone.NONE});
        }
        return PFactory.createTuple(language, new int[]{start, end, line});
    }

    @TruffleBoundary
    public List<PTuple> decodeLinetablePositions(PythonLanguage language, boolean noDebugRanges) {
        List<PTuple> result = new ArrayList<>();
        LinetableCursor cursor = new LinetableCursor(linetable, getFirstLineNo());
        while (cursor.nextEntry()) {
            PTuple tuple;
            if (cursor.line < 0) {
                tuple = PFactory.createTuple(language, new Object[]{PNone.NONE, PNone.NONE, PNone.NONE, PNone.NONE});
            } else if (noDebugRanges) {
                tuple = PFactory.createTuple(language, new Object[]{cursor.line, cursor.line, PNone.NONE, PNone.NONE});
            } else {
                Object endLineObj = cursor.endLine < 0 ? PNone.NONE : cursor.endLine;
                Object colObj = cursor.column < 0 ? PNone.NONE : cursor.column;
                Object endColObj = cursor.endColumn < 0 ? PNone.NONE : cursor.endColumn;
                tuple = PFactory.createTuple(language, new Object[]{cursor.line, endLineObj, colObj, endColObj});
            }
            for (int addr = cursor.startAddr; addr < cursor.endAddr; addr += 2) {
                result.add(tuple);
            }
        }
        return result;
    }

    public TruffleString getName() {
        TruffleString n = name;
        if (n == null) {
            n = extractName(requireCodeUnit());
            name = n;
        }
        return n;
    }

    public TruffleString getQualName() {
        TruffleString qn = qualname;
        if (qn == null) {
            BytecodeDSLCodeUnit co = requireCodeUnit();
            qn = co.qualname != null ? co.qualname : co.name;
            qualname = qn;
        }
        return qn;
    }

    public int getArgcount() {
        return signature.getMaxNumOfPositionalArgs();
    }

    public int getPositionalOnlyArgCount() {
        int positionalMarkIndex = signature.getPositionalOnlyArgIndex();
        return positionalMarkIndex == -1 ? 0 : positionalMarkIndex;
    }

    public int getKwonlyargcount() {
        return signature.getNumOfRequiredKeywords();
    }

    public int getNlocals() {
        if (nlocals == -1) {
            nlocals = getVarnames().length;
        }
        return nlocals;
    }

    public int getStacksize() {
        if (stacksize == -1) {
            stacksize = extractStackSize(getRootNode());
        }
        return stacksize;
    }

    public int getFlags() {
        if (flags == -1) {
            flags = extractFlags(requireCodeUnit());
        }
        return flags;
    }

    public TruffleString[] getVarnames() {
        TruffleString[] vn = varnames;
        if (vn == null) {
            vn = extractVarnames(requireCodeUnit());
            varnames = vn;
        }
        return vn;
    }

    public byte[] getCodestring(Node node) {
        return getRootNode().getCode(node);
    }

    public @Nullable BytecodeDSLCodeUnit getCodeUnit() {
        return codeUnit != null ? codeUnit : getRootNode().getCodeUnit();
    }

    private BytecodeDSLCodeUnit requireCodeUnit() {
        BytecodeDSLCodeUnit co = getCodeUnit();
        if (co == null) {
            throw CompilerDirectives.shouldNotReachHere("codeUnit should not be null");
        }
        return co;
    }

    public Object[] getConstants() {
        Object[] cachedConstants = ensureConstants();
        for (int i = 0; i < cachedConstants.length; i++) {
            getOrCreateConstant(i);
        }
        return cachedConstants;
    }

    public PCode getOrCreateChildCode(int index, BytecodeDSLCodeUnit codeUnit) {
        Object[] cachedConstants = ensureConstants();
        PCode code = (PCode) cachedConstants[index];
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, code == null)) {
            code = createCode(codeUnit);
            cachedConstants[index] = code;
        }
        return code;
    }

    @TruffleBoundary
    private PCode createCode(BytecodeDSLCodeUnit childCodeUnit) {
        PBytecodeDSLRootNode enclosingRoot = getRootNode();
        PythonLanguage language = enclosingRoot.getLanguage();
        return PFactory.createLazyChildCode(language, enclosingRoot, childCodeUnit.computeSignature(), childCodeUnit, getFilename());
    }

    @TruffleBoundary
    private Object convertConstantToPythonSpace(int index) {
        Object o = requireCodeUnit().constants[index];
        PythonLanguage language = PythonLanguage.get(null);
        if (o instanceof BytecodeDSLCodeUnit code) {
            return getOrCreateChildCode(index, code);
        } else if (o instanceof BigInteger) {
            return PFactory.createInt(language, (BigInteger) o);
        } else if (o instanceof int[]) {
            return PFactory.createTuple(language, (int[]) o);
        } else if (o instanceof long[]) {
            return PFactory.createTuple(language, new LongSequenceStorage((long[]) o));
        } else if (o instanceof double[]) {
            return PFactory.createTuple(language, new DoubleSequenceStorage((double[]) o));
        } else if (o instanceof boolean[]) {
            return PFactory.createTuple(language, new BoolSequenceStorage((boolean[]) o));
        } else if (o instanceof byte[]) {
            return PFactory.createBytes(language, (byte[]) o);
        } else if (o instanceof TruffleString string) {
            return PythonUtils.internString(string);
        } else if (o instanceof TruffleString[] strings) {
            Object[] array = new Object[strings.length];
            System.arraycopy(strings, 0, array, 0, strings.length);
            return PFactory.createTuple(language, array);
        } else if (o instanceof Object[] objects) {
            return PFactory.createTuple(language, objects.clone());
        }
        // Ensure no conversion is missing
        assert !IsForeignObjectNode.executeUncached(o) : o;
        return o;
    }

    public TruffleString[] getNames() {
        TruffleString[] n = names;
        if (n == null) {
            n = extractNames(requireCodeUnit());
            names = n;
        }
        return n;
    }

    public byte @Nullable [] getLinetable() {
        return linetable;
    }

    public boolean isGenerator() {
        return (getFlags() & CO_GENERATOR) > 0;
    }

    public static boolean isModule(int flags) {
        return (flags & CO_GRAALPYHON_MODULE) > 0;
    }

    static boolean takesVarArgs(int flags) {
        return (flags & CO_VARARGS) > 0;
    }

    static boolean takesVarKeywordArgs(int flags) {
        return (flags & CO_VARKEYWORDS) > 0;
    }

    public boolean takesVarArgs() {
        return PCode.takesVarArgs(getFlags());
    }

    public boolean takesVarKeywordArgs() {
        return PCode.takesVarKeywordArgs(getFlags());
    }

    public Signature getSignature() {
        return signature;
    }

    public RootCallTarget getRootCallTarget() {
        RootCallTarget ct = callTarget;
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, ct == null)) {
            if (CompilerDirectives.inCompiledCode() && CompilerDirectives.isPartialEvaluationConstant(this)) {
                CompilerDirectives.transferToInterpreterAndInvalidate();
            }
            ct = initializeCallTargetImpl();
        }
        return ct;
    }

    public void initializeCallTarget() {
        getRootCallTarget();
    }

    @TruffleBoundary
    private RootCallTarget initializeCallTargetImpl() {
        RootCallTarget ct = callTarget;
        if (ct == null) {
            ct = getRootNode().getCallTarget();
            callTarget = ct;
        }
        return ct;
    }

    @ExportMessage
    public SourceSection getSourceLocation(@Exclusive @Cached GilNode gil) throws UnsupportedMessageException {
        boolean mustRelease = gil.acquire();
        try {
            SourceSection result = readSourceLocation();
            if (result != null) {
                return result;
            } else {
                throw UnsupportedMessageException.create();
            }
        } finally {
            gil.release(mustRelease);
        }
    }

    @TruffleBoundary
    private @Nullable SourceSection readSourceLocation() {
        return getRootNode().getSourceSection();
    }

    @ExportMessage
    public boolean hasSourceLocation(@Exclusive @Cached GilNode gil) {
        boolean mustRelease = gil.acquire();
        try {
            return readSourceLocation() != null;
        } finally {
            gil.release(mustRelease);
        }
    }

    @Override
    @TruffleBoundary
    public String toString() {
        String codeName = this.getName() == null ? "None" : this.getName().toJavaStringUncached();
        /*
         * This might be called without an active context (i.e. when dumping graphs), we cannot use
         * getFilename
         */
        TruffleString fn = filename;
        PBytecodeDSLRootNode rn = rootNode;
        String codeFilename = fn != null ? fn.toJavaStringUncached() : (rn != null ? getSourceSectionFileName(rn.getSourceSection()) : null);
        if (codeFilename == null) {
            codeFilename = "None";
        }
        int codeFirstLineNo = this.getFirstLineNo() == 0 ? -1 : this.getFirstLineNo();
        return String.format("<code object %s, file \"%s\", line %d>", codeName, codeFilename, codeFirstLineNo);
    }

    @TruffleBoundary
    public String toDisassembledString(boolean quickened) {
        PBytecodeDSLRootNode rn = getRootNode();
        return rn.getCodeUnit().toString(quickened, rn);
    }

    private static PTuple createTuple(PythonLanguage language, Object @Nullable [] array) {
        Object[] data = array;
        if (data == null) {
            data = PythonUtils.EMPTY_OBJECT_ARRAY;
        }
        return PFactory.createTuple(language, data);
    }

    private static PBytes createBytes(byte @Nullable [] array, PythonLanguage language) {
        byte[] bytes = array;
        if (bytes == null) {
            bytes = PythonUtils.EMPTY_BYTE_ARRAY;
        }
        return PFactory.createBytes(language, bytes);
    }

    public TruffleString co_name() {
        TruffleString codeName = this.getName();
        assert codeName != null : "PCode.co_name cannot be null!";
        return codeName;
    }

    public TruffleString co_qualname() {
        TruffleString qualName = this.getQualName();
        assert qualName != null : "PCode.co_qualname cannot be null!";
        return qualName;
    }

    public TruffleString co_filename() {
        TruffleString fName = this.getFilename();
        if (fName == null) {
            throw CompilerDirectives.shouldNotReachHere("PCode.co_filename cannot be null");
        }
        return fName;
    }

    public PBytes co_code(PythonLanguage language, Node node) {
        return createBytes(this.getCodestring(node), language);
    }

    public PTuple co_consts(PythonLanguage language) {
        return createTuple(language, this.getConstants());
    }

    public PTuple co_names(PythonLanguage language) {
        return createTuple(language, this.getNames());
    }

    public PTuple co_varnames(PythonLanguage language) {
        return createTuple(language, this.getVarnames());
    }

    public PTuple co_freevars(PythonLanguage language) {
        return createTuple(language, this.getFreeVars());
    }

    public PTuple co_cellvars(PythonLanguage language) {
        return createTuple(language, this.getCellVars());
    }

    public int co_argcount() {
        return this.getArgcount();
    }

    public int co_posonlyargcount() {
        return this.getPositionalOnlyArgCount();
    }

    public int co_kwonlyargcount() {
        return this.getKwonlyargcount();
    }

    public int co_nlocals() {
        return this.getNlocals();
    }

    public int co_flags() {
        return this.getFlags();
    }

    public int co_firstlineno() {
        return this.getFirstLineNo();
    }

    public int co_stacksize() {
        return this.getStacksize();
    }
}
