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

import com.oracle.graal.python.builtins.objects.PNone;
import com.oracle.graal.python.builtins.objects.object.PythonBuiltinObject;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.object.Shape;
import com.oracle.truffle.api.strings.TruffleString;

public final class PXMLParser extends PythonBuiltinObject {
    public static final int XML_PARAM_ENTITY_PARSING_NEVER = 0;
    public static final int XML_PARAM_ENTITY_PARSING_UNLESS_STANDALONE = 1;
    public static final int XML_PARAM_ENTITY_PARSING_ALWAYS = 2;

    // Content model types (pyexpat.model)
    public static final int XML_CTYPE_EMPTY = 1;
    public static final int XML_CTYPE_ANY = 2;
    public static final int XML_CTYPE_MIXED = 3;
    public static final int XML_CTYPE_NAME = 4;
    public static final int XML_CTYPE_CHOICE = 5;
    public static final int XML_CTYPE_SEQ = 6;

    // Content model quantifiers (pyexpat.model)
    public static final int XML_CQUANT_NONE = 0;
    public static final int XML_CQUANT_OPT = 1;
    public static final int XML_CQUANT_REP = 2;
    public static final int XML_CQUANT_PLUS = 3;

    // Expat error codes (1..43 matching Expat 2.6.0 / CPython pyexpat.errors)
    public static final int XML_ERROR_NO_MEMORY = 1;
    public static final int XML_ERROR_SYNTAX = 2;
    public static final int XML_ERROR_NO_ELEMENTS = 3;
    public static final int XML_ERROR_INVALID_TOKEN = 4;
    public static final int XML_ERROR_UNCLOSED_TOKEN = 5;
    public static final int XML_ERROR_PARTIAL_CHAR = 6;
    public static final int XML_ERROR_TAG_MISMATCH = 7;
    public static final int XML_ERROR_DUPLICATE_ATTRIBUTE = 8;
    public static final int XML_ERROR_JUNK_AFTER_DOC_ELEMENT = 9;
    public static final int XML_ERROR_PARAM_ENTITY_REF = 10;
    public static final int XML_ERROR_UNDEFINED_ENTITY = 11;
    public static final int XML_ERROR_RECURSIVE_ENTITY_REF = 12;
    public static final int XML_ERROR_ASYNC_ENTITY = 13;
    public static final int XML_ERROR_BAD_CHAR_REF = 14;
    public static final int XML_ERROR_BINARY_ENTITY_REF = 15;
    public static final int XML_ERROR_ATTRIBUTE_EXTERNAL_ENTITY_REF = 16;
    public static final int XML_ERROR_MISPLACED_XML_PI = 17;
    public static final int XML_ERROR_UNKNOWN_ENCODING = 18;
    public static final int XML_ERROR_INCORRECT_ENCODING = 19;
    public static final int XML_ERROR_UNCLOSED_CDATA_SECTION = 20;
    public static final int XML_ERROR_EXTERNAL_ENTITY_HANDLING = 21;
    public static final int XML_ERROR_NOT_STANDALONE = 22;
    public static final int XML_ERROR_UNEXPECTED_STATE = 23;
    public static final int XML_ERROR_ENTITY_DECLARED_IN_PE = 24;
    public static final int XML_ERROR_FEATURE_REQUIRES_XML_DTD = 25;
    public static final int XML_ERROR_CANT_CHANGE_FEATURE_ONCE_PARSING = 26;
    public static final int XML_ERROR_UNBOUND_PREFIX = 27;
    public static final int XML_ERROR_UNDECLARING_PREFIX = 28;
    public static final int XML_ERROR_INCOMPLETE_PE = 29;
    public static final int XML_ERROR_XML_DECL = 30;
    public static final int XML_ERROR_TEXT_DECL = 31;
    public static final int XML_ERROR_PUBLICID = 32;
    public static final int XML_ERROR_SUSPENDED = 33;
    public static final int XML_ERROR_NOT_SUSPENDED = 34;
    public static final int XML_ERROR_ABORTED = 35;
    public static final int XML_ERROR_FINISHED = 36;
    public static final int XML_ERROR_SUSPEND_PE = 37;
    public static final int XML_ERROR_RESERVED_PREFIX_XML = 38;
    public static final int XML_ERROR_RESERVED_PREFIX_XMLNS = 39;
    public static final int XML_ERROR_RESERVED_NAMESPACE_URI = 40;
    public static final int XML_ERROR_INVALID_ARGUMENT = 41;
    public static final int XML_ERROR_NO_BUFFER = 42;
    public static final int XML_ERROR_AMPLIFICATION_LIMIT_BREACH = 43;

    public static final String XML_ERROR_AMPLIFICATION_LIMIT_BREACH_MESSAGE = "limit on input amplification factor (from DTD and entities) breached";

    record ErrorEntry(int code, String name, String message) {
    }

    static final ErrorEntry[] ERROR_ENTRIES = {
                    new ErrorEntry(XML_ERROR_NO_MEMORY, "XML_ERROR_NO_MEMORY", "out of memory"),
                    new ErrorEntry(XML_ERROR_SYNTAX, "XML_ERROR_SYNTAX", "syntax error"),
                    new ErrorEntry(XML_ERROR_NO_ELEMENTS, "XML_ERROR_NO_ELEMENTS", "no element found"),
                    new ErrorEntry(XML_ERROR_INVALID_TOKEN, "XML_ERROR_INVALID_TOKEN", "not well-formed (invalid token)"),
                    new ErrorEntry(XML_ERROR_UNCLOSED_TOKEN, "XML_ERROR_UNCLOSED_TOKEN", "unclosed token"),
                    new ErrorEntry(XML_ERROR_PARTIAL_CHAR, "XML_ERROR_PARTIAL_CHAR", "partial character"),
                    new ErrorEntry(XML_ERROR_TAG_MISMATCH, "XML_ERROR_TAG_MISMATCH", "mismatched tag"),
                    new ErrorEntry(XML_ERROR_DUPLICATE_ATTRIBUTE, "XML_ERROR_DUPLICATE_ATTRIBUTE", "duplicate attribute"),
                    new ErrorEntry(XML_ERROR_JUNK_AFTER_DOC_ELEMENT, "XML_ERROR_JUNK_AFTER_DOC_ELEMENT", "junk after document element"),
                    new ErrorEntry(XML_ERROR_PARAM_ENTITY_REF, "XML_ERROR_PARAM_ENTITY_REF", "illegal parameter entity reference"),
                    new ErrorEntry(XML_ERROR_UNDEFINED_ENTITY, "XML_ERROR_UNDEFINED_ENTITY", "undefined entity"),
                    new ErrorEntry(XML_ERROR_RECURSIVE_ENTITY_REF, "XML_ERROR_RECURSIVE_ENTITY_REF", "recursive entity reference"),
                    new ErrorEntry(XML_ERROR_ASYNC_ENTITY, "XML_ERROR_ASYNC_ENTITY", "asynchronous entity"),
                    new ErrorEntry(XML_ERROR_BAD_CHAR_REF, "XML_ERROR_BAD_CHAR_REF", "reference to invalid character number"),
                    new ErrorEntry(XML_ERROR_BINARY_ENTITY_REF, "XML_ERROR_BINARY_ENTITY_REF", "reference to binary entity"),
                    new ErrorEntry(XML_ERROR_ATTRIBUTE_EXTERNAL_ENTITY_REF, "XML_ERROR_ATTRIBUTE_EXTERNAL_ENTITY_REF", "reference to external entity in attribute"),
                    new ErrorEntry(XML_ERROR_MISPLACED_XML_PI, "XML_ERROR_MISPLACED_XML_PI", "XML or text declaration not at start of entity"),
                    new ErrorEntry(XML_ERROR_UNKNOWN_ENCODING, "XML_ERROR_UNKNOWN_ENCODING", "unknown encoding"),
                    new ErrorEntry(XML_ERROR_INCORRECT_ENCODING, "XML_ERROR_INCORRECT_ENCODING", "encoding specified in XML declaration is incorrect"),
                    new ErrorEntry(XML_ERROR_UNCLOSED_CDATA_SECTION, "XML_ERROR_UNCLOSED_CDATA_SECTION", "unclosed CDATA section"),
                    new ErrorEntry(XML_ERROR_EXTERNAL_ENTITY_HANDLING, "XML_ERROR_EXTERNAL_ENTITY_HANDLING", "error in processing external entity reference"),
                    new ErrorEntry(XML_ERROR_NOT_STANDALONE, "XML_ERROR_NOT_STANDALONE", "document is not standalone"),
                    new ErrorEntry(XML_ERROR_UNEXPECTED_STATE, "XML_ERROR_UNEXPECTED_STATE", "unexpected parser state - please send a bug report"),
                    new ErrorEntry(XML_ERROR_ENTITY_DECLARED_IN_PE, "XML_ERROR_ENTITY_DECLARED_IN_PE", "entity declared in parameter entity"),
                    new ErrorEntry(XML_ERROR_FEATURE_REQUIRES_XML_DTD, "XML_ERROR_FEATURE_REQUIRES_XML_DTD", "requested feature requires XML_DTD support in Expat"),
                    new ErrorEntry(XML_ERROR_CANT_CHANGE_FEATURE_ONCE_PARSING, "XML_ERROR_CANT_CHANGE_FEATURE_ONCE_PARSING", "cannot change setting once parsing has begun"),
                    new ErrorEntry(XML_ERROR_UNBOUND_PREFIX, "XML_ERROR_UNBOUND_PREFIX", "unbound prefix"),
                    new ErrorEntry(XML_ERROR_UNDECLARING_PREFIX, "XML_ERROR_UNDECLARING_PREFIX", "must not undeclare prefix"),
                    new ErrorEntry(XML_ERROR_INCOMPLETE_PE, "XML_ERROR_INCOMPLETE_PE", "incomplete markup in parameter entity"),
                    new ErrorEntry(XML_ERROR_XML_DECL, "XML_ERROR_XML_DECL", "XML declaration not well-formed"),
                    new ErrorEntry(XML_ERROR_TEXT_DECL, "XML_ERROR_TEXT_DECL", "text declaration not well-formed"),
                    new ErrorEntry(XML_ERROR_PUBLICID, "XML_ERROR_PUBLICID", "illegal character(s) in public id"),
                    new ErrorEntry(XML_ERROR_SUSPENDED, "XML_ERROR_SUSPENDED", "parser suspended"),
                    new ErrorEntry(XML_ERROR_NOT_SUSPENDED, "XML_ERROR_NOT_SUSPENDED", "parser not suspended"),
                    new ErrorEntry(XML_ERROR_ABORTED, "XML_ERROR_ABORTED", "parsing aborted"),
                    new ErrorEntry(XML_ERROR_FINISHED, "XML_ERROR_FINISHED", "parsing finished"),
                    new ErrorEntry(XML_ERROR_SUSPEND_PE, "XML_ERROR_SUSPEND_PE", "cannot suspend in external parameter entity"),
                    new ErrorEntry(XML_ERROR_RESERVED_PREFIX_XML, "XML_ERROR_RESERVED_PREFIX_XML", "reserved prefix (xml) must not be undeclared or bound to another namespace name"),
                    new ErrorEntry(XML_ERROR_RESERVED_PREFIX_XMLNS, "XML_ERROR_RESERVED_PREFIX_XMLNS", "reserved prefix (xmlns) must not be declared or undeclared"),
                    new ErrorEntry(XML_ERROR_RESERVED_NAMESPACE_URI, "XML_ERROR_RESERVED_NAMESPACE_URI", "prefix must not be bound to one of the reserved namespace names"),
                    new ErrorEntry(XML_ERROR_INVALID_ARGUMENT, "XML_ERROR_INVALID_ARGUMENT", "invalid argument"),
                    new ErrorEntry(XML_ERROR_NO_BUFFER, "XML_ERROR_NO_BUFFER", "a successful prior call to function XML_GetBuffer is required"),
                    new ErrorEntry(XML_ERROR_AMPLIFICATION_LIMIT_BREACH, "XML_ERROR_AMPLIFICATION_LIMIT_BREACH", XML_ERROR_AMPLIFICATION_LIMIT_BREACH_MESSAGE),
    };

    public static String errorString(int code) {
        if (code >= 1 && code <= ERROR_ENTRIES.length) {
            return ERROR_ENTRIES[code - 1].message();
        }
        return null;
    }

    private final TruffleString namespaceSeparator;

    @SuppressWarnings("unused") private PXMLParser parent;
    private boolean bufferText;
    private boolean namespacePrefixes;
    private boolean orderedAttributes;
    private boolean specifiedAttributes;
    private int bufferSize = 8192;
    private int bufferUsed;
    private StringBuilder characterBuffer;

    private int currentByteIndex = -1;
    private int currentLineNumber = 1;
    private int currentColumnNumber;
    private int errorByteIndex = -1;
    private int errorLineNumber = 1;
    private int errorColumnNumber;

    private boolean started;
    private boolean finished;
    private boolean foreignDTD;
    private int paramEntityParsing = XML_PARAM_ENTITY_PARSING_NEVER;
    private boolean reparseDeferralEnabled = true;
    /** Events other than text the program has received, and the characters of text after the last of them. */
    private long deliveredEvents;
    private long deliveredText;
    private boolean rootParser = true;
    private boolean externalDtdEntity;
    private long expansionProtectionActivationThreshold = 8L * 1024 * 1024;
    private double expansionProtectionMaximumAmplification = 100.0;

    private XMLFeed feed = new XMLFeed();
    /** The error that ended parsing, null if there was none. */
    private TruffleString errorMessage;
    private int errorCode;
    private TruffleString base;
    private TruffleString encoding;
    private String cachedCustomEncodingName;
    private int[] cachedCustomEncodingTable;
    private Object intern;

    private Object startElementHandler = PNone.NONE;
    private Object endElementHandler = PNone.NONE;
    private Object processingInstructionHandler = PNone.NONE;
    private Object characterDataHandler = PNone.NONE;
    private Object unparsedEntityDeclHandler = PNone.NONE;
    private Object notationDeclHandler = PNone.NONE;
    private Object startNamespaceDeclHandler = PNone.NONE;
    private Object endNamespaceDeclHandler = PNone.NONE;
    private Object commentHandler = PNone.NONE;
    private Object startCdataSectionHandler = PNone.NONE;
    private Object endCdataSectionHandler = PNone.NONE;
    private Object defaultHandler = PNone.NONE;
    private Object defaultHandlerExpand = PNone.NONE;
    private Object notStandaloneHandler = PNone.NONE;
    private Object externalEntityRefHandler = PNone.NONE;
    private Object startDoctypeDeclHandler = PNone.NONE;
    private Object endDoctypeDeclHandler = PNone.NONE;
    private Object entityDeclHandler = PNone.NONE;
    private Object xmlDeclHandler = PNone.NONE;
    private Object elementDeclHandler = PNone.NONE;
    private Object attlistDeclHandler = PNone.NONE;
    private Object skippedEntityHandler = PNone.NONE;

    public PXMLParser(Object cls, Shape instanceShape, TruffleString namespaceSeparator) {
        super(cls, instanceShape);
        this.namespaceSeparator = namespaceSeparator;
    }

    public void copyFromParent(PXMLParser parentParser, boolean isExternalDtd) {
        this.parent = parentParser;
        this.rootParser = false;
        this.externalDtdEntity = isExternalDtd;
        this.feed.useWhole();
        this.bufferText = parentParser.bufferText;
        this.bufferSize = parentParser.bufferSize;
        this.bufferUsed = 0;
        this.orderedAttributes = parentParser.orderedAttributes;
        this.specifiedAttributes = parentParser.specifiedAttributes;
        this.namespacePrefixes = parentParser.namespacePrefixes;
        this.reparseDeferralEnabled = parentParser.reparseDeferralEnabled;
        this.paramEntityParsing = parentParser.paramEntityParsing;
        this.expansionProtectionActivationThreshold = parentParser.expansionProtectionActivationThreshold;
        this.expansionProtectionMaximumAmplification = parentParser.expansionProtectionMaximumAmplification;
        this.startElementHandler = parentParser.startElementHandler;
        this.endElementHandler = parentParser.endElementHandler;
        this.processingInstructionHandler = parentParser.processingInstructionHandler;
        this.characterDataHandler = parentParser.characterDataHandler;
        this.unparsedEntityDeclHandler = parentParser.unparsedEntityDeclHandler;
        this.notationDeclHandler = parentParser.notationDeclHandler;
        this.startNamespaceDeclHandler = parentParser.startNamespaceDeclHandler;
        this.endNamespaceDeclHandler = parentParser.endNamespaceDeclHandler;
        this.commentHandler = parentParser.commentHandler;
        this.startCdataSectionHandler = parentParser.startCdataSectionHandler;
        this.endCdataSectionHandler = parentParser.endCdataSectionHandler;
        this.defaultHandler = parentParser.defaultHandler;
        this.defaultHandlerExpand = parentParser.defaultHandlerExpand;
        this.notStandaloneHandler = parentParser.notStandaloneHandler;
        this.externalEntityRefHandler = parentParser.externalEntityRefHandler;
        this.startDoctypeDeclHandler = parentParser.startDoctypeDeclHandler;
        this.endDoctypeDeclHandler = parentParser.endDoctypeDeclHandler;
        this.entityDeclHandler = parentParser.entityDeclHandler;
        this.xmlDeclHandler = parentParser.xmlDeclHandler;
        this.elementDeclHandler = parentParser.elementDeclHandler;
        this.attlistDeclHandler = parentParser.attlistDeclHandler;
        this.skippedEntityHandler = parentParser.skippedEntityHandler;
    }

    public TruffleString getNamespaceSeparator() {
        return namespaceSeparator;
    }

    public boolean isBufferText() {
        return bufferText;
    }

    public void setBufferText(boolean bufferText) {
        this.bufferText = bufferText;
    }

    @TruffleBoundary
    public void appendCharacterBuffer(String chunk, int utf8ByteLength) {
        if (characterBuffer == null) {
            characterBuffer = new StringBuilder(Math.min(bufferSize, 8192));
        }
        characterBuffer.append(chunk);
        bufferUsed += utf8ByteLength;
    }

    @TruffleBoundary
    public String takeCharacterBuffer() {
        if (characterBuffer == null || bufferUsed == 0) {
            bufferUsed = 0;
            return null;
        }
        String result = characterBuffer.toString();
        characterBuffer.setLength(0);
        bufferUsed = 0;
        return result;
    }

    public void clearCharacterBuffer() {
        if (characterBuffer != null) {
            resetStringBuilder(characterBuffer);
        }
        bufferUsed = 0;
    }

    @TruffleBoundary
    private static void resetStringBuilder(StringBuilder sb) {
        sb.setLength(0);
    }

    public boolean isNamespacePrefixes() {
        return namespacePrefixes;
    }

    public void setNamespacePrefixes(boolean namespacePrefixes) {
        this.namespacePrefixes = namespacePrefixes;
    }

    public boolean isOrderedAttributes() {
        return orderedAttributes;
    }

    public void setOrderedAttributes(boolean orderedAttributes) {
        this.orderedAttributes = orderedAttributes;
    }

    public boolean isSpecifiedAttributes() {
        return specifiedAttributes;
    }

    public void setSpecifiedAttributes(boolean specifiedAttributes) {
        this.specifiedAttributes = specifiedAttributes;
    }

    public int getBufferSize() {
        return bufferSize;
    }

    public void setBufferSize(int bufferSize) {
        this.bufferSize = bufferSize;
    }

    public int getBufferUsed() {
        return bufferUsed;
    }

    public void setBufferUsed(int bufferUsed) {
        this.bufferUsed = bufferUsed;
    }

    public int getCurrentByteIndex() {
        return currentByteIndex;
    }

    public void setCurrentByteIndex(int currentByteIndex) {
        this.currentByteIndex = currentByteIndex;
    }

    public int getCurrentLineNumber() {
        return currentLineNumber;
    }

    public void setCurrentLineNumber(int currentLineNumber) {
        this.currentLineNumber = currentLineNumber;
    }

    public int getCurrentColumnNumber() {
        return currentColumnNumber;
    }

    public void setCurrentColumnNumber(int currentColumnNumber) {
        this.currentColumnNumber = currentColumnNumber;
    }

    public int getErrorByteIndex() {
        return errorByteIndex;
    }

    public void setErrorByteIndex(int errorByteIndex) {
        this.errorByteIndex = errorByteIndex;
    }

    public int getErrorLineNumber() {
        return errorLineNumber;
    }

    public void setErrorLineNumber(int errorLineNumber) {
        this.errorLineNumber = errorLineNumber;
    }

    public int getErrorColumnNumber() {
        return errorColumnNumber;
    }

    public void setErrorColumnNumber(int errorColumnNumber) {
        this.errorColumnNumber = errorColumnNumber;
    }

    public void setPosition(int byteIndex, int line, int column) {
        this.currentByteIndex = byteIndex;
        this.currentLineNumber = line;
        this.currentColumnNumber = column;
        this.errorByteIndex = byteIndex;
        this.errorLineNumber = line;
        this.errorColumnNumber = column;
    }

    public boolean isStarted() {
        return started;
    }

    public void setStarted(boolean started) {
        this.started = started;
    }

    public boolean isFinished() {
        return finished;
    }

    public void setFinished(boolean finished) {
        this.finished = finished;
    }

    public boolean isForeignDTD() {
        return foreignDTD;
    }

    public void setForeignDTD(boolean foreignDTD) {
        this.foreignDTD = foreignDTD;
    }

    public int getParamEntityParsing() {
        return paramEntityParsing;
    }

    public void setParamEntityParsing(int paramEntityParsing) {
        this.paramEntityParsing = paramEntityParsing;
    }

    public boolean isReparseDeferralEnabled() {
        return reparseDeferralEnabled;
    }

    public void setReparseDeferralEnabled(boolean reparseDeferralEnabled) {
        this.reparseDeferralEnabled = reparseDeferralEnabled;
    }

    public long getDeliveredEvents() {
        return deliveredEvents;
    }

    public long getDeliveredText() {
        return deliveredText;
    }

    /** Input that ends inside a character can fail before the events that were already received, so this never goes back. */
    public void setDelivered(long events, long text) {
        if (events > deliveredEvents || events == deliveredEvents && text > deliveredText) {
            this.deliveredEvents = events;
            this.deliveredText = text;
        }
    }

    public boolean isRootParser() {
        return rootParser;
    }

    public void setRootParser(boolean rootParser) {
        this.rootParser = rootParser;
    }

    public boolean isExternalDtdEntity() {
        return externalDtdEntity;
    }

    public long getExpansionProtectionActivationThreshold() {
        return expansionProtectionActivationThreshold;
    }

    public void setExpansionProtectionActivationThreshold(long expansionProtectionActivationThreshold) {
        this.expansionProtectionActivationThreshold = expansionProtectionActivationThreshold;
    }

    public double getExpansionProtectionMaximumAmplification() {
        return expansionProtectionMaximumAmplification;
    }

    public void setExpansionProtectionMaximumAmplification(double expansionProtectionMaximumAmplification) {
        this.expansionProtectionMaximumAmplification = expansionProtectionMaximumAmplification;
    }

    XMLFeed getFeed() {
        return feed;
    }

    /** Lets go of the input. */
    void dropFeed() {
        feed = null;
    }

    public TruffleString getErrorMessage() {
        return errorMessage;
    }

    public int getErrorCode() {
        return errorCode;
    }

    public void setError(TruffleString message, int code) {
        this.errorMessage = message;
        this.errorCode = code;
    }

    public TruffleString getBase() {
        return base;
    }

    public void setBase(TruffleString base) {
        this.base = base;
    }

    public TruffleString getEncoding() {
        return encoding;
    }

    public void setEncoding(TruffleString encoding) {
        this.encoding = encoding;
    }

    int[] getCachedCustomEncodingTable(String name) {
        if (cachedCustomEncodingName != null && cachedCustomEncodingName.equals(name)) {
            return cachedCustomEncodingTable;
        }
        return null;
    }

    void setCachedCustomEncodingTable(String name, int[] table) {
        this.cachedCustomEncodingName = name;
        this.cachedCustomEncodingTable = table;
    }

    public Object getIntern() {
        return intern;
    }

    public void setIntern(Object intern) {
        this.intern = intern;
    }

    public Object getStartElementHandler() {
        return startElementHandler;
    }

    public void setStartElementHandler(Object startElementHandler) {
        this.startElementHandler = startElementHandler;
    }

    public Object getEndElementHandler() {
        return endElementHandler;
    }

    public void setEndElementHandler(Object endElementHandler) {
        this.endElementHandler = endElementHandler;
    }

    public Object getProcessingInstructionHandler() {
        return processingInstructionHandler;
    }

    public void setProcessingInstructionHandler(Object processingInstructionHandler) {
        this.processingInstructionHandler = processingInstructionHandler;
    }

    public Object getCharacterDataHandler() {
        return characterDataHandler;
    }

    public void setCharacterDataHandler(Object characterDataHandler) {
        this.characterDataHandler = characterDataHandler;
    }

    public Object getUnparsedEntityDeclHandler() {
        return unparsedEntityDeclHandler;
    }

    public void setUnparsedEntityDeclHandler(Object unparsedEntityDeclHandler) {
        this.unparsedEntityDeclHandler = unparsedEntityDeclHandler;
    }

    public Object getNotationDeclHandler() {
        return notationDeclHandler;
    }

    public void setNotationDeclHandler(Object notationDeclHandler) {
        this.notationDeclHandler = notationDeclHandler;
    }

    public Object getStartNamespaceDeclHandler() {
        return startNamespaceDeclHandler;
    }

    public void setStartNamespaceDeclHandler(Object startNamespaceDeclHandler) {
        this.startNamespaceDeclHandler = startNamespaceDeclHandler;
    }

    public Object getEndNamespaceDeclHandler() {
        return endNamespaceDeclHandler;
    }

    public void setEndNamespaceDeclHandler(Object endNamespaceDeclHandler) {
        this.endNamespaceDeclHandler = endNamespaceDeclHandler;
    }

    public Object getCommentHandler() {
        return commentHandler;
    }

    public void setCommentHandler(Object commentHandler) {
        this.commentHandler = commentHandler;
    }

    public Object getStartCdataSectionHandler() {
        return startCdataSectionHandler;
    }

    public void setStartCdataSectionHandler(Object startCdataSectionHandler) {
        this.startCdataSectionHandler = startCdataSectionHandler;
    }

    public Object getEndCdataSectionHandler() {
        return endCdataSectionHandler;
    }

    public void setEndCdataSectionHandler(Object endCdataSectionHandler) {
        this.endCdataSectionHandler = endCdataSectionHandler;
    }

    public Object getDefaultHandler() {
        return defaultHandler;
    }

    public void setDefaultHandler(Object defaultHandler) {
        this.defaultHandler = defaultHandler;
    }

    public Object getDefaultHandlerExpand() {
        return defaultHandlerExpand;
    }

    public void setDefaultHandlerExpand(Object defaultHandlerExpand) {
        this.defaultHandlerExpand = defaultHandlerExpand;
    }

    public Object getNotStandaloneHandler() {
        return notStandaloneHandler;
    }

    public void setNotStandaloneHandler(Object notStandaloneHandler) {
        this.notStandaloneHandler = notStandaloneHandler;
    }

    public Object getExternalEntityRefHandler() {
        return externalEntityRefHandler;
    }

    public void setExternalEntityRefHandler(Object externalEntityRefHandler) {
        this.externalEntityRefHandler = externalEntityRefHandler;
    }

    public Object getStartDoctypeDeclHandler() {
        return startDoctypeDeclHandler;
    }

    public void setStartDoctypeDeclHandler(Object startDoctypeDeclHandler) {
        this.startDoctypeDeclHandler = startDoctypeDeclHandler;
    }

    public Object getEndDoctypeDeclHandler() {
        return endDoctypeDeclHandler;
    }

    public void setEndDoctypeDeclHandler(Object endDoctypeDeclHandler) {
        this.endDoctypeDeclHandler = endDoctypeDeclHandler;
    }

    public Object getEntityDeclHandler() {
        return entityDeclHandler;
    }

    public void setEntityDeclHandler(Object entityDeclHandler) {
        this.entityDeclHandler = entityDeclHandler;
    }

    public Object getXmlDeclHandler() {
        return xmlDeclHandler;
    }

    public void setXmlDeclHandler(Object xmlDeclHandler) {
        this.xmlDeclHandler = xmlDeclHandler;
    }

    public Object getElementDeclHandler() {
        return elementDeclHandler;
    }

    public void setElementDeclHandler(Object elementDeclHandler) {
        this.elementDeclHandler = elementDeclHandler;
    }

    public Object getAttlistDeclHandler() {
        return attlistDeclHandler;
    }

    public void setAttlistDeclHandler(Object attlistDeclHandler) {
        this.attlistDeclHandler = attlistDeclHandler;
    }

    public Object getSkippedEntityHandler() {
        return skippedEntityHandler;
    }

    public void setSkippedEntityHandler(Object skippedEntityHandler) {
        this.skippedEntityHandler = skippedEntityHandler;
    }
}
