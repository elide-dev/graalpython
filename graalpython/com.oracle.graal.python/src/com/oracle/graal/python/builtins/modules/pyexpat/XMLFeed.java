/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/**
 * Cuts an XML document that arrives in pieces into documents a SAX parser can read, so that ordinary
 * input is parsed once. A SAX parser cannot stop in the middle of a document and go on later. The
 * complete tokens of each new piece are therefore put between the start tags open at that point and
 * the matching end tags:
 *
 * <pre>
 * prolog  &lt;a>&lt;b>  MARK  new input  MARK  &lt;/b>&lt;/a>
 * </pre>
 *
 * Only the events between the marks belong to the input. A mark is a processing instruction and is
 * recognized by its ordinal, so input containing the same instruction does no harm.
 * <p>
 * Some documents are instead parsed from their start each time, less often as they grow: those with
 * an internal DTD subset, because all their entities must count towards one expansion limit, and
 * those in an encoding whose markup cannot be found byte by byte.
 */
final class XMLFeed {
    private static final byte[] MARK = ascii("<?graalpy-feed?>");
    private static final byte[] EMPTY_ELEMENT = ascii("<graalpy/>");
    private static final byte[] XML_DECLARATION = ascii("<?xml");
    private static final byte[] BYTE_ORDER_MARK = {(byte) 0xef, (byte) 0xbb, (byte) 0xbf};
    static final int MARK_LENGTH = MARK.length;
    static final int NO_MARK = 0;

    /** Up to this many bytes are parsed again for any new input, however short. */
    private static final int REPEAT_FREELY = 16 * 1024;

    /**
     * @param firstMark which processing instruction precedes the new input, {@link #NO_MARK} if it
     *            starts the document
     * @param lastMark which processing instruction follows the new input, {@link #NO_MARK} if it
     *            ends the document
     * @param truncated whether the document may stop anywhere, so that an error may not be one
     */
    record Document(byte[] bytes, int length, int firstMark, int lastMark, boolean truncated) {
        /** Whether the program's document starts and ends with this one. */
        boolean isWhole() {
            return firstMark == NO_MARK && lastMark == NO_MARK;
        }
    }

    /** For input that does not go through a feed. */
    static final Document WHOLE_DOCUMENT = new Document(null, 0, NO_MARK, NO_MARK, false);

    private static final class Bytes {
        byte[] array = new byte[256];
        int length;

        void add(byte[] source, int from, int to) {
            int needed = Math.addExact(length, to - from);
            if (needed > array.length) {
                array = Arrays.copyOf(array, (int) Math.max(needed, Math.min(array.length * 2L, Integer.MAX_VALUE - 8)));
            }
            System.arraycopy(source, from, array, length, to - from);
            length = needed;
        }

        void add(byte[] source) {
            add(source, 0, source.length);
        }

        void add(Bytes source) {
            add(source.array, 0, source.length);
        }
    }

    private enum Token {
        TEXT,
        /** Markup whose first bytes do not tell its kind yet. */
        MARKUP,
        START_TAG,
        END_TAG,
        INSTRUCTION,
        COMMENT,
        CDATA,
        DECLARATION
    }

    /** The input not handed out yet, or all of it if {@link #whole}. */
    private Bytes input = new Bytes();
    private int total;
    /** Whether the program feeds strings. Their encoding is not the one the document declares. */
    private boolean text;
    private boolean whole;
    private int wholeParsed;

    // The scanner. Input before position is scanned, input before complete can be handed out.
    private Token token = Token.TEXT;
    private int tokenStart;
    private int position;
    private int complete;
    private byte quote;
    private boolean inReference;
    private boolean encodingChecked;
    private int instructions;

    // What the scanned input leaves open.
    private final Bytes prolog = new Bytes();
    private int prologInstructions;
    private final Bytes openTags = new Bytes();
    private int[] openTagStarts = new int[16];
    private int depth;
    private boolean rootStarted;
    private boolean rootEnded;

    /** What precedes the new input in the next document, null if nothing was handed out yet. */
    private Bytes prefix;
    private int prefixInstructions;

    /** Where in the program's document the input not handed out yet starts. */
    int line = 1;
    int column;

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    void add(byte[] chunk, boolean isText) {
        if (total == 0) {
            text = isText;
        }
        total = Math.addExact(total, chunk.length);
        input.add(chunk);
    }

    int totalLength() {
        return total;
    }

    boolean isText() {
        return text;
    }

    /** Parses the document from its start each time. */
    void useWhole() {
        if (!whole) {
            whole = true;
            Bytes all = new Bytes();
            all.add(prolog);
            all.add(input);
            input = all;
        }
    }

    /**
     * The complete tokens that arrived since the last call, or null if parsing can wait.
     *
     * @param encoding the encoding the program gave, or null
     */
    Document next(String encoding, boolean deferReparse) {
        if (!whole) {
            scan(encoding);
        }
        if (whole) {
            if (input.length == wholeParsed || (deferReparse && canWait(input.length - wholeParsed, wholeParsed))) {
                return null;
            }
            wholeParsed = input.length;
            return new Document(input.array, input.length, NO_MARK, NO_MARK, true);
        }
        if (complete == 0 || (deferReparse && canWait(complete, prefix == null ? 0 : prefix.length))) {
            return null;
        }
        Bytes document = new Bytes();
        int firstMark = startDocument(document);
        document.add(input.array, 0, complete);
        document.add(MARK);
        int lastMark = firstMark == NO_MARK ? instructions + 1 : firstMark + instructions + 1;
        if (!rootStarted) {
            document.add(EMPTY_ELEMENT);
            endProlog(complete);
        }
        for (int i = depth - 1; i >= 0; i--) {
            addEndTag(document, openTagStarts[i]);
        }

        prefix = new Bytes();
        prefix.add(prolog);
        prefix.add(openTags);
        if (rootEnded) {
            prefix.add(EMPTY_ELEMENT);
        }
        prefixInstructions = prologInstructions;
        instructions = 0;
        Bytes rest = new Bytes();
        rest.add(input.array, complete, input.length);
        input = rest;
        position -= complete;
        tokenStart -= complete;
        complete = 0;
        return new Document(document.array, document.length, firstMark, lastMark, false);
    }

    /** The rest of the document, or null if everything was handed out and the document is complete. */
    Document last(String encoding) {
        if (!whole && prefix != null) {
            scan(encoding);
        }
        if (whole || prefix == null) {
            return new Document(input.array, input.length, NO_MARK, NO_MARK, false);
        }
        if (rootEnded && input.length == 0) {
            return null;
        }
        Bytes document = new Bytes();
        int firstMark = startDocument(document);
        document.add(input);
        return new Document(document.array, document.length, firstMark, NO_MARK, false);
    }

    /** Whether so little is new that parsing the repeated part again would take most of the time. */
    private static boolean canWait(int added, int repeated) {
        return added < (repeated - REPEAT_FREELY) / 2;
    }

    private int startDocument(Bytes document) {
        if (prefix == null) {
            return NO_MARK;
        }
        document.add(prefix);
        document.add(MARK);
        return prefixInstructions + 1;
    }

    private void addEndTag(Bytes document, int start) {
        byte[] tags = openTags.array;
        int end = start + 1;
        while (!isSpace(tags[end]) && tags[end] != '>') {
            end++;
        }
        document.add(tags, start, start + 1);
        document.add(new byte[]{'/'});
        document.add(tags, start + 1, end);
        document.add(new byte[]{'>'});
    }

    private void endProlog(int end) {
        prolog.add(input.array, 0, end);
        prologInstructions += instructions;
    }

    /** Finds the complete tokens. Malformed ones count too, as the SAX parser reports them. */
    private void scan(String encoding) {
        byte[] bytes = input.array;
        int length = input.length;
        if (!encodingChecked) {
            if (length < 2) {
                return;
            }
            // UTF-16 or UTF-32, with or without a byte order mark
            if (bytes[0] == 0 || bytes[1] == 0 || bytes[0] == (byte) 0xfe || bytes[0] == (byte) 0xff) {
                useWhole();
                return;
            }
        }
        while (position < length) {
            byte b = bytes[position];
            boolean ends = false;
            switch (token) {
                case TEXT -> {
                    if (b == '<') {
                        token = Token.MARKUP;
                        tokenStart = position;
                        inReference = false;
                    } else if (b == '&') {
                        inReference = true;
                    } else if (b == ';' || isSpace(b)) {
                        inReference = false;
                    }
                    // Text can stop after a character, but not where the parser must see what follows.
                    if (depth > 0 && b >= 0 && b != '<' && b != '\r' && b != ']' && !inReference) {
                        complete = position + 1;
                    }
                }
                case MARKUP -> {
                    if (position > tokenStart + 1) {
                        token = b == '-' ? Token.COMMENT : b == '[' ? Token.CDATA : Token.DECLARATION;
                        continue;
                    } else if (b != '!') {
                        token = b == '/' ? Token.END_TAG : b == '?' ? Token.INSTRUCTION : Token.START_TAG;
                        quote = 0;
                        continue;
                    }
                    quote = 0;
                }
                case START_TAG, DECLARATION -> {
                    if (quote != 0) {
                        if (b == quote) {
                            quote = 0;
                        }
                    } else if (b == '"' || b == '\'') {
                        quote = b;
                    } else if (b == '[' && token == Token.DECLARATION && !rootStarted) {
                        useWhole();
                        return;
                    } else {
                        ends = b == '>';
                    }
                }
                case END_TAG -> ends = b == '>';
                case INSTRUCTION -> ends = b == '>' && bytes[position - 1] == '?' && position > tokenStart + 2;
                case COMMENT -> ends = b == '>' && bytes[position - 1] == '-' && bytes[position - 2] == '-' && position >= tokenStart + 6;
                case CDATA -> ends = b == '>' && bytes[position - 1] == ']' && bytes[position - 2] == ']' && position >= tokenStart + 11;
            }
            position++;
            if (ends && !endToken(encoding)) {
                return;
            }
        }
    }

    /** Returns false if the document has to be parsed as a whole. */
    private boolean endToken(String encoding) {
        byte[] bytes = input.array;
        boolean isDeclaration = false;
        if (!encodingChecked) {
            encodingChecked = true;
            int start = startsWith(bytes, 0, BYTE_ORDER_MARK) ? BYTE_ORDER_MARK.length : 0;
            isDeclaration = tokenStart == start && startsWith(bytes, start, XML_DECLARATION) && isSpace(bytes[start + XML_DECLARATION.length]);
            String used = encoding;
            if (text) {
                used = null;
            } else if (isDeclaration) {
                String declared = XMLParserBuiltins.detectXmlDeclEncoding(Arrays.copyOfRange(bytes, start, position));
                used = declared == null ? encoding : declared;
            }
            if (!hasPlainMarkup(used)) {
                useWhole();
                return false;
            }
        }
        switch (token) {
            case INSTRUCTION -> {
                if (!isDeclaration) {
                    instructions++;
                }
            }
            case START_TAG -> {
                if (!rootStarted) {
                    endProlog(tokenStart);
                    rootStarted = true;
                }
                if (bytes[position - 2] != '/') {
                    if (depth == openTagStarts.length) {
                        openTagStarts = Arrays.copyOf(openTagStarts, depth * 2);
                    }
                    openTagStarts[depth++] = openTags.length;
                    openTags.add(bytes, tokenStart, position);
                } else if (depth == 0) {
                    rootEnded = true;
                }
            }
            case END_TAG -> {
                if (depth > 0) {
                    openTags.length = openTagStarts[--depth];
                    rootEnded = depth == 0;
                }
            }
            default -> {
            }
        }
        token = Token.TEXT;
        complete = position;
        return true;
    }

    /** Whether the bytes of ASCII characters always stand for these characters in the encoding. */
    private static boolean hasPlainMarkup(String encoding) {
        if (encoding == null) {
            return true;
        }
        String name = encoding.toLowerCase(Locale.ROOT).replace('_', '-');
        return name.equals("utf-8") || name.equals("utf8") || name.equals("us-ascii") || name.equals("ascii") || name.equals("latin-1") || name.equals("latin1") ||
                        name.startsWith("iso-8859-") || name.startsWith("windows-125") || name.startsWith("cp125") || name.startsWith("koi8-");
    }

    private static boolean startsWith(byte[] bytes, int from, byte[] start) {
        return bytes.length >= from + start.length && Arrays.equals(bytes, from, from + start.length, start, 0, start.length);
    }

    private static boolean isSpace(byte b) {
        return b == ' ' || b == '\n' || b == '\t' || b == '\r';
    }
}
