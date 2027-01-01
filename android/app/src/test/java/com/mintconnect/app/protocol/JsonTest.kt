package com.mintconnect.app.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {
    @Test
    fun parsesNestedValuesAndEscapes() {
        val value = Json.parse("{\"a\":[true,null,-12,1.5],\"s\":\"x\\n\\u2615\"}") as Map<*, *>
        val array = value["a"] as List<*>
        assertEquals(true, array[0])
        assertEquals(null, array[1])
        assertEquals(-12L, array[2])
        assertEquals(1.5, array[3])
        assertEquals("x\n☕", value["s"])
    }

    @Test
    fun writerProducesCompactUtf8Json() {
        val encoded = Json.stringify(linkedMapOf("text" to "é\n", "n" to 2L))
        assertEquals("{\"text\":\"é\\n\",\"n\":2}", encoded)
        assertEquals(encoded, Json.stringify(Json.parse(encoded)))
    }

    @Test(expected = ProtocolException::class)
    fun rejectsTrailingContent() {
        Json.parse("{} garbage")
    }

    @Test(expected = ProtocolException::class)
    fun rejectsNonFiniteNumbers() {
        Json.stringify(mapOf("value" to Double.NaN))
    }

    @Test
    fun parserRejectsLeadingZero() {
        try {
            Json.parse("01")
            throw AssertionError("leading zero accepted")
        } catch (_: ProtocolException) {
            assertTrue(true)
        }
    }
}
