/*
 * Copyright (c) 2019, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.python.test.interop;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Context.Builder;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.oracle.graal.python.builtins.objects.array.PArray;
import com.oracle.graal.python.nodes.util.CastToByteNode;
import com.oracle.graal.python.runtime.PythonContext;
import com.oracle.graal.python.test.PythonTests;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.source.Source;

public class InteropLibraryTest extends PythonTests {
    private Context context;

    @Before
    public void setUpTest() {
        Builder builder = Context.newBuilder();
        builder.allowExperimentalOptions(true);
        builder.allowAllAccess(true);
        context = builder.build();
    }

    @After
    public void tearDown() {
        context.close();
    }

    private Value v(String evalString) {
        return context.eval("python", evalString);
    }

    @Test
    public void testStringUnbox() {
        Value somePStr = context.eval("python", "" +
                        "class X(str):\n" +
                        "    pass\n" +
                        "X('123')");
        assertTrue(somePStr.isString());
        assertEquals(somePStr.asString(), "123");

        assertFalse(v("123").isString());
        assertFalse(v("12.3").isString());
        assertFalse(v("{}").isString());
    }

    @Test
    public void testDoubleUnbox() {
        Value somePStr = context.eval("python", "" +
                        "class X(float):\n" +
                        "    pass\n" +
                        "X(123.0)");
        // assertTrue(somePStr.fitsInFloat());
        assertTrue(somePStr.fitsInDouble());
        assertEquals(somePStr.asDouble(), 123.0, 0);
    }

    @Test
    public void testLongUnbox() {
        Value somePStr = context.eval("python", "2**64");
        assertFalse(somePStr.fitsInLong());
        somePStr = context.eval("python", "2**63 - 1");
        assertTrue(somePStr.fitsInLong());
        assertFalse(somePStr.fitsInInt());
    }

    @Test
    public void testIntegerSubclassInteropLimits() {
        Value make = v("class I(int): pass\nI");
        for (int n : new int[]{-32769, -32768, -129, -128, 127, 128, 32767, 32768}) {
            Value value = make.execute(n);
            assertEquals(n, value.asInt());
            assertEquals(n, value.asLong());
            assertEquals(n, value.asFloat(), 0);
            assertEquals(n, value.asDouble(), 0);
            if (n == (byte) n) {
                assertEquals(n, value.asByte());
            } else {
                assertThrows(ClassCastException.class, value::asByte);
            }
            if (n == (short) n) {
                assertEquals(n, value.asShort());
            } else {
                assertThrows(ClassCastException.class, value::asShort);
            }
        }
        Value large = v("I(2**100 + 1)");
        assertThrows(ClassCastException.class, large::asInt);
        assertThrows(ClassCastException.class, large::asLong);
        assertThrows(ClassCastException.class, large::asFloat);
        assertThrows(ClassCastException.class, large::asDouble);
    }

    @Test
    public void testUncachedByteConversion() {
        CastToByteNode uncached = CastToByteNode.getUncached();
        assertFalse(uncached.isAdoptable());
        assertSame(uncached, CastToByteNode.getUncached());
        assertEquals((byte) -1, uncached.execute(null, 255));
        assertEquals((byte) -128, uncached.execute(null, 128L));
        assertEquals((byte) 1, uncached.execute(null, true));
        assertEquals((byte) 2, uncached.execute(null, (short) 2));
        assertEquals((byte) -1, uncached.execute(null, (byte) -1));
        assertFalse(uncached.getChildren().iterator().hasNext());
    }

    @Test
    public void testOversizedArrayIndices() {
        for (String expression : List.of("[1]", "bytearray([1])", "__import__('array').array('B', [1])")) {
            Value sequence = v(expression);
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> sequence.getArrayElement(1L << 32));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> sequence.setArrayElement(1L << 32, 2));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> sequence.removeArrayElement(1L << 32));
            assertEquals(1, sequence.getArraySize());
            assertEquals(1, sequence.getArrayElement(0).asInt());
        }
    }

    @Test
    public void testIntegerArrayElementsAndBuffer() {
        Value values = v("import array\nvalues = array.array('i', [0x01020304, -4000, 70000])\nvalues");
        assertTrue(values.hasArrayElements());
        assertEquals(3, values.getArraySize());
        assertEquals(0x01020304, values.getArrayElement(0).asInt());
        assertEquals(-4000, values.getArrayElement(1).asInt());
        assertTrue(values.hasBufferElements());
        assertEquals(3 * Integer.BYTES, values.getBufferSize());

        values.setArrayElement(1, -12345);
        assertEquals(-12345, values.readBufferInt(ByteOrder.nativeOrder(), Integer.BYTES));
        values.writeBufferInt(ByteOrder.nativeOrder(), 2 * Integer.BYTES, 67890);
        assertEquals(67890, values.getArrayElement(2).asInt());

        assertTrue(values.removeArrayElement(0));
        assertEquals(2, values.getArraySize());
        assertEquals(2 * Integer.BYTES, values.getBufferSize());
        assertTrue(v("values.tolist() == [-12345, 67890]").asBoolean());
    }

    @Test
    public void testDoubleArrayElements() {
        Value values = v("import array\nvalues = array.array('d', [1.25, -2.5])\nvalues");
        assertEquals(2, values.getArraySize());
        assertEquals(-2.5, values.getArrayElement(1).asDouble(), 0);
        values.setArrayElement(1, 3.75);
        assertEquals(3.75, v("values[1]").asDouble(), 0);
        assertTrue(values.removeArrayElement(0));
        assertEquals(1, values.getArraySize());
        assertEquals(3.75, values.getArrayElement(0).asDouble(), 0);
        assertEquals(Double.BYTES, values.getBufferSize());
    }

    @Test
    public void testSignedArrayElementConversion() {
        Value values = v("import array\narray.array('b', [-1])");
        assertEquals(-1, values.getArrayElement(0).asInt());
        values.setArrayElement(0, -128);
        assertThrows(ClassCastException.class, () -> values.setArrayElement(0, 128));
        assertThrows(ClassCastException.class, () -> values.setArrayElement(0, "invalid"));
        assertEquals(-128, values.getArrayElement(0).asInt());
    }

    @Test
    public void testUncachedArrayElementsWithNativeExport() throws Exception {
        context.initialize("python");
        context.enter();
        try {
            var env = PythonContext.get(null).getEnv();
            InteropLibrary interop = InteropLibrary.getUncached();
            String code = "import array\na = array.array('H', [1000, 2000])\na.buffer_info()\na";
            PArray values = (PArray) env.parsePublic(Source.newBuilder("python", code, "array.py").build()).call();
            values.getExports().incrementAndGet();
            try {
                assertFalse(interop.isArrayElementRemovable(values, 0));
                assertThrows(UnsupportedMessageException.class, () -> interop.removeArrayElement(values, 0));
                assertEquals(2, interop.getArraySize(values));
                assertTrue(interop.isArrayElementModifiable(values, 1));
                interop.writeArrayElement(values, 1, 65535);
            } finally {
                values.getExports().decrementAndGet();
            }
            assertTrue(interop.isArrayElementRemovable(values, 0));
            interop.removeArrayElement(values, 0);
            assertEquals(1, interop.getArraySize(values));
            assertEquals(65535, interop.readArrayElement(values, 0));
        } finally {
            context.leave();
        }
    }

    @Test
    public void testTypedArrayElementBounds() {
        Value values = v("import array\narray.array('i', [1000])");
        Value info = v("import polyglot\npolyglot.__element_info__");
        assertTrue(info.execute(values, 0, "readable").asBoolean());
        assertTrue(info.execute(values, 0, "modifiable").asBoolean());
        assertTrue(info.execute(values, 0, "removable").asBoolean());
        assertFalse(info.execute(values, 0, "insertable").asBoolean());
        for (long index : new long[]{-1, 1, 1L << 32}) {
            assertFalse(info.execute(values, index, "readable").asBoolean());
            assertFalse(info.execute(values, index, "writable").asBoolean());
            assertFalse(info.execute(values, index, "removable").asBoolean());
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> values.getArrayElement(index));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> values.setArrayElement(index, 42));
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> values.removeArrayElement(index));
        }
        assertEquals(1, values.getArraySize());
        assertEquals(1000, values.getArrayElement(0).asInt());
    }

    @Test
    public void testBooleanUnbox() {
        Value somePStr = context.eval("python", "True");
        assertTrue(somePStr.isBoolean());
        assertTrue(somePStr.asBoolean());

        somePStr = context.eval("python", "False");
        assertTrue(somePStr.isBoolean());
        assertFalse(somePStr.asBoolean());

        somePStr = context.eval("python", "1");
        assertFalse(somePStr.isBoolean());
    }

    @Test
    public void testBooleanCallTarget() throws Exception {
        context.initialize("python");
        context.enter();
        try {
            var env = PythonContext.get(null).getEnv();
            InteropLibrary interop = InteropLibrary.getUncached();
            for (String literal : List.of("True", "False")) {
                Object result = env.parsePublic(Source.newBuilder("python", literal, "bool.py").build()).call();
                assertSame(Boolean.valueOf(literal), result);
                assertTrue(interop.isBoolean(result));
                assertFalse(interop.isNumber(result));
                assertFalse(interop.fitsInBigInteger(result));
                assertEquals(Boolean.parseBoolean(literal), interop.asBoolean(result));
            }
        } finally {
            context.leave();
        }
    }

    @Test
    public void testBooleanLanguageView() {
        for (String literal : List.of("True", "False")) {
            Value value = v(literal);
            assertTrue(value.isBoolean());
            assertFalse(value.isNumber());
            assertFalse(value.fitsInBigInteger());
            assertThrows(ClassCastException.class, value::asBigInteger);
            assertEquals(literal, value.toString());
            assertEquals("bool", value.getMetaObject().getMetaSimpleName());
            assertTrue(value.getMetaObject().isMetaInstance(value));
            assertTrue(v("lambda x: x is " + literal).execute(value).asBoolean());
            assertTrue(v("lambda a: a[0] is " + literal).execute(ProxyArray.fromArray(value)).asBoolean());
        }
    }

    @Test
    public void testPListInsertable() {
        String source = "import polyglot\nmutableObj = [1,2,3,4]\nprint(polyglot.__element_info__(mutableObj, 0, \"insertable\"))";
        assertPrints("False\n", source);
    }

    @Test
    public void testPListRemovable() {
        String source = "import polyglot\nmutableObj = [1,2,3,4]\nprint(polyglot.__element_info__(mutableObj, 0, \"removable\"))";
        assertPrints("True\n", source);
    }

    @Test
    public void testIsNull() {
        assertTrue(v("[None]").getArrayElement(0).isNull());
    }

    @Test
    public void testForItemInLazyArray() {
        // @formatter:off
        Value collect = context.eval("python", ""
                + "def iter (arr):\n"
                + "\tcollect = []\n"
                + "\tfor item in arr:\n"
                + "\t\tcollect.append(item)\n"
                + "\t\tcollect.append(item)\n"
                + "\t\tcollect.append(item)\n"
                + "\treturn collect\n"
                + "iter\n"
        );
        // @formatter:on

        final List<Integer> list = Arrays.asList(5, 7, 11, 13, 17, 23);

        Value tripples = collect.execute(new LazyArray(list.iterator()));
        assertTrue("Array returned", tripples.hasArrayElements());
        assertEquals(list.size() * 3, tripples.getArraySize());
    }

    @Test
    public void testException() {
        try {
            context.eval("python", "1/0");
        } catch (PolyglotException e) {
            Value exception = e.getGuestObject();
            assertTrue(exception.isException());
            Value clazz = exception.getMetaObject();
            assertTrue(clazz.isMetaObject());
            assertEquals("ZeroDivisionError", clazz.getMetaSimpleName());
            assertTrue(exception.hasMember("args"));
            Value args = exception.getMember("args");
            assertTrue(args.hasArrayElements());
            assertEquals(1, args.getArraySize());
            assertEquals("division by zero", args.getArrayElement(0).asString());
            // This excercises isIdenticalOrUndefined message internally
            assertNotEquals(exception, args);
            return;
        }
        fail("didn't throw exception");
    }

    private static final class LazyArray implements ProxyArray {

        private final Iterator<?> it;
        private long at;

        LazyArray(Iterator<?> it) {
            this.it = it;
            this.at = 0;
        }

        @Override
        public Object get(long index) {
            if (index == at) {
                at++;
                return it.next();
            }
            return null;
        }

        @Override
        public void set(long index, Value value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean remove(long index) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getSize() {
            return it.hasNext() ? at + 1 : at;
        }
    }

}
