# Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
# DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
#
# The Universal Permissive License (UPL), Version 1.0
#
# Subject to the condition set forth below, permission is hereby granted to any
# person obtaining a copy of this software, associated documentation and/or
# data (collectively the "Software"), free of charge and under any and all
# copyright rights in the Software, and any and all patent rights owned or
# freely licensable by each licensor hereunder covering either (i) the
# unmodified Software as contributed to or provided by such licensor, or (ii)
# the Larger Works (as defined below), to deal in both
#
# (a) the Software, and
#
# (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
# one is included with the Software each a "Larger Work" to which the Software
# is contributed by such licensors),
#
# without restriction, including without limitation the rights to copy, create
# derivative works of, display, perform, and distribute the Software and make,
# use, sell, offer for sale, import, export, have made, and have sold the
# Software and the Larger Work(s), and to sublicense the foregoing rights on
# either these or other terms.
#
# This license is subject to the following condition:
#
# The above copyright notice and either this complete permission notice or at a
# minimum a reference to the UPL must be included in all copies or substantial
# portions of the Software.
#
# THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
# IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
# FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
# AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
# LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
# OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
# SOFTWARE.

import unittest
from xml.parsers import expat


class PyExpatXmlTest(unittest.TestCase):

    def test_xml_decl_handler_not_called_without_xml_declaration(self):
        parser = expat.ParserCreate()
        xml_decl_calls = []

        parser.XmlDeclHandler = lambda *args: xml_decl_calls.append(args)
        parser.Parse(b"<doc/>", True)

        self.assertEqual([], xml_decl_calls)

    def test_parser_create_encoding_is_used_for_byte_input(self):
        parser = expat.ParserCreate(encoding="iso-8859-1")
        character_data = []

        parser.CharacterDataHandler = character_data.append
        parser.Parse(b"<doc>\xe9</doc>", True)

        self.assertEqual(["\xe9"], character_data)

    def test_external_doctype_reports_no_internal_subset(self):
        parser = expat.ParserCreate()
        doctype_calls = []

        parser.StartDoctypeDeclHandler = lambda *args: doctype_calls.append(args)
        parser.ExternalEntityRefHandler = lambda *args: 1
        parser.Parse(b'<!DOCTYPE doc SYSTEM "x.dtd"><doc/>', True)

        self.assertEqual([("doc", "x.dtd", None, 0)], doctype_calls)

    def parse_in_pieces(self, document, size):
        parser = expat.ParserCreate()
        events = []

        def text(data):
            if events and events[-1][0] == "text":
                data = events.pop()[1] + data
            events.append(("text", data))

        parser.StartElementHandler = lambda name, attributes: events.append(("start", name, attributes))
        parser.EndElementHandler = lambda name: events.append(("end", name))
        parser.CharacterDataHandler = text
        parser.CommentHandler = lambda data: events.append(("comment", data))
        parser.ProcessingInstructionHandler = lambda target, data: events.append(("pi", target, data))
        parser.StartCdataSectionHandler = lambda: events.append(("cdata",))
        for start in range(0, len(document), size):
            parser.Parse(document[start:start + size], False)
        parser.Parse(document[:0], True)
        return events

    def check_pieces(self, document):
        whole = self.parse_in_pieces(document, len(document))
        for size in range(1, 40):
            with self.subTest(size=size):
                self.assertEqual(whole, self.parse_in_pieces(document, size))
        return whole

    def test_flush_with_reparse_deferral_disabled(self):
        # Exercise both a whole-document replay and a long repeated start tag.
        for start in (b'<!DOCTYPE r [<!ENTITY v "x">]><r>', b'<r attr="' + b'z' * 40000 + b'">'):
            with self.subTest(start=start[:16]):
                parser = expat.ParserCreate()
                ends = []
                parser.EndElementHandler = ends.append
                parser.Parse(start + b'<a>' + b'z' * 40000 + b'</a>', False)
                parser.Parse(b'<b/>', False)
                parser.SetReparseDeferralEnabled(False)
                parser.Parse(b'', False)
                self.assertEqual(ends, ['a', 'b'])
                parser.Parse(b'</r>', True)
                self.assertEqual(ends, ['a', 'b', 'r'])

    def test_document_in_pieces(self):
        events = self.check_pieces('<?xml version="1.0"?><!--c--><doc a="1>2">one &amp; two\n\u20ac<b/><![CDATA[<x>]]]]><?p d?>\r\nend</doc><!--e-->'.encode())
        self.assertEqual([("comment", "c"), ("start", "doc", {"a": "1>2"}), ("text", "one & two\n\u20ac"), ("start", "b", {}), ("end", "b"),
                          ("cdata",), ("text", "<x>]]"), ("pi", "p", "d"), ("text", "\nend"), ("end", "doc"), ("comment", "e")], events)

    def test_document_with_entities_in_pieces(self):
        events = self.check_pieces(b'<!DOCTYPE doc [<!ENTITY e "v<b>w</b>"><!ATTLIST doc d CDATA "default">]><doc>a&e;c\nd</doc>')
        self.assertEqual([("start", "doc", {"d": "default"}), ("text", "av"), ("start", "b", {}), ("text", "w"), ("end", "b"), ("text", "c\nd"), ("end", "doc")], events)

    def test_utf16_document_in_pieces(self):
        self.check_pieces('<doc>one<b/>two\nthree</doc>'.encode("utf-16"))

    def test_long_text_in_pieces(self):
        line = "text with a line end\n"
        document = ("<doc>" + "<n>" + line * 40 + "</n>" + line * 4000 + "</doc>").encode()
        self.assertEqual([("start", "doc", {}), ("start", "n", {}), ("text", line * 40), ("end", "n"), ("text", line * 4000), ("end", "doc")],
                         self.parse_in_pieces(document, 1000))

    def test_error_is_raised_by_the_piece_that_has_it(self):
        parser = expat.ParserCreate()
        parser.Parse(b"<doc>\n<a>", False)
        with self.assertRaises(expat.ExpatError) as error:
            parser.Parse(b"text</b> more", False)
        self.assertEqual(2, error.exception.lineno)

    def test_text_input_ignores_the_declared_encoding(self):
        parser = expat.ParserCreate()
        character_data = []

        parser.CharacterDataHandler = character_data.append
        parser.Parse('<?xml version="1.0" encoding="iso-8859-1"?><doc>\xbd</doc>', True)

        self.assertEqual(["\xbd"], character_data)


if __name__ == '__main__':
    unittest.main()
