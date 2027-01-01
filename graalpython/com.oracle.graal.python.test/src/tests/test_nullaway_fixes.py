# Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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

import operator
import os
import unittest


class NullAwayFixesTest(unittest.TestCase):
    def test_exhausted_hashing_storage_iterator_length_hint(self):
        # Regression test for PHashingStorageIterator.lengthHint dereferencing
        # nulled-out storage before checking isExhausted().
        for collection in ({"a": 1, "b": 2}, {"a": 1, "b": 2}.keys(), {"a": 1, "b": 2}.values(), {"a": 1, "b": 2}.items(), {10, 20, 30}):
            it = iter(collection)
            self.assertGreater(operator.length_hint(it), 0)
            list(it)
            self.assertEqual(operator.length_hint(it), 0)
            self.assertEqual(it.__length_hint__(), 0)

    def test_dict_view_and_set_intersection(self):
        d = {"a": 1, "b": 2, "c": 3}
        self.assertEqual(d.keys() & {"b", "c", "z"}, {"b", "c"})
        self.assertEqual(d.keys() & {"b"}, {"b"})
        self.assertEqual(d.items() & {("a", 1), ("b", 9)}, {("a", 1)})

    def test_instantiable_struct_sequence_with_dict(self):
        st = os.stat_result((0,) * 10, {"st_atime_ns": 123456789})
        self.assertEqual(len(st), 10)
        self.assertEqual(st.st_atime_ns, 123456789)


if __name__ == "__main__":
    unittest.main()
