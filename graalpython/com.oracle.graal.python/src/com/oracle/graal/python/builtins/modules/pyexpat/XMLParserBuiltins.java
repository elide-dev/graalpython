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
package com.oracle.graal.python.builtins.modules.pyexpat;

import static com.oracle.graal.python.nodes.BuiltinNames.T_DECODE;
import static com.oracle.graal.python.nodes.StringLiterals.T_EMPTY_STRING;
import static com.oracle.graal.python.nodes.StringLiterals.T_READ;
import static com.oracle.graal.python.nodes.StringLiterals.T_REPLACE;
import static com.oracle.graal.python.util.PythonUtils.EMPTY_BYTE_ARRAY;
import static com.oracle.graal.python.util.PythonUtils.EMPTY_OBJECT_ARRAY;
import static com.oracle.graal.python.util.PythonUtils.TS_ENCODING;
import static com.oracle.graal.python.util.PythonUtils.toTruffleStringUncached;
import static com.oracle.graal.python.util.PythonUtils.tsLiteral;

import java.io.CharArrayReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.Attributes2;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.EntityResolver2;
import org.xml.sax.helpers.DefaultHandler;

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
import com.oracle.graal.python.builtins.objects.buffer.PythonBufferAccessLibrary;
import com.oracle.graal.python.builtins.objects.bytes.PBytes;
import com.oracle.graal.python.builtins.objects.bytes.PBytesLike;
import com.oracle.graal.python.builtins.objects.dict.PDict;
import com.oracle.graal.python.builtins.objects.exception.PBaseException;
import com.oracle.graal.python.builtins.objects.ints.PInt;
import com.oracle.graal.python.builtins.objects.tuple.PTuple;
import com.oracle.graal.python.builtins.objects.type.TpSlots;
import com.oracle.graal.python.lib.PyBufferRelease;
import com.oracle.graal.python.lib.PyDictSetDefault;
import com.oracle.graal.python.lib.PyLongAsLongNode;
import com.oracle.graal.python.lib.PyLongCheckNode;
import com.oracle.graal.python.lib.PyNumberIndexNode;
import com.oracle.graal.python.lib.PyObjectCallMethodObjArgs;
import com.oracle.graal.python.lib.PyObjectGetBuffer;
import com.oracle.graal.python.lib.PyObjectIsTrueNode;
import com.oracle.graal.python.lib.PyObjectLookupAttr;
import com.oracle.graal.python.lib.PyUnicodeCheckNode;
import com.oracle.graal.python.nodes.ErrorMessages;
import com.oracle.graal.python.nodes.PRaiseNode;
import com.oracle.graal.python.nodes.call.CallNode;
import com.oracle.graal.python.nodes.function.PythonBuiltinBaseNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonBinaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonTernaryClinicBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.PythonUnaryBuiltinNode;
import com.oracle.graal.python.nodes.function.builtins.clinic.ArgumentClinicProvider;
import com.oracle.graal.python.nodes.util.CastToJavaUnsignedLongNode;
import com.oracle.graal.python.nodes.util.CastToTruffleStringNode;
import com.oracle.graal.python.runtime.ExecutionContext.BoundaryCallContext;
import com.oracle.graal.python.runtime.IndirectCallData.BoundaryCallData;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.runtime.exception.PException;
import com.oracle.graal.python.runtime.object.PFactory;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.strings.InternalByteArray;
import com.oracle.truffle.api.strings.TruffleString;

@CoreFunctions(extendClasses = PythonBuiltinClassType.XMLParser)
public final class XMLParserBuiltins extends PythonBuiltins {
    public static final TpSlots SLOTS = XMLParserBuiltinsSlotsGen.SLOTS;

    /*
     * JAXP exposes entity-expansion protection through separate per-parser properties. The matching jdk.xml.* system
     * properties are read once into static limit values so stricter process-wide limits remain effective without
     * re-reading properties for every parse. The SAX feature URIs below disable external entity and DTD loading where
     * the selected SAX implementation supports them.
     */
    private static final int ENTITY_EXPANSION_LIMIT = 1_000_000;
    private static final int TOTAL_ENTITY_SIZE_LIMIT = 1_000_000;
    private static final int ENTITY_REPLACEMENT_LIMIT = 1_000_000;
    private static final int PARSE_FILE_CHUNK_SIZE = 2048;
    private static final int EXPAT_CONVERT_BYTES = 1024;
    private static final String JDK_ENTITY_EXPANSION_LIMIT_PROPERTY = "jdk.xml.entityExpansionLimit";
    private static final String JDK_TOTAL_ENTITY_SIZE_LIMIT_PROPERTY = "jdk.xml.totalEntitySizeLimit";
    private static final String JDK_ENTITY_REPLACEMENT_LIMIT_PROPERTY = "jdk.xml.entityReplacementLimit";
    private static final String JAXP_ENTITY_EXPANSION_LIMIT = "http://www.oracle.com/xml/jaxp/properties/entityExpansionLimit";
    private static final String JAXP_TOTAL_ENTITY_SIZE_LIMIT = "http://www.oracle.com/xml/jaxp/properties/totalEntitySizeLimit";
    private static final String JAXP_ENTITY_REPLACEMENT_LIMIT = "http://www.oracle.com/xml/jaxp/properties/entityReplacementLimit";
    private static final String ENTITY_EXPANSION_LIMIT_VALUE = getParserLimit(JDK_ENTITY_EXPANSION_LIMIT_PROPERTY, ENTITY_EXPANSION_LIMIT);
    private static final String TOTAL_ENTITY_SIZE_LIMIT_VALUE = getParserLimit(JDK_TOTAL_ENTITY_SIZE_LIMIT_PROPERTY, TOTAL_ENTITY_SIZE_LIMIT);
    private static final String ENTITY_REPLACEMENT_LIMIT_VALUE = getParserLimit(JDK_ENTITY_REPLACEMENT_LIMIT_PROPERTY, ENTITY_REPLACEMENT_LIMIT);
    private static final String SAX_EXTERNAL_GENERAL_ENTITIES = "http://xml.org/sax/features/external-general-entities";
    private static final String SAX_EXTERNAL_PARAMETER_ENTITIES = "http://xml.org/sax/features/external-parameter-entities";
    private static final String SAX_LOAD_EXTERNAL_DTD = "http://apache.org/xml/features/nonvalidating/load-external-dtd";

    private static final String EXT_ENTITY_PREFIX = "<graalpy-ext>" + XMLFeed.MARK_STRING;
    private static final String EXT_ENTITY_SUFFIX = XMLFeed.MARK_STRING + "</graalpy-ext>";
    private static final String EXT_DTD_ROOT = "graalpy-dtd";
    private static final String EXT_DTD_PREFIX = "<!DOCTYPE " + EXT_DTD_ROOT + " [\n";
    private static final String EXT_DTD_SUFFIX = "\n]><" + EXT_DTD_ROOT + "/>";

    private static final TruffleString T_MULTI_BYTE_ENCODINGS_NOT_SUPPORTED = tsLiteral("multi-byte encodings are not supported");
    private static final TruffleString T_CANT_CHANGE_FEATURE_ONCE_PARSING = tsLiteral("cannot change setting once parsing has begun");
    private static final TruffleString T_ARG_MUST_HAVE_READ_ATTR = tsLiteral("argument must have 'read' attribute");
    private static final TruffleString T_READ_DID_NOT_RETURN_BYTES = tsLiteral("read() did not return a bytes object (type=%p)");
    private static final TruffleString T_EXTERNAL_ENTITY_PARSER_CREATE = tsLiteral("ExternalEntityParserCreate");
    private static final TruffleString T_ARG_1 = tsLiteral("1");
    private static final TruffleString T_ARG_2 = tsLiteral("2");
    private static final TruffleString T_STR_OR_NONE = tsLiteral("str or None");
    private static final TruffleString T_STR = tsLiteral("str");
    private static final TruffleString T_CODE = tsLiteral("code");
    private static final TruffleString T_LINENO = tsLiteral("lineno");
    private static final TruffleString T_OFFSET = tsLiteral("offset");
    private static final TruffleString T_MESSAGE = tsLiteral("message");
    private static final TruffleString T_BYTEINDEX = tsLiteral("byteindex");

    private static final byte[] TEMPLATE_BUFFER = createTemplateBuffer();

    private static byte[] createTemplateBuffer() {
        byte[] buf = new byte[256];
        for (int i = 0; i < 256; i++) {
            buf[i] = (byte) i;
        }
        return buf;
    }

    @Override
    protected List<? extends NodeFactory<? extends PythonBuiltinBaseNode>> getNodeFactories() {
        return XMLParserBuiltinsFactory.getFactories();
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class CreateParserNode extends Node {
        abstract Object execute(Node inliningTarget, Object encodingObj, Object namespaceSeparatorObj, Object intern);

        @Specialization
        static Object doIt(Node inliningTarget, Object encodingObj, Object namespaceSeparatorObj, Object intern,
                        @Cached PyUnicodeCheckNode unicodeCheckNode,
                        @Cached CastToTruffleStringNode castToTruffleStringNode,
                        @Cached TruffleString.CodePointLengthNode codePointLengthNode,
                        @Cached PRaiseNode raiseNode) {
            TruffleString encoding = null;
            if (!(encodingObj instanceof PNone)) {
                if (!unicodeCheckNode.execute(inliningTarget, encodingObj)) {
                    throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.ENCODING_NAME_MUST_BE_A_STRING);
                }
                encoding = castToTruffleStringNode.castKnownString(inliningTarget, encodingObj);
            }
            TruffleString sep = null;
            if (!(namespaceSeparatorObj instanceof PNone)) {
                if (!unicodeCheckNode.execute(inliningTarget, namespaceSeparatorObj)) {
                    throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.NAMESPACE_SEPARATOR_MUST_BE);
                }
                TruffleString namespaceSeparator = castToTruffleStringNode.castKnownString(inliningTarget, namespaceSeparatorObj);
                int len = codePointLengthNode.execute(namespaceSeparator, TS_ENCODING);
                if (len > 1) {
                    throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.NAMESPACE_SEPARATOR_MUST_BE);
                }
                sep = namespaceSeparator;
            }
            PythonLanguage language = PythonLanguage.get(inliningTarget);
            PXMLParser parser = PFactory.createXMLParser(PythonBuiltinClassType.XMLParser, PythonBuiltinClassType.XMLParser.getInstanceShape(language), sep);
            parser.setEncoding(encoding);
            parser.setIntern(intern);
            return parser;
        }
    }

    @Slot(value = SlotKind.tp_new, isComplex = true)
    @SlotSignature(name = "xmlparser", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 3)
    @GenerateNodeFactory
    abstract static class NewNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object doIt(@SuppressWarnings("unused") Object cls, @SuppressWarnings("unused") Object arg1, Object arg2,
                        @Bind Node inliningTarget,
                        @Cached CreateParserNode createParserNode) {
            return createParserNode.execute(inliningTarget, PNone.NONE, arg2 == PNone.NO_VALUE ? PNone.NONE : arg2, PNone.NONE);
        }
    }

    @Builtin(name = "buffer_text", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class BufferTextNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static boolean get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.isBufferText();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(VirtualFrame frame, PXMLParser self, Object value,
                        @Cached PyObjectIsTrueNode isTrueNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData) {
            boolean enabled = isTrueNode.execute(frame, value);
            if (enabled) {
                if (!self.isBufferText()) {
                    self.setBufferText(true);
                    self.clearCharacterBuffer();
                }
            } else if (self.isBufferText()) {
                if (self.getBufferUsed() > 0) {
                    Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
                    try {
                        flushCharacterBuffer(self);
                    } finally {
                        BoundaryCallContext.exit(frame, boundaryCallData, savedState);
                    }
                }
                self.setBufferText(false);
                self.clearCharacterBuffer();
            }
            return PNone.NONE;
        }
    }

    @Builtin(name = "namespace_prefixes", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class NamespacePrefixesNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static boolean get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.isNamespacePrefixes();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(VirtualFrame frame, PXMLParser self, Object value,
                        @Cached PyObjectIsTrueNode isTrueNode) {
            self.setNamespacePrefixes(isTrueNode.execute(frame, value));
            return PNone.NONE;
        }
    }

    @Builtin(name = "ordered_attributes", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class OrderedAttributesNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static boolean get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.isOrderedAttributes();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(VirtualFrame frame, PXMLParser self, Object value,
                        @Cached PyObjectIsTrueNode isTrueNode) {
            self.setOrderedAttributes(isTrueNode.execute(frame, value));
            return PNone.NONE;
        }
    }

    @Builtin(name = "specified_attributes", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class SpecifiedAttributesNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static boolean get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.isSpecifiedAttributes();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(VirtualFrame frame, PXMLParser self, Object value,
                        @Cached PyObjectIsTrueNode isTrueNode) {
            self.setSpecifiedAttributes(isTrueNode.execute(frame, value));
            return PNone.NONE;
        }
    }

    @Builtin(name = "buffer_size", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class BufferSizeNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static int get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getBufferSize();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(VirtualFrame frame, PXMLParser self, Object value,
                        @Bind Node inliningTarget,
                        @Cached PyLongCheckNode longCheckNode,
                        @Cached PyLongAsLongNode asLongNode,
                        @Cached PRaiseNode raiseNode,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData) {
            if (!longCheckNode.execute(inliningTarget, value)) {
                throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.MUST_BE_INTEGER, "buffer_size");
            }
            long newBufferSize = asLongNode.execute(frame, inliningTarget, value);
            if (newBufferSize <= 0) {
                throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.S_MUST_BE_GREATER_THAN_ZERO, "buffer_size");
            }
            if (newBufferSize != (int) newBufferSize) {
                throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.OverflowError, ErrorMessages.CANNOT_FIT_P_INTO_INDEXSIZED_INT, value);
            }
            if ((int) newBufferSize == self.getBufferSize()) {
                return PNone.NONE;
            }
            if (self.isBufferText() && self.getBufferUsed() > 0) {
                Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
                try {
                    flushCharacterBuffer(self);
                } finally {
                    BoundaryCallContext.exit(frame, boundaryCallData, savedState);
                }
            }
            self.setBufferText(true);
            self.setBufferSize((int) newBufferSize);
            return PNone.NONE;
        }
    }

    @Builtin(name = "buffer_used", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class BufferUsedNode extends PythonUnaryBuiltinNode {
        @Specialization
        static int get(PXMLParser self) {
            return self.getBufferUsed();
        }
    }

    @Builtin(name = "ErrorCode", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class ErrorCodeNode extends PythonUnaryBuiltinNode {
        @Specialization
        static int get(PXMLParser self) {
            return self.getErrorCode();
        }
    }

    @Builtin(name = "CurrentByteIndex", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class CurrentByteIndexNode extends PythonUnaryBuiltinNode {
        @Specialization
        static int get(PXMLParser self) {
            return self.getCurrentByteIndex();
        }
    }

    @Builtin(name = "CurrentLineNumber", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class CurrentLineNumberNode extends PythonUnaryBuiltinNode {
        @Specialization
        static int get(PXMLParser self) {
            return self.getCurrentLineNumber();
        }
    }

    @Builtin(name = "CurrentColumnNumber", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class CurrentColumnNumberNode extends PythonUnaryBuiltinNode {
        @Specialization
        static int get(PXMLParser self) {
            return self.getCurrentColumnNumber();
        }
    }

    @Builtin(name = "ErrorByteIndex", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class ErrorByteIndexNode extends PythonUnaryBuiltinNode {
        @Specialization
        static int get(PXMLParser self) {
            return self.getErrorByteIndex();
        }
    }

    @Builtin(name = "ErrorLineNumber", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class ErrorLineNumberNode extends PythonUnaryBuiltinNode {
        @Specialization
        static int get(PXMLParser self) {
            return self.getErrorLineNumber();
        }
    }

    @Builtin(name = "ErrorColumnNumber", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class ErrorColumnNumberNode extends PythonUnaryBuiltinNode {
        @Specialization
        static int get(PXMLParser self) {
            return self.getErrorColumnNumber();
        }
    }

    @Builtin(name = "intern", minNumOfPositionalArgs = 1, isGetter = true)
    @GenerateNodeFactory
    abstract static class InternNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object get(PXMLParser self) {
            return self.getIntern();
        }
    }

    @Builtin(name = "StartElementHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class StartElementHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getStartElementHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setStartElementHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "EndElementHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class EndElementHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getEndElementHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setEndElementHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "ProcessingInstructionHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class ProcessingInstructionHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getProcessingInstructionHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setProcessingInstructionHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "CharacterDataHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class CharacterDataHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getCharacterDataHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(VirtualFrame frame, PXMLParser self, Object value,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData) {
            if (self.isBufferText() && self.getBufferUsed() > 0) {
                Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
                try {
                    flushCharacterBuffer(self);
                } finally {
                    BoundaryCallContext.exit(frame, boundaryCallData, savedState);
                }
            }
            self.setCharacterDataHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "UnparsedEntityDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class UnparsedEntityDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getUnparsedEntityDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setUnparsedEntityDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "NotationDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class NotationDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getNotationDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setNotationDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "StartNamespaceDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class StartNamespaceDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getStartNamespaceDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setStartNamespaceDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "EndNamespaceDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class EndNamespaceDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getEndNamespaceDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setEndNamespaceDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "CommentHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class CommentHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getCommentHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setCommentHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "StartCdataSectionHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class StartCdataSectionHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getStartCdataSectionHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setStartCdataSectionHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "EndCdataSectionHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class EndCdataSectionHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getEndCdataSectionHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setEndCdataSectionHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "DefaultHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class DefaultHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getDefaultHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setDefaultHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "DefaultHandlerExpand", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class DefaultHandlerExpandNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getDefaultHandlerExpand();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setDefaultHandlerExpand(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "NotStandaloneHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class NotStandaloneHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getNotStandaloneHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setNotStandaloneHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "ExternalEntityRefHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class ExternalEntityRefHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getExternalEntityRefHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setExternalEntityRefHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "StartDoctypeDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class StartDoctypeDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getStartDoctypeDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setStartDoctypeDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "EndDoctypeDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class EndDoctypeDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getEndDoctypeDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setEndDoctypeDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "EntityDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class EntityDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getEntityDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setEntityDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "XmlDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class XmlDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getXmlDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setXmlDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "ElementDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class ElementDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getElementDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setElementDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "AttlistDeclHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class AttlistDeclHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getAttlistDeclHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setAttlistDeclHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "SkippedEntityHandler", minNumOfPositionalArgs = 1, maxNumOfPositionalArgs = 2, isGetter = true, isSetter = true)
    @GenerateNodeFactory
    abstract static class SkippedEntityHandlerNode extends PythonBinaryBuiltinNode {
        @Specialization(guards = "isNoValue(value)")
        static Object get(PXMLParser self, @SuppressWarnings("unused") PNone value) {
            return self.getSkippedEntityHandler();
        }

        @Specialization(guards = "!isNoValue(value)")
        static Object set(PXMLParser self, Object value) {
            self.setSkippedEntityHandler(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "Parse", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 3, parameterNames = {"$cls", "data", "isfinal"})
    @ArgumentClinic(name = "isfinal", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "false")
    @GenerateNodeFactory
    abstract static class ParseNode extends PythonTernaryClinicBuiltinNode {
        @Specialization
        int parse(VirtualFrame frame, PXMLParser self, Object data, boolean isFinal,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData) {
            Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
            try {
                doParse(self, data, isFinal);
            } finally {
                BoundaryCallContext.exit(frame, boundaryCallData, savedState);
            }
            return 1;
        }

        @TruffleBoundary
        private void doParse(PXMLParser self, Object data, boolean isFinal) {
            boolean isText = PyUnicodeCheckNode.executeUncached(data);
            byte[] chunk = asByteArray(data);
            parseChunk(this, self, chunk, isText, isFinal);
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return XMLParserBuiltinsClinicProviders.ParseNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "ParseFile", minNumOfPositionalArgs = 2)
    @GenerateNodeFactory
    abstract static class ParseFileNode extends PythonBinaryBuiltinNode {
        @Specialization
        int parseFile(VirtualFrame frame, PXMLParser self, Object file,
                        @Cached("createFor($node)") BoundaryCallData boundaryCallData) {
            Object savedState = BoundaryCallContext.enter(frame, boundaryCallData);
            try {
                doParseFile(self, file);
            } finally {
                BoundaryCallContext.exit(frame, boundaryCallData, savedState);
            }
            return 1;
        }

        @TruffleBoundary
        private void doParseFile(PXMLParser self, Object file) {
            if (self.isFinished()) {
                throw raiseExpatError(this, ErrorMessages.PARSING_FINISHED, PXMLParser.XML_ERROR_FINISHED, 0, 1, 0);
            }
            if (self.getErrorMessage() != null) {
                throw raiseExpatError(this, self.getErrorMessage(), self.getErrorCode(), self.getErrorByteIndex(), self.getErrorLineNumber(), self.getErrorColumnNumber());
            }
            Object readMethod = PyObjectLookupAttr.executeUncached(file, T_READ);
            if (readMethod == PNone.NO_VALUE) {
                throw PRaiseNode.raiseStatic(this, PythonBuiltinClassType.TypeError, T_ARG_MUST_HAVE_READ_ATTR);
            }
            for (;;) {
                Object chunkObj = CallNode.executeUncached(readMethod, PARSE_FILE_CHUNK_SIZE);
                if (!(chunkObj instanceof PBytesLike)) {
                    throw PRaiseNode.raiseStatic(this, PythonBuiltinClassType.TypeError, T_READ_DID_NOT_RETURN_BYTES, chunkObj);
                }
                byte[] chunk = asByteArray(chunkObj);
                if (chunk.length == 0) {
                    parseChunk(this, self, EMPTY_BYTE_ARRAY, false, true);
                    break;
                }
                parseChunk(this, self, chunk, false, false);
            }
        }
    }

    @TruffleBoundary
    private static void parseChunk(Node raisingNode, PXMLParser self, byte[] chunk, boolean isText, boolean isFinal) {
        if (self.isFinished()) {
            throw raiseExpatError(raisingNode, ErrorMessages.PARSING_FINISHED, PXMLParser.XML_ERROR_FINISHED, 0, 1, 0);
        }
        if (self.getErrorMessage() != null) {
            throw raiseExpatError(raisingNode, self.getErrorMessage(), self.getErrorCode(), self.getErrorByteIndex(), self.getErrorLineNumber(), self.getErrorColumnNumber());
        }
        self.setStarted(true);
        XMLFeed feed = self.getFeed();
        feed.add(chunk, isText);
        if (self.isForeignDTD() || !self.isRootParser()) {
            feed.useWhole();
        }
        String encoding = self.getEncoding() == null ? null : self.getEncoding().toJavaStringUncached();
        Predicate<String> singleByteResolver = name -> resolveSingleByteEncoding(self, name, 1, 0) != null;
        XMLFeed.Document document = isFinal ? feed.last(encoding, singleByteResolver) : feed.next(encoding, self.isReparseDeferralEnabled(), singleByteResolver);
        if (document != null) {
            parseNow(self, document);
        }
        flushCharacterBuffer(self);
        if (isFinal) {
            self.setFinished(true);
            self.dropFeed();
        }
    }

    @Builtin(name = "SetParamEntityParsing", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "flag"})
    @ArgumentClinic(name = "flag", conversion = ArgumentClinic.ClinicConversion.Int)
    @GenerateNodeFactory
    abstract static class SetParamEntityParsingNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static int set(PXMLParser self, int value) {
            self.setParamEntityParsing(value);
            return 1;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return XMLParserBuiltinsClinicProviders.SetParamEntityParsingNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "UseForeignDTD", minNumOfPositionalArgs = 1, numOfPositionalOnlyArgs = 2, parameterNames = {"$cls", "flag"})
    @ArgumentClinic(name = "flag", conversion = ArgumentClinic.ClinicConversion.Boolean, defaultValue = "true")
    @GenerateNodeFactory
    abstract static class UseForeignDTDNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static PNone set(PXMLParser self, boolean flag,
                        @Bind Node inliningTarget) {
            if (self.isStarted()) {
                throw raiseExpatError(inliningTarget, T_CANT_CHANGE_FEATURE_ONCE_PARSING, PXMLParser.XML_ERROR_CANT_CHANGE_FEATURE_ONCE_PARSING,
                                self.getCurrentByteIndex(), self.getCurrentLineNumber(), self.getCurrentColumnNumber());
            }
            self.setForeignDTD(flag);
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return XMLParserBuiltinsClinicProviders.UseForeignDTDNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "GetReparseDeferralEnabled", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class GetReparseDeferralEnabledNode extends PythonUnaryBuiltinNode {
        @Specialization
        static boolean get(PXMLParser self) {
            return self.isReparseDeferralEnabled();
        }
    }

    @Builtin(name = "SetReparseDeferralEnabled", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "enabled"})
    @ArgumentClinic(name = "enabled", conversion = ArgumentClinic.ClinicConversion.Boolean)
    @GenerateNodeFactory
    abstract static class SetReparseDeferralEnabledNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static PNone set(PXMLParser self, boolean value) {
            self.setReparseDeferralEnabled(value);
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return XMLParserBuiltinsClinicProviders.SetReparseDeferralEnabledNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "SetBillionLaughsAttackProtectionActivationThreshold", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "threshold"})
    @GenerateNodeFactory
    abstract static class SetExpansionProtectionActivationThresholdNode extends PythonBinaryBuiltinNode {
        @Specialization
        static PNone set(VirtualFrame frame, PXMLParser self, Object threshold,
                        @Bind Node inliningTarget,
                        @Cached PyNumberIndexNode indexNode,
                        @Cached CastToJavaUnsignedLongNode castUnsignedLongNode,
                        @Cached PRaiseNode raiseNode) {
            Object index = indexNode.execute(frame, inliningTarget, threshold);
            if (isNegativeInteger(index)) {
                throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.ValueError, ErrorMessages.VALUE_MUST_BE_POSITIVE);
            }
            long value = castUnsignedLongNode.execute(inliningTarget, index);
            ensureRootParser(self, inliningTarget);
            self.setExpansionProtectionActivationThreshold(value);
            return PNone.NONE;
        }
    }

    @Builtin(name = "SetBillionLaughsAttackProtectionMaximumAmplification", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "max_factor"})
    @ArgumentClinic(name = "max_factor", conversion = ArgumentClinic.ClinicConversion.Double)
    @GenerateNodeFactory
    abstract static class SetExpansionProtectionMaximumAmplificationNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static PNone set(PXMLParser self, double maxFactor,
                        @Bind Node inliningTarget) {
            if (Double.isNaN(maxFactor) || maxFactor < 1.0) {
                throw raiseExpatError(inliningTarget, ErrorMessages.MAX_FACTOR_MUST_BE_AT_LEAST_ONE, PXMLParser.XML_ERROR_INVALID_ARGUMENT, 0, 1, 0);
            }
            ensureRootParser(self, inliningTarget);
            self.setExpansionProtectionMaximumAmplification(maxFactor);
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return XMLParserBuiltinsClinicProviders.SetExpansionProtectionMaximumAmplificationNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "SetBase", minNumOfPositionalArgs = 2, numOfPositionalOnlyArgs = 2, parameterNames = {"$self", "base"})
    @ArgumentClinic(name = "base", conversion = ArgumentClinic.ClinicConversion.TString)
    @GenerateNodeFactory
    abstract static class SetBaseNode extends PythonBinaryClinicBuiltinNode {
        @Specialization
        static PNone set(PXMLParser self, TruffleString base) {
            self.setBase(base);
            return PNone.NONE;
        }

        @Override
        protected ArgumentClinicProvider getArgumentClinic() {
            return XMLParserBuiltinsClinicProviders.SetBaseNodeClinicProviderGen.INSTANCE;
        }
    }

    @Builtin(name = "GetBase", minNumOfPositionalArgs = 1)
    @GenerateNodeFactory
    abstract static class GetBaseNode extends PythonUnaryBuiltinNode {
        @Specialization
        static Object get(PXMLParser self) {
            return self.getBase() == null ? PNone.NONE : self.getBase();
        }
    }

    @Builtin(name = "ExternalEntityParserCreate", minNumOfPositionalArgs = 2, maxNumOfPositionalArgs = 3)
    @GenerateNodeFactory
    abstract static class ExternalEntityParserCreateNode extends PythonTernaryBuiltinNode {
        @Specialization
        static Object create(PXMLParser self, Object context, Object encoding,
                        @Bind Node inliningTarget,
                        @Cached PyUnicodeCheckNode unicodeCheckNode,
                        @Cached CreateParserNode createParserNode,
                        @Cached PRaiseNode raiseNode) {
            boolean isExternalDtd = context == PNone.NONE;
            if (!isExternalDtd && !unicodeCheckNode.execute(inliningTarget, context)) {
                throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.S_BRACKETS_ARG_S_MUST_BE_S_NOT_P,
                                T_EXTERNAL_ENTITY_PARSER_CREATE, T_ARG_1, T_STR_OR_NONE, context);
            }
            Object effectiveEncoding;
            if (encoding == PNone.NO_VALUE) {
                effectiveEncoding = PNone.NONE;
            } else {
                if (!unicodeCheckNode.execute(inliningTarget, encoding)) {
                    throw raiseNode.raise(inliningTarget, PythonBuiltinClassType.TypeError, ErrorMessages.S_BRACKETS_ARG_S_MUST_BE_S_NOT_P,
                                    T_EXTERNAL_ENTITY_PARSER_CREATE, T_ARG_2, T_STR, encoding);
                }
                effectiveEncoding = encoding;
            }
            PXMLParser subparser = (PXMLParser) createParserNode.execute(inliningTarget, effectiveEncoding,
                            self.getNamespaceSeparator() == null ? PNone.NONE : self.getNamespaceSeparator(), self.getIntern());
            subparser.copyFromParent(self, isExternalDtd);
            return subparser;
        }
    }

    @TruffleBoundary
    static void flushCharacterBuffer(PXMLParser parser) {
        if (!parser.isBufferText() || parser.getBufferUsed() == 0) {
            return;
        }
        String buffered = parser.takeCharacterBuffer();
        if (buffered != null && parser.getCharacterDataHandler() != PNone.NONE) {
            CallNode.executeUncached(parser.getCharacterDataHandler(), toTruffleStringUncached(buffered));
        }
    }

    @TruffleBoundary
    private static byte[] asByteArray(Object data) {
        if (PyUnicodeCheckNode.executeUncached(data)) {
            TruffleString utf8 = CastToTruffleStringNode.castKnownStringUncached(data).switchEncodingUncached(TruffleString.Encoding.UTF_8);
            InternalByteArray internalByteArray = utf8.getInternalByteArrayUncached(TruffleString.Encoding.UTF_8);
            int chunkLen = internalByteArray.getLength();
            if (chunkLen == 0) {
                return EMPTY_BYTE_ARRAY;
            }
            return Arrays.copyOfRange(internalByteArray.getArray(), internalByteArray.getOffset(), internalByteArray.getOffset() + chunkLen);
        }
        Object buffer = PyObjectGetBuffer.getUncached().executeReadonly(null, data);
        try {
            PythonBufferAccessLibrary accessLib = PythonBufferAccessLibrary.getUncached();
            int chunkLen = accessLib.getBufferLength(buffer);
            if (chunkLen == 0) {
                return EMPTY_BYTE_ARRAY;
            }
            byte[] bytes = new byte[chunkLen];
            accessLib.readIntoByteArray(buffer, 0, bytes, 0, chunkLen);
            return bytes;
        } finally {
            PyBufferRelease.getUncached().execute(null, buffer);
        }
    }

    private enum EncodingKind {
        UTF8,
        SINGLE_BYTE,
        UTF16LE,
        UTF16BE
    }

    private static final class LineTable {
        final char[] chars;
        final int[] lineStarts;
        final int lineCount;

        LineTable(char[] chars) {
            this.chars = chars;
            int[] starts = new int[32];
            int count = 1;
            for (int i = 0; i < chars.length; i++) {
                char c = chars[i];
                if (c == '\r') {
                    if (i + 1 < chars.length && chars[i + 1] == '\n') {
                        i++;
                    }
                    if (count == starts.length) {
                        starts = Arrays.copyOf(starts, count * 2);
                    }
                    starts[count++] = i + 1;
                } else if (c == '\n') {
                    if (count == starts.length) {
                        starts = Arrays.copyOf(starts, count * 2);
                    }
                    starts[count++] = i + 1;
                }
            }
            this.lineStarts = starts;
            this.lineCount = count;
        }

        int charIndex(int locatorLine, int locatorColumn) {
            int safeLine = Math.max(1, Math.min(locatorLine, lineCount));
            int idx = lineStarts[safeLine - 1] + Math.max(0, locatorColumn - 1);
            return Math.max(0, Math.min(idx, chars.length));
        }

        int lineAt(int charIdx) {
            int clamped = Math.max(0, Math.min(charIdx, chars.length));
            int bs = Arrays.binarySearch(lineStarts, 0, lineCount, clamped);
            return (bs >= 0 ? bs : -bs - 2) + 1;
        }

        int columnAt(int charIdx, int line) {
            int clamped = Math.max(0, Math.min(charIdx, chars.length));
            int lineStart = lineStarts[Math.max(0, Math.min(line - 1, lineCount - 1))];
            if (clamped <= lineStart) {
                return 0;
            }
            return Character.codePointCount(chars, lineStart, clamped - lineStart);
        }
    }

    private static final class DecodedDocument {
        final char[] chars;
        final int bomBytes;
        final EncodingKind kind;
        final boolean transcoded;
        final boolean pureAsciiUtf8;
        final XmlDeclInfo xmlDecl;
        final int xmlDeclEndCharIdx;
        final LineTable lines;

        private int utf8CursorChar;
        private int utf8CursorByte;

        DecodedDocument(char[] chars, int bomBytes, EncodingKind kind, boolean transcoded, boolean pureAsciiUtf8, XmlDeclInfo xmlDecl, int xmlDeclEndCharIdx) {
            this.chars = chars;
            this.bomBytes = bomBytes;
            this.kind = kind;
            this.transcoded = transcoded;
            this.pureAsciiUtf8 = pureAsciiUtf8;
            this.xmlDecl = xmlDecl;
            this.xmlDeclEndCharIdx = xmlDeclEndCharIdx;
            this.lines = new LineTable(chars);
            this.utf8CursorByte = bomBytes;
        }

        int byteOffsetAt(int targetCharIdx) {
            int clamped = Math.max(0, Math.min(targetCharIdx, chars.length));
            return switch (kind) {
                case SINGLE_BYTE -> bomBytes + clamped;
                case UTF16LE, UTF16BE -> bomBytes + clamped * 2;
                case UTF8 -> {
                    if (pureAsciiUtf8) {
                        yield bomBytes + clamped;
                    }
                    if (clamped < utf8CursorChar) {
                        utf8CursorChar = 0;
                        utf8CursorByte = bomBytes;
                    }
                    while (utf8CursorChar < clamped) {
                        char c = chars[utf8CursorChar];
                        if (c < 0x80) {
                            utf8CursorByte += 1;
                            utf8CursorChar += 1;
                        } else if (c < 0x800) {
                            utf8CursorByte += 2;
                            utf8CursorChar += 1;
                        } else if (Character.isHighSurrogate(c) && utf8CursorChar + 1 < chars.length && Character.isLowSurrogate(chars[utf8CursorChar + 1])) {
                            utf8CursorByte += 4;
                            utf8CursorChar += 2;
                        } else {
                            utf8CursorByte += 3;
                            utf8CursorChar += 1;
                        }
                    }
                    yield utf8CursorByte;
                }
                default -> throw CompilerDirectives.shouldNotReachHere();
            };
        }
    }

    @TruffleBoundary
    private static void parseNow(PXMLParser parser, XMLFeed.Document document) {
        byte[] data = document.bytes();
        int dataLen = document.length();
        boolean isText = parser.getFeed().isText();
        boolean isExternalEntity = !parser.isRootParser();
        boolean isExternalDtd = parser.isExternalDtdEntity();

        long prevDeliveredEvents = parser.getDeliveredEvents();
        long prevDeliveredText = parser.getDeliveredText();

        DecodedDocument decoded = decodeDocument(parser, data, dataLen, isText, document.truncated(), isExternalEntity);
        if (decoded == null) {
            if (document.truncated()) {
                parser.getFeed().recordWholeProgress(false, parser.getFeed().totalLength());
            }
            return;
        }

        if (isExternalEntity && decoded.xmlDeclEndCharIdx >= decoded.chars.length) {
            if (decoded.xmlDecl != null && parser.getDeliveredEvents() == 0) {
                parser.setPosition(0, 1, 0);
                if (parser.getXmlDeclHandler() != PNone.NONE) {
                    CallNode.executeUncached(parser.getXmlDeclHandler(), toOptionalTsStatic(decoded.xmlDecl.version),
                                    toOptionalTsStatic(decoded.xmlDecl.encoding), decoded.xmlDecl.standalone);
                }
                parser.setDelivered(1, 0);
            }
            int endLine = decoded.lines.lineAt(decoded.chars.length);
            int endCol = decoded.lines.columnAt(decoded.chars.length, endLine);
            parser.setPosition(parser.getFeed().totalLength(), endLine, endCol);
            return;
        }

        char[] saxChars;
        LineTable saxLines;
        int wrapperPrefixChars;
        int firstMark;
        int endMarkCharIdx;
        boolean doctypeHasInternalSubset;
        if (isExternalDtd) {
            int bodyLen = decoded.chars.length - decoded.xmlDeclEndCharIdx;
            saxChars = new char[EXT_DTD_PREFIX.length() + bodyLen + EXT_DTD_SUFFIX.length()];
            EXT_DTD_PREFIX.getChars(0, EXT_DTD_PREFIX.length(), saxChars, 0);
            System.arraycopy(decoded.chars, decoded.xmlDeclEndCharIdx, saxChars, EXT_DTD_PREFIX.length(), bodyLen);
            EXT_DTD_SUFFIX.getChars(0, EXT_DTD_SUFFIX.length(), saxChars, EXT_DTD_PREFIX.length() + bodyLen);
            saxLines = new LineTable(saxChars);
            wrapperPrefixChars = EXT_DTD_PREFIX.length();
            firstMark = XMLFeed.NO_MARK;
            endMarkCharIdx = -1;
            doctypeHasInternalSubset = false;
        } else if (isExternalEntity) {
            int bodyLen = decoded.chars.length - decoded.xmlDeclEndCharIdx;
            saxChars = new char[EXT_ENTITY_PREFIX.length() + bodyLen + EXT_ENTITY_SUFFIX.length()];
            EXT_ENTITY_PREFIX.getChars(0, EXT_ENTITY_PREFIX.length(), saxChars, 0);
            System.arraycopy(decoded.chars, decoded.xmlDeclEndCharIdx, saxChars, EXT_ENTITY_PREFIX.length(), bodyLen);
            EXT_ENTITY_SUFFIX.getChars(0, EXT_ENTITY_SUFFIX.length(), saxChars, EXT_ENTITY_PREFIX.length() + bodyLen);
            saxLines = new LineTable(saxChars);
            wrapperPrefixChars = EXT_ENTITY_PREFIX.length();
            firstMark = 1;
            endMarkCharIdx = EXT_ENTITY_PREFIX.length() + bodyLen + XMLFeed.MARK_STRING.length();
            doctypeHasInternalSubset = false;
        } else {
            saxChars = decoded.chars;
            saxLines = decoded.lines;
            wrapperPrefixChars = 0;
            firstMark = document.firstMark();
            endMarkCharIdx = -1;
            doctypeHasInternalSubset = document.isWhole() && detectDoctypeHasInternalSubset(decoded.chars);
        }

        XmlDeclInfo xmlDeclInfo = decoded.xmlDecl;
        boolean parseParamEntities = parser.getParamEntityParsing() == PXMLParser.XML_PARAM_ENTITY_PARSING_ALWAYS ||
                        (parser.getParamEntityParsing() == PXMLParser.XML_PARAM_ENTITY_PARSING_UNLESS_STANDALONE && (xmlDeclInfo == null || xmlDeclInfo.standalone != 1));

        final class Handler extends DefaultHandler2 {
            Locator locator;

            /** Whether the parser is in the input rather than in what precedes or follows it. */
            boolean inInput = firstMark == XMLFeed.NO_MARK;
            int instructions;
            long events = inInput ? 0 : parser.getDeliveredEvents();
            long text = inInput ? 0 : parser.getDeliveredText();
            int inputLine = inInput ? 1 : parser.getFeed().line;
            int inputColumn = inInput ? 0 : parser.getFeed().column;
            int markLine = 1;
            int markColumn = 0;
            Object[] doctype;

            int lastStartElementEndCharIdx = -1;
            boolean inCdata;
            boolean sawRootElement;
            boolean sawDoctype;
            boolean foreignDtdHandled;
            String doctypeSystemId;
            String doctypePublicId;
            boolean keepCurrentPositionForNextCall;
            boolean notStandaloneDtd;
            final List<String> pendingNamespacePrefixes = new ArrayList<>();
            final ArrayDeque<List<String>> elementNamespaceStack = new ArrayDeque<>();
            final Map<String, ExternalEntityInfo> externalEntities = new HashMap<>();
            final Set<String> resolvedExternalEntities = new HashSet<>();

            @Override
            public void setDocumentLocator(Locator locator) {
                this.locator = locator;
            }

            @Override
            public void startPrefixMapping(String prefix, String uri) {
                pendingNamespacePrefixes.add(prefix);
                callAtEventStart(parser.getStartNamespaceDeclHandler(), currentLocatorCharIdx(), internOptional(prefix), intern(uri));
            }

            @Override
            public void endPrefixMapping(String prefix) {
                // Delivered in LIFO order immediately after endElement to match Expat.
            }

            @Override
            public void processingInstruction(String target, String data) {
                int endIdx = currentLocatorCharIdx();
                if (endMarkCharIdx >= 0 && endIdx == endMarkCharIdx && "graalpy-feed".equals(target)) {
                    inInput = false;
                    return;
                }
                instructions++;
                if (instructions == firstMark) {
                    inInput = true;
                    markLine = saxLines.lineAt(endIdx);
                    markColumn = saxLines.columnAt(endIdx, markLine);
                    return;
                } else if (document.lastMark() != XMLFeed.NO_MARK && instructions == document.lastMark()) {
                    inInput = false;
                    int docLine = saxLines.lineAt(endIdx);
                    int docCol = saxLines.columnAt(endIdx, docLine);
                    parser.getFeed().line = mapInputLine(docLine);
                    parser.getFeed().column = Math.max(0, mapInputColumn(docLine, docCol) - XMLFeed.MARK_LENGTH);
                    return;
                }
                int startIdx = scanBackwardForMarkupStart(endIdx, "<?");
                callAtEventStart(parser.getProcessingInstructionHandler(), startIdx, intern(target), toTs(data));
            }

            @Override
            public void startDocument() {
                if (xmlDeclInfo != null) {
                    if (isExternalEntity && firstMark != XMLFeed.NO_MARK) {
                        if (events++ >= parser.getDeliveredEvents()) {
                            updateParserPosition(0);
                            if (parser.getXmlDeclHandler() != PNone.NONE) {
                                flushCharacterBuffer(parser);
                                CallNode.executeUncached(parser.getXmlDeclHandler(), toOptionalTs(xmlDeclInfo.version),
                                                toOptionalTs(xmlDeclInfo.encoding), xmlDeclInfo.standalone);
                            }
                        }
                    } else {
                        callAtEventStart(parser.getXmlDeclHandler(), 0, toOptionalTs(xmlDeclInfo.version), toOptionalTs(xmlDeclInfo.encoding), xmlDeclInfo.standalone);
                    }
                }
            }

            @Override
            public void startDTD(String name, String publicId, String systemId) {
                if (isExternalDtd && EXT_DTD_ROOT.equals(name)) {
                    return;
                }
                sawDoctype = true;
                doctypeSystemId = systemId;
                doctypePublicId = publicId;
                notStandaloneDtd = !parseParamEntities && ((xmlDeclInfo != null && xmlDeclInfo.standalone == 0) ||
                                ((systemId != null || publicId != null) && (xmlDeclInfo == null || xmlDeclInfo.standalone != 1)));
                if (notStandaloneDtd) {
                    callInt(parser.getNotStandaloneHandler(), PXMLParser.XML_ERROR_NOT_STANDALONE);
                }
                doctype = new Object[]{intern(name), systemId == null ? PNone.NONE : intern(systemId), internOptional(publicId), doctypeHasInternalSubset ? 1 : 0};
                if (!document.truncated()) {
                    startDoctype();
                }
            }

            private void startDoctype() {
                Object[] args = doctype;
                doctype = null;
                call(parser.getStartDoctypeDeclHandler(), args);
            }

            @Override
            public void endDTD() {
                if (isExternalDtd) {
                    return;
                }
                if (doctype != null) {
                    startDoctype();
                }
                if (parseParamEntities && parser.getExternalEntityRefHandler() != PNone.NONE) {
                    if (doctypeSystemId != null || doctypePublicId != null) {
                        foreignDtdHandled = true;
                        callInt(parser.getExternalEntityRefHandler(), PXMLParser.XML_ERROR_EXTERNAL_ENTITY_HANDLING,
                                        PNone.NONE, parser.getBase() == null ? PNone.NONE : parser.getBase(),
                                        internOptional(normalizeSystemId(doctypeSystemId)), internOptional(doctypePublicId));
                    } else if (parser.isForeignDTD() && !foreignDtdHandled) {
                        foreignDtdHandled = true;
                        callInt(parser.getExternalEntityRefHandler(), PXMLParser.XML_ERROR_EXTERNAL_ENTITY_HANDLING,
                                        PNone.NONE, parser.getBase() == null ? PNone.NONE : parser.getBase(), PNone.NONE, PNone.NONE);
                    }
                }
                if (notStandaloneDtd) {
                    callInt(parser.getNotStandaloneHandler(), PXMLParser.XML_ERROR_NOT_STANDALONE);
                }
                call(parser.getEndDoctypeDeclHandler());
            }

            @Override
            public void internalEntityDecl(String name, String value) {
                boolean isParameterEntity = name != null && name.startsWith("%");
                String entityName = isParameterEntity ? name.substring(1) : name;
                call(parser.getEntityDeclHandler(), intern(entityName), isParameterEntity ? 1 : 0, toTs(value),
                                parser.getBase() == null ? PNone.NONE : parser.getBase(), PNone.NONE, PNone.NONE, PNone.NONE);
            }

            @Override
            public void externalEntityDecl(String name, String publicId, String systemId) {
                boolean isParameterEntity = name != null && name.startsWith("%");
                String entityName = isParameterEntity ? name.substring(1) : name;
                if (!isParameterEntity) {
                    externalEntities.put(entityName, new ExternalEntityInfo(systemId, publicId));
                }
                call(parser.getEntityDeclHandler(), intern(entityName), isParameterEntity ? 1 : 0, PNone.NONE,
                                parser.getBase() == null ? PNone.NONE : parser.getBase(),
                                internOptional(normalizeSystemId(systemId)),
                                internOptional(publicId), PNone.NONE);
            }

            @Override
            public void notationDecl(String name, String publicId, String systemId) {
                call(parser.getNotationDeclHandler(), intern(name), parser.getBase() == null ? PNone.NONE : parser.getBase(),
                                internOptional(normalizeSystemId(systemId)), internOptional(publicId));
            }

            @Override
            public void unparsedEntityDecl(String name, String publicId, String systemId, String notationName) {
                call(parser.getUnparsedEntityDeclHandler(), intern(name), parser.getBase() == null ? PNone.NONE : parser.getBase(),
                                internOptional(normalizeSystemId(systemId)), internOptional(publicId), intern(notationName));
            }

            @Override
            public void elementDecl(String name, String model) {
                if (parser.getElementDeclHandler() == PNone.NONE) {
                    call(PNone.NONE);
                    return;
                }
                call(parser.getElementDeclHandler(), intern(name), parseElementContentModel(model));
            }

            @Override
            public void attributeDecl(String eName, String aName, String type, String mode, String value) {
                Object defaultValue = toOptionalTs(value);
                int required = 0;
                if ("#REQUIRED".equals(mode)) {
                    defaultValue = PNone.NONE;
                    required = 1;
                } else if ("#IMPLIED".equals(mode)) {
                    defaultValue = PNone.NONE;
                    required = 0;
                } else if ("#FIXED".equals(mode)) {
                    required = 1;
                }
                call(parser.getAttlistDeclHandler(), intern(eName), intern(aName), toTs(type), defaultValue, required);
            }

            @Override
            public void startElement(String uri, String localName, String qName, Attributes attrs) {
                if (isExternalDtd && EXT_DTD_ROOT.equals(qName.isEmpty() ? localName : qName)) {
                    return;
                }
                if (inInput && !sawRootElement) {
                    sawRootElement = true;
                    if (!sawDoctype && !foreignDtdHandled && parser.isForeignDTD() && parseParamEntities && parser.getExternalEntityRefHandler() != PNone.NONE) {
                        foreignDtdHandled = true;
                        callInt(parser.getExternalEntityRefHandler(), PXMLParser.XML_ERROR_EXTERNAL_ENTITY_HANDLING,
                                        PNone.NONE, parser.getBase() == null ? PNone.NONE : parser.getBase(), PNone.NONE, PNone.NONE);
                    }
                }
                List<String> elementPrefixes = pendingNamespacePrefixes.isEmpty() ? List.of() : new ArrayList<>(pendingNamespacePrefixes);
                pendingNamespacePrefixes.clear();
                elementNamespaceStack.push(elementPrefixes);

                int endIdx = currentLocatorCharIdx();
                lastStartElementEndCharIdx = endIdx;
                int startIdx = scanBackwardForChar(endIdx, '<');

                Object attrsObj;
                int attrCount = attrs.getLength();
                if (parser.isSpecifiedAttributes() && attrs instanceof Attributes2 attrs2) {
                    attrCount = 0;
                    for (int i = 0; i < attrs.getLength(); i++) {
                        if (attrs2.isSpecified(i)) {
                            attrCount++;
                        }
                    }
                }
                if (parser.isOrderedAttributes()) {
                    List<Object> l = new ArrayList<>(attrCount * 2);
                    for (int i = 0; i < attrs.getLength(); i++) {
                        if (parser.isSpecifiedAttributes() && attrs instanceof Attributes2 attrs2 && !attrs2.isSpecified(i)) {
                            continue;
                        }
                        l.add(intern(attributeName(attrs, i)));
                        l.add(toTs(attrs.getValue(i)));
                    }
                    attrsObj = PFactory.createList(PythonLanguage.get(null), l.toArray());
                } else {
                    PDict d = PFactory.createDict(PythonLanguage.get(null));
                    for (int i = 0; i < attrs.getLength(); i++) {
                        if (parser.isSpecifiedAttributes() && attrs instanceof Attributes2 attrs2 && !attrs2.isSpecified(i)) {
                            continue;
                        }
                        d.setItem(intern(attributeName(attrs, i)), toTs(attrs.getValue(i)));
                    }
                    attrsObj = d;
                }
                callAtEventStart(parser.getStartElementHandler(), startIdx, intern(elementName(uri, localName, qName)), attrsObj);
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                if (isExternalDtd && EXT_DTD_ROOT.equals(qName.isEmpty() ? localName : qName)) {
                    return;
                }
                int endIdx = currentLocatorCharIdx();
                int posIdx;
                if (endIdx == lastStartElementEndCharIdx) {
                    posIdx = endIdx;
                    lastStartElementEndCharIdx = -1;
                } else {
                    posIdx = scanBackwardForChar(endIdx, '<');
                    lastStartElementEndCharIdx = -1;
                }
                callAtEventStart(parser.getEndElementHandler(), posIdx, intern(elementName(uri, localName, qName)));

                List<String> prefixes = elementNamespaceStack.isEmpty() ? List.of() : elementNamespaceStack.pop();
                for (int i = prefixes.size() - 1; i >= 0; i--) {
                    callAtEventStart(parser.getEndNamespaceDeclHandler(), posIdx, internOptional(prefixes.get(i)));
                }
            }

            @Override
            public void characters(char[] ch, int start, int length) {
                if (!inInput || length == 0) {
                    return;
                }
                if (doctype != null) {
                    startDoctype();
                }
                int received = 0;
                if (events < parser.getDeliveredEvents()) {
                    received = length;
                } else if (events == parser.getDeliveredEvents()) {
                    received = (int) Math.min(length, Math.max(0, parser.getDeliveredText() - text));
                }
                text += length;
                if (received >= length) {
                    return;
                }
                updateParserPosition(currentLocatorCharIdx());
                deliverCharacterRange(ch, start + received, start + length);
            }

            private void deliverCharacterRange(char[] ch, int from, int to) {
                if (parser.getCharacterDataHandler() == PNone.NONE) {
                    return;
                }
                int i = from;
                while (i < to) {
                    if (ch[i] == '\n') {
                        emitCharacterPiece("\n", 1);
                        i++;
                        continue;
                    }
                    int runStart = i;
                    int utf8Bytes = 0;
                    while (i < to && ch[i] != '\n') {
                        char c = ch[i];
                        int charBytes;
                        int charStep = 1;
                        if (c < 0x80) {
                            charBytes = 1;
                        } else if (c < 0x800) {
                            charBytes = 2;
                        } else if (Character.isHighSurrogate(c) && i + 1 < to && Character.isLowSurrogate(ch[i + 1])) {
                            charBytes = 4;
                            charStep = 2;
                        } else {
                            charBytes = 3;
                        }
                        if (decoded.transcoded && utf8Bytes > 0 && utf8Bytes + charBytes > EXPAT_CONVERT_BYTES) {
                            break;
                        }
                        utf8Bytes += charBytes;
                        i += charStep;
                    }
                    emitCharacterPiece(new String(ch, runStart, i - runStart), utf8Bytes);
                    if (parser.getCharacterDataHandler() == PNone.NONE) {
                        return;
                    }
                }
            }

            private void emitCharacterPiece(String piece, int utf8Len) {
                if (parser.getCharacterDataHandler() == PNone.NONE) {
                    return;
                }
                if (!parser.isBufferText()) {
                    CallNode.executeUncached(parser.getCharacterDataHandler(), toTs(piece));
                    return;
                }
                if (utf8Len > parser.getBufferSize() - parser.getBufferUsed()) {
                    flushCharacterBuffer(parser);
                    if (parser.getCharacterDataHandler() == PNone.NONE) {
                        return;
                    }
                }
                if (!parser.isBufferText() || utf8Len > parser.getBufferSize()) {
                    parser.clearCharacterBuffer();
                    CallNode.executeUncached(parser.getCharacterDataHandler(), toTs(piece));
                } else {
                    parser.appendCharacterBuffer(piece, utf8Len);
                }
            }

            @Override
            public void comment(char[] ch, int start, int length) {
                int endIdx = currentLocatorCharIdx();
                int startIdx = Math.max(0, endIdx - length - 7);
                if (startIdx < saxChars.length && saxChars[startIdx] != '<') {
                    startIdx = scanBackwardForMarkupStart(endIdx, "<!--");
                }
                callAtEventStart(parser.getCommentHandler(), startIdx, toTs(new String(ch, start, length)));
            }

            @Override
            public void startCDATA() {
                inCdata = true;
                int endIdx = currentLocatorCharIdx();
                callAtEventStart(parser.getStartCdataSectionHandler(), Math.max(0, endIdx - 9));
            }

            @Override
            public void endCDATA() {
                inCdata = false;
                int endIdx = currentLocatorCharIdx();
                callAtEventStart(parser.getEndCdataSectionHandler(), Math.max(0, endIdx - 3));
            }

            @Override
            public void skippedEntity(String name) {
                if (!inInput) {
                    return;
                }
                int endIdx = currentLocatorCharIdx();
                int entityLen = name.length() + 2;
                int startIdx = Math.max(0, endIdx - entityLen);
                ExternalEntityInfo externalEntity = externalEntities.get(name);
                if (externalEntity != null && !resolvedExternalEntities.contains(name) && parser.getExternalEntityRefHandler() != PNone.NONE) {
                    callIntAtEventStart(parser.getExternalEntityRefHandler(), startIdx, PXMLParser.XML_ERROR_EXTERNAL_ENTITY_HANDLING,
                                    toTs(name), parser.getBase() == null ? PNone.NONE : parser.getBase(),
                                    internOptional(normalizeSystemId(externalEntity.systemId)), internOptional(externalEntity.publicId));
                    return;
                }
                callAtEventStart(parser.getSkippedEntityHandler(), startIdx, intern(name), 0);
                updateParserPosition(startIdx);
                keepCurrentPositionForNextCall = true;
                callAtEventStart(parser.getDefaultHandlerExpand(), startIdx, toTs("&" + name + ";"));
            }

            private int currentLocatorCharIdx() {
                if (locator == null) {
                    return 0;
                }
                return saxLines.charIndex(locator.getLineNumber(), locator.getColumnNumber());
            }

            private int scanBackwardForChar(int fromEnd, char target) {
                int i = Math.min(fromEnd - 1, saxChars.length - 1);
                while (i > 0 && saxChars[i] != target) {
                    i--;
                }
                return Math.max(0, i);
            }

            private int scanBackwardForMarkupStart(int fromEnd, String prefixStr) {
                int pLen = prefixStr.length();
                int i = Math.min(fromEnd - pLen, saxChars.length - pLen);
                char first = prefixStr.charAt(0);
                char second = prefixStr.charAt(1);
                while (i > 0) {
                    if (saxChars[i] == first && saxChars[i + 1] == second) {
                        boolean match = true;
                        for (int k = 2; k < pLen; k++) {
                            if (saxChars[i + k] != prefixStr.charAt(k)) {
                                match = false;
                                break;
                            }
                        }
                        if (match) {
                            return i;
                        }
                    }
                    i--;
                }
                return Math.max(0, i);
            }

            void updateParserPosition(int saxCharIdx) {
                if (wrapperPrefixChars > 0) {
                    int origCharIdx = Math.max(decoded.xmlDeclEndCharIdx,
                                    Math.min(decoded.chars.length, decoded.xmlDeclEndCharIdx + (saxCharIdx - wrapperPrefixChars)));
                    int uLine = decoded.lines.lineAt(origCharIdx);
                    int uCol = decoded.lines.columnAt(origCharIdx, uLine);
                    int uByte = decoded.byteOffsetAt(origCharIdx);
                    parser.setPosition(uByte, uLine, uCol);
                    return;
                }
                int docLine = saxLines.lineAt(saxCharIdx);
                int docCol = saxLines.columnAt(saxCharIdx, docLine);
                int uLine = mapInputLine(docLine);
                int uCol = mapInputColumn(docLine, docCol);
                int docByte = decoded.byteOffsetAt(saxCharIdx);
                int uByte = document.firstMark() == XMLFeed.NO_MARK
                                ? docByte
                                : document.sliceBaseByteOffset() + Math.max(0, docByte - document.inputStartByteInDoc());
                parser.setPosition(uByte, uLine, uCol);
            }

            int mapInputLine(int docLine) {
                return Math.max(1, inputLine + docLine - markLine);
            }

            int mapInputColumn(int docLine, int docCol) {
                return Math.max(0, docLine == markLine ? inputColumn + docCol - markColumn : docCol);
            }

            private String elementName(String uri, String localName, String qName) {
                if (parser.getNamespaceSeparator() != null && uri != null && !uri.isEmpty()) {
                    String sep = parser.getNamespaceSeparator().toJavaStringUncached();
                    if (parser.isNamespacePrefixes() && qName != null && !qName.isEmpty()) {
                        int colon = qName.indexOf(':');
                        if (colon > 0) {
                            String prefix = qName.substring(0, colon);
                            return uri + sep + localName + sep + prefix;
                        }
                    }
                    return uri + sep + localName;
                }
                return qName == null || qName.isEmpty() ? localName : qName;
            }

            private String attributeName(Attributes attrs, int i) {
                String uri = attrs.getURI(i);
                String localName = attrs.getLocalName(i);
                String qName = attrs.getQName(i);
                if (parser.getNamespaceSeparator() != null && uri != null && !uri.isEmpty()) {
                    String sep = parser.getNamespaceSeparator().toJavaStringUncached();
                    if (parser.isNamespacePrefixes() && qName != null && !qName.isEmpty()) {
                        int colon = qName.indexOf(':');
                        if (colon > 0) {
                            String prefix = qName.substring(0, colon);
                            return uri + sep + localName + sep + prefix;
                        }
                    }
                    return uri + sep + localName;
                }
                return qName == null || qName.isEmpty() ? localName : qName;
            }

            private Object call(Object handler, Object... args) {
                return callAtEventStart(handler, currentLocatorCharIdx(), args);
            }

            private Object callAtEventStart(Object handler, int eventCharIdx, Object... args) {
                if (!inInput) {
                    return PNone.NO_VALUE;
                }
                if (doctype != null) {
                    startDoctype();
                }
                text = 0;
                if (events++ < parser.getDeliveredEvents()) {
                    return PNone.NO_VALUE;
                }
                return deliver(handler, eventCharIdx, args);
            }

            private Object deliver(Object handler, int eventCharIdx, Object... args) {
                if (!keepCurrentPositionForNextCall) {
                    updateParserPosition(eventCharIdx);
                }
                keepCurrentPositionForNextCall = false;
                if (handler != PNone.NONE) {
                    flushCharacterBuffer(parser);
                    updateParserPosition(eventCharIdx);
                    return CallNode.executeUncached(handler, args);
                }
                return PNone.NO_VALUE;
            }

            private void callInt(Object handler, int zeroErrorCode, Object... args) {
                callIntAtEventStart(handler, currentLocatorCharIdx(), zeroErrorCode, args);
            }

            private void callIntAtEventStart(Object handler, int eventCharIdx, int zeroErrorCode, Object... args) {
                Object result = callAtEventStart(handler, eventCharIdx, args);
                if (result != PNone.NO_VALUE) {
                    long rc = PyLongAsLongNode.executeUncached(result);
                    if (rc == 0) {
                        raiseFormattedExpatError(parser, zeroErrorCode);
                    }
                }
            }

            private TruffleString toTs(String s) {
                return s == null ? T_EMPTY_STRING : toTruffleStringUncached(s);
            }

            private Object intern(String s) {
                TruffleString ts = toTs(s);
                if (parser.getIntern() instanceof PDict dict) {
                    return PyDictSetDefault.executeUncached(dict, ts, ts);
                }
                return ts;
            }

            private Object internOptional(String s) {
                return s == null || s.isEmpty() ? PNone.NONE : intern(s);
            }

            private Object toOptionalTs(String s) {
                return toOptionalTsStatic(s);
            }

            private String normalizeSystemId(String systemId) {
                if (systemId == null || parser.getBase() != null) {
                    return systemId;
                }
                String s = systemId;
                while (s.startsWith("file://")) {
                    s = s.substring("file://".length());
                }
                if (s.startsWith("/")) {
                    int idx = s.lastIndexOf('/');
                    if (idx >= 0 && idx + 1 < s.length()) {
                        return s.substring(idx + 1);
                    }
                }
                return systemId;
            }
        }

        Handler handler = new Handler();
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(parser.getNamespaceSeparator() != null);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            SAXParser saxParser = factory.newSAXParser();
            saxParser.setProperty(JAXP_ENTITY_EXPANSION_LIMIT, ENTITY_EXPANSION_LIMIT_VALUE);
            saxParser.setProperty(JAXP_TOTAL_ENTITY_SIZE_LIMIT, expansionSizeLimit(parser, parser.getFeed().totalLength()));
            saxParser.setProperty(JAXP_ENTITY_REPLACEMENT_LIMIT, ENTITY_REPLACEMENT_LIMIT_VALUE);
            saxParser.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            XMLReader reader = saxParser.getXMLReader();
            setFeatureIfSupported(reader, SAX_EXTERNAL_GENERAL_ENTITIES, false);
            setFeatureIfSupported(reader, SAX_EXTERNAL_PARAMETER_ENTITIES, false);
            setFeatureIfSupported(reader, SAX_LOAD_EXTERNAL_DTD, false);
            reader.setEntityResolver(new EntityResolver2() {
                @Override
                public InputSource getExternalSubset(String name, String baseURI) {
                    return null;
                }

                @Override
                public InputSource resolveEntity(String name, String publicId, String baseURI, String systemId) {
                    if (name != null && !name.isEmpty() && !name.startsWith("[")) {
                        handler.resolvedExternalEntities.add(name);
                        if (parser.getExternalEntityRefHandler() != PNone.NONE) {
                            handler.callInt(parser.getExternalEntityRefHandler(), PXMLParser.XML_ERROR_EXTERNAL_ENTITY_HANDLING,
                                            handler.toTs(name), parser.getBase() == null ? PNone.NONE : parser.getBase(),
                                            handler.internOptional(handler.normalizeSystemId(systemId)), handler.internOptional(publicId));
                        }
                    }
                    return new InputSource(new StringReader(""));
                }

                @Override
                public InputSource resolveEntity(String publicId, String systemId) {
                    return new InputSource(new StringReader(""));
                }
            });
            reader.setContentHandler(handler);
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler);
            reader.setProperty("http://xml.org/sax/properties/declaration-handler", handler);
            reader.setDTDHandler(handler);
            reader.setErrorHandler(new DefaultHandler());
            reader.parse(new InputSource(new CharArrayReader(saxChars)));
            parser.setDelivered(handler.events, handler.text);
            if (document.isWhole() && wrapperPrefixChars == 0) {
                handler.updateParserPosition(saxChars.length);
            } else {
                parser.setCurrentByteIndex(parser.getFeed().totalLength());
                parser.setErrorByteIndex(parser.getCurrentByteIndex());
            }
            if (document.truncated()) {
                boolean madeProgress = parser.getDeliveredEvents() > prevDeliveredEvents || parser.getDeliveredText() > prevDeliveredText;
                parser.getFeed().recordWholeProgress(madeProgress, parser.getFeed().totalLength());
            }
        } catch (SAXParseException e) {
            parser.setDelivered(handler.events, handler.text);
            int errCharIdx = saxLines.charIndex(e.getLineNumber(), e.getColumnNumber());
            int code = mapErrorCode(e, saxChars, errCharIdx, handler.sawRootElement, handler.inCdata);
            errCharIdx = adjustErrorCharIndex(e, code, saxChars, errCharIdx);
            handler.updateParserPosition(errCharIdx);
            if (document.truncated()) {
                boolean madeProgress = parser.getDeliveredEvents() > prevDeliveredEvents || parser.getDeliveredText() > prevDeliveredText;
                parser.getFeed().recordWholeProgress(madeProgress, parser.getFeed().totalLength());
            } else {
                raiseFormattedExpatError(parser, code);
            }
        } catch (PException e) {
            parser.setDelivered(handler.events, handler.text);
            throw e;
        } catch (Exception e) {
            parser.setDelivered(handler.events, handler.text);
            parser.setCurrentByteIndex(parser.getFeed().totalLength());
            parser.setErrorByteIndex(parser.getCurrentByteIndex());
            if (!document.truncated()) {
                raiseFormattedExpatError(parser, PXMLParser.XML_ERROR_UNCLOSED_TOKEN);
            }
        }
    }

    private static Object toOptionalTsStatic(String s) {
        return s == null || s.isEmpty() ? PNone.NONE : toTruffleStringUncached(s);
    }

    private static void raiseFormattedExpatError(PXMLParser parser, int code) {
        String baseMsg = PXMLParser.errorString(code);
        if (baseMsg == null) {
            baseMsg = "syntax error";
        }
        String formatted = baseMsg + ": line " + parser.getCurrentLineNumber() + ", column " + parser.getCurrentColumnNumber();
        TruffleString msg = toTruffleStringUncached(formatted);
        parser.setError(msg, code);
        throw raiseExpatError(null, msg, code, parser.getCurrentByteIndex(), parser.getCurrentLineNumber(), parser.getCurrentColumnNumber());
    }

    private static void raiseExpatErrorAt(PXMLParser parser, int code, int byteIndex, int line, int column) {
        parser.setPosition(byteIndex, line, column);
        raiseFormattedExpatError(parser, code);
    }

    @TruffleBoundary
    private static DecodedDocument decodeDocument(PXMLParser parser, byte[] data, int len, boolean isText, boolean truncated, boolean isExternalEntity) {
        if (isText) {
            int bomBytes = startsWithUtf8Bom(data, len) ? 3 : 0;
            Utf8DecodeResult utf8 = decodeUtf8(parser, data, bomBytes, len, truncated);
            if (utf8 == null) {
                return null;
            }
            XmlDeclParseResult decl = parseLeadingXmlDecl(parser, utf8.chars, isExternalEntity, truncated, EncodingKind.UTF8, bomBytes);
            if (decl == XmlDeclParseResult.NEED_MORE) {
                return null;
            }
            return new DecodedDocument(utf8.chars, bomBytes, EncodingKind.UTF8, false, utf8.pureAscii, decl.info, decl.endCharIdx);
        }

        String explicitEnc = parser.getEncoding() == null ? null : parser.getEncoding().toJavaStringUncached();
        if (explicitEnc != null) {
            return decodeWithExplicitEncoding(parser, data, len, explicitEnc, truncated, isExternalEntity);
        }

        // Autodetect initial byte encoding matching Expat initScan (xmltok.c)
        if (len == 1 && !isExternalEntity) {
            int b = data[0] & 0xFF;
            if (truncated) {
                return null;
            }
            if (b == 0x00 || b == 0x3C || b == 0xFE || b == 0xFF || b == 0xEF) {
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_UNCLOSED_TOKEN, 0, 1, 0);
            }
        }

        EncodingKind initialKind = EncodingKind.UTF8;
        int bomBytes = 0;
        if (len >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
            initialKind = EncodingKind.UTF16BE;
            bomBytes = 2;
        } else if (len >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
            initialKind = EncodingKind.UTF16LE;
            bomBytes = 2;
        } else if (startsWithUtf8Bom(data, len)) {
            initialKind = EncodingKind.UTF8;
            bomBytes = 3;
        } else if (len >= 2 && data[0] == 0) {
            initialKind = EncodingKind.UTF16BE;
            bomBytes = 0;
        } else if (len >= 2 && data[1] == 0 && !isExternalEntity) {
            initialKind = EncodingKind.UTF16LE;
            bomBytes = 0;
        }

        if (initialKind == EncodingKind.UTF16BE || initialKind == EncodingKind.UTF16LE) {
            boolean bigEndian = initialKind == EncodingKind.UTF16BE;
            char[] chars = decodeUtf16(parser, data, bomBytes, len, bigEndian, truncated);
            XmlDeclParseResult decl = parseLeadingXmlDecl(parser, chars, isExternalEntity, truncated, initialKind, bomBytes);
            if (decl == XmlDeclParseResult.NEED_MORE) {
                return null;
            }
            if (decl.info != null && decl.info.encoding != null) {
                String declEnc = decl.info.encoding;
                String lower = declEnc.toLowerCase(Locale.ROOT);
                if (isBuiltinEncoding(lower)) {
                    boolean ok = lower.equals("utf-16") || (bigEndian && lower.equals("utf-16be")) || (!bigEndian && lower.equals("utf-16le"));
                    if (!ok) {
                        int errByte = bomBytes + decl.encodingValueCharIdx * 2;
                        raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INCORRECT_ENCODING, errByte, 1, decl.encodingValueCharIdx);
                    }
                } else {
                    int errByte = bomBytes + decl.encodingValueCharIdx * 2;
                    resolveSingleByteEncoding(parser, declEnc, 1, decl.encodingValueCharIdx, errByte);
                    raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INCORRECT_ENCODING, errByte, 1, decl.encodingValueCharIdx);
                }
            }
            return new DecodedDocument(chars, bomBytes, initialKind, true, false, decl.info, decl.endCharIdx);
        }

        // Initial 1-byte prolog scan before XML declaration switches encoding
        XmlDeclHeaderScan header = scanOneByteXmlDeclHeader(parser, data, bomBytes, len, isExternalEntity, truncated);
        if (header == XmlDeclHeaderScan.NEED_MORE) {
            return null;
        }
        if (header.info != null && header.info.encoding != null) {
            String declEnc = header.info.encoding;
            String lower = declEnc.toLowerCase(Locale.ROOT);
            int encByte = bomBytes + header.encodingValueOffset;
            int encCol = header.encodingValueOffset;
            if (lower.equals("utf-16") || lower.equals("utf-16le") || lower.equals("utf-16be")) {
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INCORRECT_ENCODING, encByte, 1, encCol);
            }
            if (lower.equals("utf-8")) {
                Utf8DecodeResult utf8 = decodeUtf8(parser, data, bomBytes, len, truncated);
                if (utf8 == null) {
                    return null;
                }
                return new DecodedDocument(utf8.chars, bomBytes, EncodingKind.UTF8, false, utf8.pureAscii, header.info, header.endOffset);
            }
            if (lower.equals("us-ascii")) {
                char[] chars = decodeSingleByte(parser, data, bomBytes, len, null, true);
                return new DecodedDocument(chars, bomBytes, EncodingKind.SINGLE_BYTE, false, true, header.info, header.endOffset);
            }
            if (lower.equals("iso-8859-1")) {
                char[] chars = decodeSingleByte(parser, data, bomBytes, len, null, false);
                return new DecodedDocument(chars, bomBytes, EncodingKind.SINGLE_BYTE, true, false, header.info, header.endOffset);
            }
            int[] table = resolveSingleByteEncoding(parser, declEnc, 1, encCol, encByte);
            char[] chars = decodeSingleByte(parser, data, bomBytes, len, table, false);
            return new DecodedDocument(chars, bomBytes, EncodingKind.SINGLE_BYTE, true, false, header.info, header.endOffset);
        }

        // Default UTF-8
        Utf8DecodeResult utf8 = decodeUtf8(parser, data, bomBytes, len, truncated);
        if (utf8 == null) {
            return null;
        }
        XmlDeclParseResult decl = parseLeadingXmlDecl(parser, utf8.chars, isExternalEntity, truncated, EncodingKind.UTF8, bomBytes);
        if (decl == XmlDeclParseResult.NEED_MORE) {
            return null;
        }
        return new DecodedDocument(utf8.chars, bomBytes, EncodingKind.UTF8, false, utf8.pureAscii, decl.info, decl.endCharIdx);
    }

    @TruffleBoundary
    private static DecodedDocument decodeWithExplicitEncoding(PXMLParser parser, byte[] data, int len, String explicitEnc, boolean truncated, boolean isExternalEntity) {
        String lower = explicitEnc.toLowerCase(Locale.ROOT);
        if (lower.equals("utf-8")) {
            int bomBytes = startsWithUtf8Bom(data, len) ? 3 : 0;
            Utf8DecodeResult utf8 = decodeUtf8(parser, data, bomBytes, len, truncated);
            if (utf8 == null) {
                return null;
            }
            XmlDeclParseResult decl = parseLeadingXmlDecl(parser, utf8.chars, isExternalEntity, truncated, EncodingKind.UTF8, bomBytes);
            if (decl == XmlDeclParseResult.NEED_MORE) {
                return null;
            }
            return new DecodedDocument(utf8.chars, bomBytes, EncodingKind.UTF8, false, utf8.pureAscii, decl.info, decl.endCharIdx);
        }
        if (lower.equals("us-ascii")) {
            char[] chars = decodeSingleByte(parser, data, 0, len, null, true);
            XmlDeclParseResult decl = parseLeadingXmlDecl(parser, chars, isExternalEntity, truncated, EncodingKind.SINGLE_BYTE, 0);
            if (decl == XmlDeclParseResult.NEED_MORE) {
                return null;
            }
            return new DecodedDocument(chars, 0, EncodingKind.SINGLE_BYTE, false, true, decl.info, decl.endCharIdx);
        }
        if (lower.equals("iso-8859-1")) {
            char[] chars = decodeSingleByte(parser, data, 0, len, null, false);
            XmlDeclParseResult decl = parseLeadingXmlDecl(parser, chars, isExternalEntity, truncated, EncodingKind.SINGLE_BYTE, 0);
            if (decl == XmlDeclParseResult.NEED_MORE) {
                return null;
            }
            return new DecodedDocument(chars, 0, EncodingKind.SINGLE_BYTE, true, false, decl.info, decl.endCharIdx);
        }
        if (lower.equals("utf-16") || lower.equals("utf-16be") || lower.equals("utf-16le")) {
            if (len < 2 && truncated) {
                return null;
            }
            boolean bigEndian;
            int bomBytes = 0;
            if (lower.equals("utf-16be")) {
                bigEndian = true;
                if (!isExternalEntity && len >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
                    bomBytes = 2;
                }
            } else if (lower.equals("utf-16le")) {
                bigEndian = false;
                if (!isExternalEntity && len >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
                    bomBytes = 2;
                }
            } else {
                if (len >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
                    bigEndian = true;
                    bomBytes = 2;
                } else if (len >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
                    bigEndian = false;
                    bomBytes = 2;
                } else if (len >= 2 && data[1] == 0 && data[0] != 0) {
                    bigEndian = false;
                } else {
                    bigEndian = true;
                }
            }
            EncodingKind kind = bigEndian ? EncodingKind.UTF16BE : EncodingKind.UTF16LE;
            char[] chars = decodeUtf16(parser, data, bomBytes, len, bigEndian, truncated);
            XmlDeclParseResult decl = parseLeadingXmlDecl(parser, chars, isExternalEntity, truncated, kind, bomBytes);
            if (decl == XmlDeclParseResult.NEED_MORE) {
                return null;
            }
            return new DecodedDocument(chars, bomBytes, kind, true, false, decl.info, decl.endCharIdx);
        }
        int[] table = resolveSingleByteEncoding(parser, explicitEnc, 1, 0, 0);
        char[] chars = decodeSingleByte(parser, data, 0, len, table, false);
        XmlDeclParseResult decl = parseLeadingXmlDecl(parser, chars, isExternalEntity, truncated, EncodingKind.SINGLE_BYTE, 0);
        if (decl == XmlDeclParseResult.NEED_MORE) {
            return null;
        }
        return new DecodedDocument(chars, 0, EncodingKind.SINGLE_BYTE, true, false, decl.info, decl.endCharIdx);
    }

    private static boolean startsWithUtf8Bom(byte[] data, int len) {
        return len >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF;
    }

    private static boolean isBuiltinEncoding(String lower) {
        return lower.equals("utf-8") || lower.equals("us-ascii") || lower.equals("iso-8859-1") ||
                        lower.equals("utf-16") || lower.equals("utf-16be") || lower.equals("utf-16le");
    }

    /**
     * Emulates CPython's {@code PyUnknownEncodingHandler} + Expat's {@code XmlInitUnknownEncoding}.
     */
    @TruffleBoundary
    private static int[] resolveSingleByteEncoding(PXMLParser parser, String name, int errLine, int errCol) {
        return resolveSingleByteEncoding(parser, name, errLine, errCol, errCol);
    }

    @TruffleBoundary
    private static int[] resolveSingleByteEncoding(PXMLParser parser, String name, int errLine, int errCol, int errByte) {
        int[] cached = parser.getCachedCustomEncodingTable(name);
        if (cached != null) {
            return cached;
        }
        PythonLanguage language = PythonLanguage.get(null);
        PBytes template = PFactory.createBytes(language, TEMPLATE_BUFFER);
        TruffleString nameTs = toTruffleStringUncached(name);
        Object decodedObj = PyObjectCallMethodObjArgs.executeUncached(template, T_DECODE, nameTs, T_REPLACE);
        TruffleString decodedTs = CastToTruffleStringNode.castKnownStringUncached(decodedObj);
        int cpLen = decodedTs.codePointLengthUncached(TS_ENCODING);
        if (cpLen != 256) {
            throw PRaiseNode.raiseStatic(null, PythonBuiltinClassType.ValueError, T_MULTI_BYTE_ENCODINGS_NOT_SUPPORTED);
        }
        int[] table = new int[256];
        for (int i = 0; i < 256; i++) {
            int cp = decodedTs.codePointAtIndexUncached(i, TS_ENCODING);
            table[i] = cp == 0xFFFD ? -1 : cp;
        }
        for (int i = 0; i < 128; i++) {
            if (!isAsciiOtherOrNonXml(i) && table[i] != i) {
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_UNKNOWN_ENCODING, errByte, errLine, errCol);
            }
        }
        for (int i = 0; i < 256; i++) {
            int c = table[i];
            if (c == -1) {
                continue;
            } else if (c < 0x80) {
                if (!isAsciiOtherOrNonXml(c) && c != i) {
                    raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_UNKNOWN_ENCODING, errByte, errLine, errCol);
                }
            } else if (c > 0xFFFF) {
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_UNKNOWN_ENCODING, errByte, errLine, errCol);
            }
        }
        parser.setCachedCustomEncodingTable(name, table);
        return table;
    }

    /** Matches {@code BT_NONXML} and {@code BT_OTHER} in Expat's {@code asciitab.h}. */
    private static boolean isAsciiOtherOrNonXml(int c) {
        if (c < 0x20) {
            return c != 0x09 && c != 0x0A && c != 0x0D;
        }
        return c == 0x24 || c == 0x40 || c == 0x5C || c == 0x5E || c == 0x60 || c == 0x7B || c == 0x7D || c == 0x7E || c == 0x7F;
    }

    private record Utf8DecodeResult(char[] chars, boolean pureAscii) {
    }

    private static Utf8DecodeResult decodeUtf8(PXMLParser parser, byte[] data, int offset, int end, boolean truncated) {
        char[] out = new char[Math.max(0, end - offset)];
        int outLen = 0;
        boolean pureAscii = true;
        int line = 1;
        int col = 0;
        int pos = offset;
        while (pos < end) {
            int b0 = data[pos] & 0xFF;
            if (b0 < 0x80) {
                if (b0 == 0) {
                    raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
                }
                out[outLen++] = (char) b0;
                if (b0 == '\r') {
                    if (pos + 1 < end && data[pos + 1] == '\n') {
                        out[outLen++] = '\n';
                        pos += 2;
                    } else {
                        pos += 1;
                    }
                    line++;
                    col = 0;
                } else if (b0 == '\n') {
                    line++;
                    col = 0;
                    pos++;
                } else {
                    col++;
                    pos++;
                }
                continue;
            }
            pureAscii = false;
            if (b0 < 0xC2 || b0 > 0xF4) {
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
            }
            int needed = b0 <= 0xDF ? 2 : b0 <= 0xEF ? 3 : 4;
            int avail = end - pos;
            int checkLimit = Math.min(needed, avail);
            for (int k = 1; k < checkLimit; k++) {
                int bk = data[pos + k] & 0xFF;
                if ((bk & 0xC0) != 0x80) {
                    raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
                }
                if (k == 1) {
                    if ((b0 == 0xE0 && bk < 0xA0) || (b0 == 0xED && bk >= 0xA0) ||
                                    (b0 == 0xF0 && bk < 0x90) || (b0 == 0xF4 && bk >= 0x90)) {
                        raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
                    }
                }
            }
            if (avail < needed) {
                if (truncated) {
                    break;
                }
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_PARTIAL_CHAR, pos, line, col);
            }
            int cp;
            if (needed == 2) {
                cp = ((b0 & 0x1F) << 6) | (data[pos + 1] & 0x3F);
            } else if (needed == 3) {
                cp = ((b0 & 0x0F) << 12) | ((data[pos + 1] & 0x3F) << 6) | (data[pos + 2] & 0x3F);
                if (cp == 0xFFFE || cp == 0xFFFF) {
                    raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
                }
            } else {
                cp = ((b0 & 0x07) << 18) | ((data[pos + 1] & 0x3F) << 12) | ((data[pos + 2] & 0x3F) << 6) | (data[pos + 3] & 0x3F);
            }
            if (cp <= 0xFFFF) {
                out[outLen++] = (char) cp;
            } else {
                out[outLen++] = Character.highSurrogate(cp);
                out[outLen++] = Character.lowSurrogate(cp);
            }
            col++;
            pos += needed;
        }
        return new Utf8DecodeResult(outLen == out.length ? out : Arrays.copyOf(out, outLen), pureAscii);
    }

    private static char[] decodeSingleByte(PXMLParser parser, byte[] data, int offset, int end, int[] table, boolean asciiOnly) {
        char[] out = new char[Math.max(0, end - offset)];
        int outLen = 0;
        int line = 1;
        int col = 0;
        for (int pos = offset; pos < end; pos++) {
            int b = data[pos] & 0xFF;
            if (b == 0 || (asciiOnly && b >= 0x80)) {
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
            }
            int cp = table != null ? table[b] : b;
            if (cp < 0 || cp == 0xFFFE || cp == 0xFFFF) {
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
            }
            out[outLen++] = (char) cp;
            if (cp == '\r') {
                if (pos + 1 < end && (data[pos + 1] & 0xFF) == '\n') {
                    out[outLen++] = '\n';
                    pos++;
                }
                line++;
                col = 0;
            } else if (cp == '\n') {
                line++;
                col = 0;
            } else {
                col++;
            }
        }
        return outLen == out.length ? out : Arrays.copyOf(out, outLen);
    }

    private static char[] decodeUtf16(PXMLParser parser, byte[] data, int offset, int end, boolean bigEndian, boolean truncated) {
        char[] out = new char[Math.max(0, (end - offset) / 2)];
        int outLen = 0;
        int line = 1;
        int col = 0;
        int pos = offset;
        while (pos + 1 < end) {
            int u = readUtf16Unit(data, pos, bigEndian);
            if (u == 0 || u == 0xFFFE || u == 0xFFFF || (u >= 0xDC00 && u <= 0xDFFF)) {
                raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
            }
            if (u >= 0xD800 && u <= 0xDBFF) {
                if (pos + 3 >= end) {
                    if (truncated) {
                        return Arrays.copyOf(out, outLen);
                    }
                    raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_UNCLOSED_TOKEN, pos, line, col);
                }
                int u2 = readUtf16Unit(data, pos + 2, bigEndian);
                if (u2 < 0xDC00 || u2 > 0xDFFF) {
                    raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_INVALID_TOKEN, pos, line, col);
                }
                out[outLen++] = (char) u;
                out[outLen++] = (char) u2;
                col++;
                pos += 4;
                continue;
            }
            out[outLen++] = (char) u;
            if (u == '\r') {
                if (pos + 3 < end && readUtf16Unit(data, pos + 2, bigEndian) == '\n') {
                    out[outLen++] = '\n';
                    pos += 4;
                } else {
                    pos += 2;
                }
                line++;
                col = 0;
            } else if (u == '\n') {
                line++;
                col = 0;
                pos += 2;
            } else {
                col++;
                pos += 2;
            }
        }
        if (pos < end && !truncated) {
            raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_UNCLOSED_TOKEN, pos, line, col);
        }
        return outLen == out.length ? out : Arrays.copyOf(out, outLen);
    }

    private static int readUtf16Unit(byte[] data, int pos, boolean bigEndian) {
        int b0 = data[pos] & 0xFF;
        int b1 = data[pos + 1] & 0xFF;
        return bigEndian ? ((b0 << 8) | b1) : (b0 | (b1 << 8));
    }

    private static final class XmlDeclHeaderScan {
        static final XmlDeclHeaderScan NEED_MORE = new XmlDeclHeaderScan(null, 0, 0);
        static final XmlDeclHeaderScan NONE = new XmlDeclHeaderScan(null, 0, 0);

        final XmlDeclInfo info;
        final int encodingValueOffset;
        final int endOffset;

        XmlDeclHeaderScan(XmlDeclInfo info, int encodingValueOffset, int endOffset) {
            this.info = info;
            this.encodingValueOffset = encodingValueOffset;
            this.endOffset = endOffset;
        }
    }

    /**
     * Scans an ASCII-encoded {@code <?xml ...?>} header at the start of a 1-byte stream before the
     * declared encoding is activated. Non-ASCII bytes inside {@code <?xml ...?>} (such as UTF-8
     * {@code U+0085} in {@code MalformedInputTest.test2}) fall back to the UTF-8 XMLDecl validator.
     */
    private static XmlDeclHeaderScan scanOneByteXmlDeclHeader(PXMLParser parser, byte[] data, int offset, int end, boolean isExternalEntity, boolean truncated) {
        int avail = end - offset;
        if (avail < 5) {
            if (truncated && startsWithPrefix(data, offset, end, "<?xml")) {
                return XmlDeclHeaderScan.NEED_MORE;
            }
            return XmlDeclHeaderScan.NONE;
        }
        if (data[offset] != '<' || data[offset + 1] != '?' || data[offset + 2] != 'x' || data[offset + 3] != 'm' || data[offset + 4] != 'l') {
            return XmlDeclHeaderScan.NONE;
        }
        if (avail == 5) {
            return truncated ? XmlDeclHeaderScan.NEED_MORE : XmlDeclHeaderScan.NONE;
        }
        int b5 = data[offset + 5] & 0xFF;
        if (!isXmlSpace(b5) && b5 != '?') {
            // Processing instruction like <?xml-stylesheet ...?>, not an XML declaration.
            return XmlDeclHeaderScan.NONE;
        }
        int qEnd = -1;
        for (int i = offset + 5; i < end; i++) {
            int b = data[i] & 0xFF;
            if (b >= 0x80 || b == 0) {
                return XmlDeclHeaderScan.NONE;
            }
            if (b == '>' && data[i - 1] == '?') {
                qEnd = i + 1;
                break;
            }
        }
        if (qEnd < 0) {
            if (truncated) {
                return XmlDeclHeaderScan.NEED_MORE;
            }
            raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_UNCLOSED_TOKEN, offset, 1, 0);
        }
        char[] headerChars = new char[qEnd - offset];
        for (int i = 0; i < headerChars.length; i++) {
            headerChars[i] = (char) (data[offset + i] & 0x7F);
        }
        XmlDeclParseResult parsed = parseLeadingXmlDecl(parser, headerChars, isExternalEntity, truncated, EncodingKind.SINGLE_BYTE, offset);
        return new XmlDeclHeaderScan(parsed.info, parsed.encodingValueCharIdx, parsed.endCharIdx);
    }

    private static boolean startsWithPrefix(byte[] data, int offset, int end, String prefix) {
        for (int i = 0; i < end - offset && i < prefix.length(); i++) {
            if ((data[offset + i] & 0xFF) != prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static final class XmlDeclParseResult {
        static final XmlDeclParseResult NEED_MORE = new XmlDeclParseResult(null, 0, 0);
        static final XmlDeclParseResult NONE = new XmlDeclParseResult(null, 0, 0);

        final XmlDeclInfo info;
        final int encodingValueCharIdx;
        final int endCharIdx;

        XmlDeclParseResult(XmlDeclInfo info, int encodingValueCharIdx, int endCharIdx) {
            this.info = info;
            this.encodingValueCharIdx = encodingValueCharIdx;
            this.endCharIdx = endCharIdx;
        }
    }

    /**
     * Strictly validates XML 1.0 {@code XMLDecl} (for root documents) or {@code TextDecl} (for
     * external entities).
     */
    private static XmlDeclParseResult parseLeadingXmlDecl(PXMLParser parser, char[] chars, boolean isExternalEntity, boolean truncated, EncodingKind kind, int bomBytes) {
        int len = chars.length;
        if (len < 5) {
            if (truncated && charsMatchPrefix(chars, "<?xml")) {
                return XmlDeclParseResult.NEED_MORE;
            }
            return XmlDeclParseResult.NONE;
        }
        if (chars[0] != '<' || chars[1] != '?' || chars[2] != 'x' || chars[3] != 'm' || chars[4] != 'l') {
            return XmlDeclParseResult.NONE;
        }
        if (len == 5) {
            return truncated ? XmlDeclParseResult.NEED_MORE : XmlDeclParseResult.NONE;
        }
        char c5 = chars[5];
        if (!isXmlSpace(c5) && c5 != '?') {
            if (isXmlNameChar(c5)) {
                // Target like <?xml-stylesheet ...?>; Xerces will reject reserved <?XML...?> variants.
                return XmlDeclParseResult.NONE;
            }
            raiseDeclErrorAt(parser, chars, 5, isExternalEntity, kind, bomBytes);
        }
        int declEnd = -1;
        for (int i = 5; i + 1 < len; i++) {
            if (chars[i] == '?' && chars[i + 1] == '>') {
                declEnd = i + 2;
                break;
            }
        }
        if (declEnd < 0) {
            if (truncated) {
                return XmlDeclParseResult.NEED_MORE;
            }
            raiseExpatErrorAt(parser, PXMLParser.XML_ERROR_UNCLOSED_TOKEN, bomBytes, 1, 0);
        }

        int limit = declEnd - 2;
        int idx = 5;
        String version = null;
        String encoding = null;
        int encodingValueIdx = 0;
        int standaloneInt = -1;

        idx = skipXmlSpace(chars, idx, limit);
        if (idx == 5) {
            raiseDeclErrorAt(parser, chars, idx, isExternalEntity, kind, bomBytes);
        }

        // 1. version (required in XMLDecl, optional in TextDecl)
        if (regionMatches(chars, idx, limit, "version")) {
            idx += "version".length();
            idx = skipXmlSpace(chars, idx, limit);
            if (idx >= limit || chars[idx] != '=') {
                raiseDeclErrorAt(parser, chars, idx, isExternalEntity, kind, bomBytes);
            }
            idx = skipXmlSpace(chars, idx + 1, limit);
            if (idx >= limit || (chars[idx] != '"' && chars[idx] != '\'')) {
                raiseDeclErrorAt(parser, chars, idx, isExternalEntity, kind, bomBytes);
            }
            char quote = chars[idx++];
            int valStart = idx;
            while (idx < limit && chars[idx] != quote) {
                idx++;
            }
            if (idx >= limit) {
                raiseDeclErrorAt(parser, chars, valStart, isExternalEntity, kind, bomBytes);
            }
            version = new String(chars, valStart, idx - valStart);
            if (!isValidXmlVersion(version)) {
                raiseDeclErrorAt(parser, chars, valStart, isExternalEntity, kind, bomBytes);
            }
            idx++;
            int beforeSpace = idx;
            idx = skipXmlSpace(chars, idx, limit);
            if (idx < limit && idx == beforeSpace) {
                raiseDeclErrorAt(parser, chars, idx, isExternalEntity, kind, bomBytes);
            }
        } else if (!isExternalEntity) {
            raiseDeclErrorAt(parser, chars, idx, false, kind, bomBytes);
        }

        // 2. encoding (optional in XMLDecl, required in TextDecl)
        if (idx < limit && regionMatches(chars, idx, limit, "encoding")) {
            idx += "encoding".length();
            idx = skipXmlSpace(chars, idx, limit);
            if (idx >= limit || chars[idx] != '=') {
                raiseDeclErrorAt(parser, chars, idx, isExternalEntity, kind, bomBytes);
            }
            idx = skipXmlSpace(chars, idx + 1, limit);
            if (idx >= limit || (chars[idx] != '"' && chars[idx] != '\'')) {
                raiseDeclErrorAt(parser, chars, idx, isExternalEntity, kind, bomBytes);
            }
            char quote = chars[idx];
            encodingValueIdx = idx;
            idx++;
            int valStart = idx;
            while (idx < limit && chars[idx] != quote) {
                idx++;
            }
            if (idx >= limit) {
                raiseDeclErrorAt(parser, chars, valStart, isExternalEntity, kind, bomBytes);
            }
            encoding = new String(chars, valStart, idx - valStart);
            if (!isValidXmlEncodingName(encoding)) {
                raiseDeclErrorAt(parser, chars, valStart, isExternalEntity, kind, bomBytes);
            }
            idx++;
            int beforeSpace = idx;
            idx = skipXmlSpace(chars, idx, limit);
            if (idx < limit && idx == beforeSpace) {
                raiseDeclErrorAt(parser, chars, idx, isExternalEntity, kind, bomBytes);
            }
        } else if (isExternalEntity) {
            raiseDeclErrorAt(parser, chars, idx, true, kind, bomBytes);
        }

        // 3. standalone (optional in XMLDecl, forbidden in TextDecl)
        if (idx < limit && !isExternalEntity && regionMatches(chars, idx, limit, "standalone")) {
            idx += "standalone".length();
            idx = skipXmlSpace(chars, idx, limit);
            if (idx >= limit || chars[idx] != '=') {
                raiseDeclErrorAt(parser, chars, idx, false, kind, bomBytes);
            }
            idx = skipXmlSpace(chars, idx + 1, limit);
            if (idx >= limit || (chars[idx] != '"' && chars[idx] != '\'')) {
                raiseDeclErrorAt(parser, chars, idx, false, kind, bomBytes);
            }
            char quote = chars[idx++];
            int valStart = idx;
            while (idx < limit && chars[idx] != quote) {
                idx++;
            }
            if (idx >= limit) {
                raiseDeclErrorAt(parser, chars, valStart, false, kind, bomBytes);
            }
            String sa = new String(chars, valStart, idx - valStart);
            if ("yes".equals(sa)) {
                standaloneInt = 1;
            } else if ("no".equals(sa)) {
                standaloneInt = 0;
            } else {
                raiseDeclErrorAt(parser, chars, valStart, false, kind, bomBytes);
            }
            idx++;
            idx = skipXmlSpace(chars, idx, limit);
        }

        if (idx != limit) {
            raiseDeclErrorAt(parser, chars, idx, isExternalEntity, kind, bomBytes);
        }
        return new XmlDeclParseResult(new XmlDeclInfo(version, encoding, standaloneInt), encodingValueIdx, declEnd);
    }

    private static void raiseDeclErrorAt(PXMLParser parser, char[] chars, int charIdx, boolean isExternalEntity, EncodingKind kind, int bomBytes) {
        LineTable lt = new LineTable(chars);
        int line = lt.lineAt(charIdx);
        int col = lt.columnAt(charIdx, line);
        int byteIdx = switch (kind) {
            case SINGLE_BYTE -> bomBytes + charIdx;
            case UTF16LE, UTF16BE -> bomBytes + charIdx * 2;
            case UTF8 -> bomBytes + utf8ByteLength(chars, 0, Math.min(charIdx, chars.length));
            default -> throw CompilerDirectives.shouldNotReachHere();
        };
        raiseExpatErrorAt(parser, isExternalEntity ? PXMLParser.XML_ERROR_TEXT_DECL : PXMLParser.XML_ERROR_XML_DECL, byteIdx, line, col);
    }

    private static int utf8ByteLength(char[] chars, int from, int to) {
        int bytes = 0;
        for (int i = from; i < to; i++) {
            char c = chars[i];
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < to && Character.isLowSurrogate(chars[i + 1])) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    private static boolean charsMatchPrefix(char[] chars, String prefix) {
        for (int i = 0; i < chars.length && i < prefix.length(); i++) {
            if (chars[i] != prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean regionMatches(char[] chars, int offset, int limit, String target) {
        if (offset + target.length() > limit) {
            return false;
        }
        for (int i = 0; i < target.length(); i++) {
            if (chars[offset + i] != target.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static int skipXmlSpace(char[] chars, int start, int limit) {
        int i = start;
        while (i < limit && isXmlSpace(chars[i])) {
            i++;
        }
        return i;
    }

    private static boolean isXmlSpace(int c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static boolean isValidXmlVersion(String v) {
        if (!v.startsWith("1.") || v.length() < 3) {
            return false;
        }
        for (int i = 2; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidXmlEncodingName(String enc) {
        if (enc.isEmpty()) {
            return false;
        }
        char first = enc.charAt(0);
        if (!((first >= 'A' && first <= 'Z') || (first >= 'a' && first <= 'z'))) {
            return false;
        }
        for (int i = 1; i < enc.length(); i++) {
            char c = enc.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-')) {
                return false;
            }
        }
        return true;
    }

    private static boolean isXmlNameStartChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == ':' || c == '_' || c >= 0xC0;
    }

    private static boolean isXmlNameChar(char c) {
        return isXmlNameStartChar(c) || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == 0xB7;
    }

    /**
     * Iteratively converts a normalized SAX DTD content model string (e.g. {@code "(a,(b|c?)*)"})
     * into Expat's nested {@code (type, quant, name, children)} Python tuple representation while
     * enforcing Python's recursion limit without growing the Java call stack.
     */
    @TruffleBoundary
    private static PTuple parseElementContentModel(String model) {
        PythonContext context = PythonContext.get(null);
        PythonLanguage language = context.getLanguage();
        PythonContext.PythonThreadState threadState = context.getThreadState(language);
        int maxDepth = Math.max(1, context.getSysModuleState().getRecursionLimit() - Math.max(threadState.pythonCallDepth, threadState.recursionDepth));
        PTuple emptyTuple = PFactory.createTuple(language, EMPTY_OBJECT_ARRAY);

        String s = model == null ? "" : model.trim();
        if ("EMPTY".equals(s)) {
            return PFactory.createTuple(language, new Object[]{PXMLParser.XML_CTYPE_EMPTY, PXMLParser.XML_CQUANT_NONE, PNone.NONE, emptyTuple});
        }
        if ("ANY".equals(s)) {
            return PFactory.createTuple(language, new Object[]{PXMLParser.XML_CTYPE_ANY, PXMLParser.XML_CQUANT_NONE, PNone.NONE, emptyTuple});
        }
        if (s.startsWith("(#PCDATA")) {
            int quant = s.endsWith("*") ? PXMLParser.XML_CQUANT_REP : PXMLParser.XML_CQUANT_NONE;
            int closeParen = s.lastIndexOf(')');
            String inner = closeParen > 8 ? s.substring(8, closeParen) : "";
            List<Object> mixedChildren = new ArrayList<>();
            int idx = 0;
            while (idx < inner.length()) {
                char c = inner.charAt(idx);
                if (c == '|' || isXmlSpace(c)) {
                    idx++;
                    continue;
                }
                if (2 > maxDepth) {
                    throw PRaiseNode.raiseStatic(null, PythonBuiltinClassType.RecursionError, ErrorMessages.MAXIMUM_RECURSION_DEPTH_EXCEEDED);
                }
                int start = idx;
                while (idx < inner.length() && inner.charAt(idx) != '|' && !isXmlSpace(inner.charAt(idx))) {
                    idx++;
                }
                TruffleString childName = toTruffleStringUncached(inner.substring(start, idx));
                mixedChildren.add(PFactory.createTuple(language, new Object[]{PXMLParser.XML_CTYPE_NAME, PXMLParser.XML_CQUANT_NONE, childName, emptyTuple}));
            }
            PTuple childrenTuple = mixedChildren.isEmpty() ? emptyTuple : PFactory.createTuple(language, mixedChildren.toArray());
            return PFactory.createTuple(language, new Object[]{PXMLParser.XML_CTYPE_MIXED, quant, PNone.NONE, childrenTuple});
        }

        final class GroupFrame {
            int type;
            final List<Object> children = new ArrayList<>();
        }

        ArrayDeque<GroupFrame> stack = new ArrayDeque<>();
        int i = 0;
        int len = s.length();
        while (i < len) {
            char c = s.charAt(i);
            if (isXmlSpace(c)) {
                i++;
                continue;
            }
            if (c == '(') {
                if (stack.size() + 1 >= maxDepth) {
                    throw PRaiseNode.raiseStatic(null, PythonBuiltinClassType.RecursionError, ErrorMessages.MAXIMUM_RECURSION_DEPTH_EXCEEDED);
                }
                stack.push(new GroupFrame());
                i++;
            } else if (c == ',') {
                if (!stack.isEmpty()) {
                    stack.peek().type = PXMLParser.XML_CTYPE_SEQ;
                }
                i++;
            } else if (c == '|') {
                if (!stack.isEmpty()) {
                    stack.peek().type = PXMLParser.XML_CTYPE_CHOICE;
                }
                i++;
            } else if (c == ')') {
                i++;
                int quant = PXMLParser.XML_CQUANT_NONE;
                if (i < len) {
                    quant = quantifierFromChar(s.charAt(i));
                    if (quant != PXMLParser.XML_CQUANT_NONE) {
                        i++;
                    }
                }
                GroupFrame frame = stack.isEmpty() ? new GroupFrame() : stack.pop();
                int ctype = frame.type == 0 ? PXMLParser.XML_CTYPE_SEQ : frame.type;
                PTuple childrenTuple = frame.children.isEmpty() ? emptyTuple : PFactory.createTuple(language, frame.children.toArray());
                PTuple groupTuple = PFactory.createTuple(language, new Object[]{ctype, quant, PNone.NONE, childrenTuple});
                if (stack.isEmpty()) {
                    return groupTuple;
                }
                stack.peek().children.add(groupTuple);
            } else {
                if (stack.size() + 1 >= maxDepth) {
                    throw PRaiseNode.raiseStatic(null, PythonBuiltinClassType.RecursionError, ErrorMessages.MAXIMUM_RECURSION_DEPTH_EXCEEDED);
                }
                int start = i;
                while (i < len) {
                    char ch = s.charAt(i);
                    if (ch == ',' || ch == '|' || ch == ')' || ch == '(' || ch == '?' || ch == '*' || ch == '+' || isXmlSpace(ch)) {
                        break;
                    }
                    i++;
                }
                String childName = s.substring(start, i);
                int quant = PXMLParser.XML_CQUANT_NONE;
                if (i < len) {
                    quant = quantifierFromChar(s.charAt(i));
                    if (quant != PXMLParser.XML_CQUANT_NONE) {
                        i++;
                    }
                }
                PTuple leaf = PFactory.createTuple(language, new Object[]{PXMLParser.XML_CTYPE_NAME, quant, toTruffleStringUncached(childName), emptyTuple});
                if (stack.isEmpty()) {
                    return leaf;
                }
                stack.peek().children.add(leaf);
            }
        }
        return PFactory.createTuple(language, new Object[]{PXMLParser.XML_CTYPE_ANY, PXMLParser.XML_CQUANT_NONE, PNone.NONE, emptyTuple});
    }

    private static int quantifierFromChar(char c) {
        return switch (c) {
            case '?' -> PXMLParser.XML_CQUANT_OPT;
            case '*' -> PXMLParser.XML_CQUANT_REP;
            case '+' -> PXMLParser.XML_CQUANT_PLUS;
            default -> PXMLParser.XML_CQUANT_NONE;
        };
    }

    private static boolean isNegativeInteger(Object value) {
        return value instanceof Integer i && i < 0 || value instanceof Long l && l < 0 || value instanceof PInt i && i.isNegative();
    }

    private static void ensureRootParser(PXMLParser parser, Node raisingNode) {
        if (!parser.isRootParser()) {
            throw raiseExpatError(raisingNode, ErrorMessages.PARSER_MUST_BE_ROOT_PARSER, PXMLParser.XML_ERROR_INVALID_ARGUMENT, 0, 1, 0);
        }
    }

    private static String expansionSizeLimit(PXMLParser parser, int directBytes) {
        int processLimit = Integer.parseInt(TOTAL_ENTITY_SIZE_LIMIT_VALUE);
        long threshold = parser.getExpansionProtectionActivationThreshold();
        if (threshold < 0) {
            return Integer.toString(processLimit);
        }
        double factorLimit = directBytes * (parser.getExpansionProtectionMaximumAmplification() - 1.0);
        double thresholdLimit = Math.max(0.0, threshold - (double) directBytes);
        double requestedLimit = Math.max(factorLimit, thresholdLimit);
        int limit = requestedLimit >= processLimit ? processLimit : Math.max(1, (int) Math.ceil(requestedLimit));
        return Integer.toString(limit);
    }

    private static String getParserLimit(String property, int defaultLimit) {
        String configuredLimit = System.getProperty(property);
        if (configuredLimit != null) {
            try {
                int limit = Integer.parseInt(configuredLimit);
                if (limit > 0 && limit < defaultLimit) {
                    return configuredLimit;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return Integer.toString(defaultLimit);
    }

    private static void setFeatureIfSupported(XMLReader reader, String feature, boolean value) {
        try {
            reader.setFeature(feature, value);
        } catch (Exception ignored) {
        }
    }

    private record ExternalEntityInfo(String systemId, String publicId) {
    }

    private record XmlDeclInfo(String version, String encoding, int standalone) {
    }

    private static boolean detectDoctypeHasInternalSubset(char[] chars) {
        String doctypeStart = "<!DOCTYPE";
        int idx = indexOf(chars, doctypeStart);
        if (idx < 0) {
            return false;
        }
        int after = idx + doctypeStart.length();
        if (after >= chars.length || !isXmlSpace(chars[after])) {
            return false;
        }
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        for (int i = after + 1; i < chars.length; i++) {
            char ch = chars[i];
            if (ch == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
            } else if (ch == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (!inSingleQuote && !inDoubleQuote) {
                if (ch == '[') {
                    return true;
                }
                if (ch == '>') {
                    return false;
                }
            }
        }
        return false;
    }

    private static int indexOf(char[] chars, String target) {
        int max = chars.length - target.length();
        for (int i = 0; i <= max; i++) {
            if (regionMatches(chars, i, chars.length, target)) {
                return i;
            }
        }
        return -1;
    }

    /** The encoding the document declares, or null. */
    @TruffleBoundary
    static String detectXmlDeclEncoding(byte[] data) {
        if (data.length == 0) {
            return null;
        }
        String text;
        if ((data.length >= 2 && data[0] == (byte) 0xfe && data[1] == (byte) 0xff) ||
                        (data.length >= 4 && data[0] == 0 && data[1] == '<' && data[2] == 0 && data[3] == '?')) {
            text = new String(data, StandardCharsets.UTF_16BE);
        } else if ((data.length >= 2 && data[0] == (byte) 0xff && data[1] == (byte) 0xfe) ||
                        (data.length >= 4 && data[0] == '<' && data[1] == 0 && data[2] == '?' && data[3] == 0)) {
            text = new String(data, StandardCharsets.UTF_16LE);
        } else {
            text = new String(data, StandardCharsets.ISO_8859_1);
        }
        if (!text.isEmpty() && text.charAt(0) == '\ufeff') {
            text = text.substring(1);
        }
        int end = text.indexOf("?>");
        if (end < 0) {
            return null;
        }
        String decl = text.substring(0, end + 2);
        if (!decl.startsWith("<?xml") || decl.length() <= 5 || !isXmlSpace(decl.charAt(5))) {
            return null;
        }
        return extractXmlDeclAttr(decl, "encoding");
    }

    private static String extractXmlDeclAttr(String decl, String attr) {
        int idx = decl.indexOf(attr);
        if (idx < 0) {
            return null;
        }
        int pos = idx + attr.length();
        while (pos < decl.length() && isXmlSpace(decl.charAt(pos))) {
            pos++;
        }
        if (pos >= decl.length() || decl.charAt(pos) != '=') {
            return null;
        }
        pos++;
        while (pos < decl.length() && isXmlSpace(decl.charAt(pos))) {
            pos++;
        }
        if (pos >= decl.length()) {
            return null;
        }
        char quote = decl.charAt(pos);
        if (quote != '\'' && quote != '"') {
            return null;
        }
        int end = decl.indexOf(quote, pos + 1);
        if (end < 0) {
            return null;
        }
        return decl.substring(pos + 1, end);
    }

    @TruffleBoundary
    private static PException raiseExpatError(Node raisingNode, TruffleString msg, int code, int byteIndex, int line, int column) {
        PythonLanguage language = PythonLanguage.get(raisingNode);
        PBaseException exc = PFactory.createBaseException(language, PythonBuiltinClassType.PyExpatError, msg, EMPTY_OBJECT_ARRAY);
        exc.setAttribute(T_CODE, code);
        exc.setAttribute(T_LINENO, line);
        exc.setAttribute(T_OFFSET, column);
        exc.setAttribute(T_MESSAGE, msg);
        exc.setAttribute(T_BYTEINDEX, byteIndex);
        throw PRaiseNode.raiseExceptionObjectStatic(raisingNode, exc, false);
    }

    private static int mapErrorCode(SAXParseException e, char[] saxChars, int errCharIdx, boolean sawRootElement, boolean inCdata) {
        String message = e.getMessage();
        if (message == null) {
            return PXMLParser.XML_ERROR_SYNTAX;
        }
        if (isEntityAmplificationLimitError(message)) {
            return PXMLParser.XML_ERROR_AMPLIFICATION_LIMIT_BREACH;
        }
        if (message.contains("XML declaration") || message.contains("version is required") || message.contains("standalone document declaration")) {
            return PXMLParser.XML_ERROR_XML_DECL;
        }
        if (message.contains("processing instruction target matching")) {
            return PXMLParser.XML_ERROR_MISPLACED_XML_PI;
        }
        if (message.contains("Premature end of file")) {
            return PXMLParser.XML_ERROR_NO_ELEMENTS;
        }
        if (message.contains("matching end-tag")) {
            return PXMLParser.XML_ERROR_TAG_MISMATCH;
        }
        if (message.contains("already specified for element")) {
            return PXMLParser.XML_ERROR_DUPLICATE_ATTRIBUTE;
        }
        if (message.contains("following the root element") || message.contains("trailing section")) {
            return PXMLParser.XML_ERROR_JUNK_AFTER_DOC_ELEMENT;
        }
        if (message.contains("is not bound")) {
            return PXMLParser.XML_ERROR_UNBOUND_PREFIX;
        }
        if (message.contains("Character reference")) {
            return PXMLParser.XML_ERROR_BAD_CHAR_REF;
        }
        if (message.contains("entity") && message.contains("not declared")) {
            return PXMLParser.XML_ERROR_UNDEFINED_ENTITY;
        }
        if (message.contains("Content is not allowed in prolog")) {
            if (errCharIdx < saxChars.length && isXmlNameStartChar(saxChars[errCharIdx])) {
                int j = errCharIdx + 1;
                while (j < saxChars.length && isXmlNameChar(saxChars[j])) {
                    j++;
                }
                if (j < saxChars.length && !isXmlSpace(saxChars[j])) {
                    return PXMLParser.XML_ERROR_INVALID_TOKEN;
                }
            }
            return PXMLParser.XML_ERROR_SYNTAX;
        }
        if (message.contains("start and end within the same entity") || message.contains("must be terminated")) {
            if (inCdata) {
                return PXMLParser.XML_ERROR_UNCLOSED_CDATA_SECTION;
            }
            if (hasUnclosedTagAtEnd(saxChars)) {
                return PXMLParser.XML_ERROR_UNCLOSED_TOKEN;
            }
            return sawRootElement ? PXMLParser.XML_ERROR_NO_ELEMENTS : PXMLParser.XML_ERROR_UNCLOSED_TOKEN;
        }
        if (message.contains("invalid XML character")) {
            return PXMLParser.XML_ERROR_INVALID_TOKEN;
        }
        return PXMLParser.XML_ERROR_SYNTAX;
    }

    private static int adjustErrorCharIndex(SAXParseException e, int code, char[] saxChars, int errCharIdx) {
        String message = e.getMessage();
        if (message == null) {
            return errCharIdx;
        }
        if (code == PXMLParser.XML_ERROR_UNDEFINED_ENTITY) {
            int firstQuote = message.indexOf('"');
            int secondQuote = firstQuote >= 0 ? message.indexOf('"', firstQuote + 1) : -1;
            if (firstQuote >= 0 && secondQuote > firstQuote + 1) {
                int entityRefLen = (secondQuote - firstQuote - 1) + 2;
                return Math.max(0, errCharIdx - entityRefLen);
            }
        }
        if (code == PXMLParser.XML_ERROR_UNCLOSED_TOKEN && errCharIdx == saxChars.length) {
            int lastLt = saxChars.length - 1;
            while (lastLt >= 0 && saxChars[lastLt] != '<') {
                lastLt--;
            }
            if (lastLt >= 0) {
                return lastLt;
            }
        }
        if (code == PXMLParser.XML_ERROR_INVALID_TOKEN && message.contains("Content is not allowed in prolog") &&
                        errCharIdx < saxChars.length && isXmlNameStartChar(saxChars[errCharIdx])) {
            int j = errCharIdx + 1;
            while (j < saxChars.length && isXmlNameChar(saxChars[j])) {
                j++;
            }
            if (j < saxChars.length && !isXmlSpace(saxChars[j])) {
                return j;
            }
        }
        return errCharIdx;
    }

    private static boolean hasUnclosedTagAtEnd(char[] chars) {
        for (int i = chars.length - 1; i >= 0; i--) {
            if (chars[i] == '>') {
                return false;
            }
            if (chars[i] == '<') {
                return true;
            }
        }
        return false;
    }

    private static boolean isEntityAmplificationLimitError(String message) {
        return message.contains("JAXP00010001") || message.contains("JAXP00010004") || message.contains("JAXP00010007") || message.contains("entityExpansionLimit") ||
                        message.contains("totalEntitySizeLimit") || message.contains("entityReplacementLimit");
    }
}
