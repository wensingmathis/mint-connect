package com.mintconnect.app.protocol

/**
 * Small, dependency-free JSON codec used on the wire and in the private store.
 * It deliberately accepts only JSON values: no NaN, no JavaScript extensions and
 * no duplicate-key surprise (the last value wins, like Python's json module).
 */
object Json {
    fun parse(input: String): Any? = Parser(input).parse()

    fun stringify(value: Any?): String {
        val output = StringBuilder()
        writeValue(value, output)
        return output.toString()
    }

    private fun writeValue(value: Any?, output: StringBuilder) {
        when (value) {
            null -> output.append("null")
            is String -> writeString(value, output)
            is Boolean -> output.append(if (value) "true" else "false")
            is Byte, is Short, is Int, is Long -> output.append(value.toString())
            is Float, is Double -> {
                val number = (value as Number).toDouble()
                if (number.isNaN() || number.isInfinite()) {
                    throw ProtocolException("nombre JSON non fini")
                }
                output.append(value.toString())
            }
            is Map<*, *> -> {
                output.append('{')
                var first = true
                for ((key, item) in value) {
                    if (key !is String) throw ProtocolException("clé JSON non textuelle")
                    if (!first) output.append(',')
                    first = false
                    writeString(key, output)
                    output.append(':')
                    writeValue(item, output)
                }
                output.append('}')
            }
            is Iterable<*> -> {
                output.append('[')
                var first = true
                for (item in value) {
                    if (!first) output.append(',')
                    first = false
                    writeValue(item, output)
                }
                output.append(']')
            }
            is Array<*> -> writeValue(value.asList(), output)
            else -> throw ProtocolException("type JSON non pris en charge: ${value.javaClass.name}")
        }
    }

    private fun writeString(value: String, output: StringBuilder) {
        output.append('"')
        var index = 0
        while (index < value.length) {
            val char = value[index]
            when (char) {
                '"' -> output.append("\\\"")
                '\\' -> output.append("\\\\")
                '\b' -> output.append("\\b")
                '\u000C' -> output.append("\\f")
                '\n' -> output.append("\\n")
                '\r' -> output.append("\\r")
                '\t' -> output.append("\\t")
                else -> {
                    if (char.code < 0x20) {
                        output.append("\\u")
                        output.append(char.code.toString(16).padStart(4, '0'))
                    } else if (char.isHighSurrogate()) {
                        if (index + 1 >= value.length || !value[index + 1].isLowSurrogate()) {
                            throw ProtocolException("surrogate Unicode incomplet")
                        }
                        output.append(char).append(value[index + 1])
                        index++
                    } else if (char.isLowSurrogate()) {
                        throw ProtocolException("surrogate Unicode orphelin")
                    } else {
                        output.append(char)
                    }
                }
            }
            index++
        }
        output.append('"')
    }

    private class Parser(private val input: String) {
        private var position = 0

        fun parse(): Any? {
            skipWhitespace()
            val result = readValue()
            skipWhitespace()
            if (position != input.length) fail("caractères après la valeur JSON")
            return result
        }

        private fun readValue(): Any? {
            skipWhitespace()
            if (position >= input.length) fail("valeur JSON absente")
            return when (val char = input[position]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> fail("caractère JSON inattendu: $char")
            }
        }

        private fun readObject(): Map<String, Any?> {
            expect('{')
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (consume('}')) return result
            while (true) {
                skipWhitespace()
                if (position >= input.length || input[position] != '"') fail("clé d’objet attendue")
                val key = readString()
                skipWhitespace()
                expect(':')
                result[key] = readValue()
                skipWhitespace()
                if (consume('}')) return result
                expect(',')
            }
        }

        private fun readArray(): List<Any?> {
            expect('[')
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (consume(']')) return result
            while (true) {
                result.add(readValue())
                skipWhitespace()
                if (consume(']')) return result
                expect(',')
            }
        }

        private fun readString(): String {
            expect('"')
            val result = StringBuilder()
            while (position < input.length) {
                val char = input[position++]
                when {
                    char == '"' -> return result.toString()
                    char == '\\' -> {
                        if (position >= input.length) fail("échappement incomplet")
                        when (val escaped = input[position++]) {
                            '"' -> result.append('"')
                            '\\' -> result.append('\\')
                            '/' -> result.append('/')
                            'b' -> result.append('\b')
                            'f' -> result.append('\u000C')
                            'n' -> result.append('\n')
                            'r' -> result.append('\r')
                            't' -> result.append('\t')
                            'u' -> result.append(readUnicodeEscape())
                            else -> fail("échappement invalide: $escaped")
                        }
                    }
                    char.code < 0x20 -> fail("contrôle non échappé dans une chaîne")
                    else -> result.append(char)
                }
            }
            fail("chaîne non terminée")
        }

        private fun readUnicodeEscape(): Char {
            if (position + 4 > input.length) fail("escape Unicode incomplet")
            var value = 0
            repeat(4) {
                val digit = input[position++].digitToIntOrNull(16) ?: fail("escape Unicode invalide")
                value = value * 16 + digit
            }
            return value.toChar()
        }

        private fun readNumber(): Number {
            val start = position
            consume('-')
            if (position >= input.length) fail("nombre incomplet")
            if (consume('0')) {
                if (position < input.length && input[position].isDigit()) fail("zéro initial invalide")
            } else {
                if (position >= input.length || input[position] !in '1'..'9') fail("nombre invalide")
                while (position < input.length && input[position].isDigit()) position++
            }
            var floating = false
            if (consume('.')) {
                floating = true
                val fractionStart = position
                while (position < input.length && input[position].isDigit()) position++
                if (fractionStart == position) fail("fraction numerique absente")
            }
            if (position < input.length && (input[position] == 'e' || input[position] == 'E')) {
                floating = true
                position++
                if (position < input.length && (input[position] == '+' || input[position] == '-')) position++
                val exponentStart = position
                while (position < input.length && input[position].isDigit()) position++
                if (exponentStart == position) fail("exposant absent")
            }
            val token = input.substring(start, position)
            return if (floating) {
                val value = token.toDoubleOrNull() ?: fail("nombre à virgule invalide")
                if (value.isNaN() || value.isInfinite()) fail("nombre non fini")
                value
            } else {
                token.toLongOrNull() ?: fail("entier hors limites")
            }
        }

        private fun <T> readLiteral(literal: String, value: T): T {
            if (!input.startsWith(literal, position)) fail("littéral invalide")
            position += literal.length
            return value
        }

        private fun skipWhitespace() {
            while (position < input.length && input[position] in " \t\r\n") position++
        }

        private fun consume(char: Char): Boolean {
            if (position < input.length && input[position] == char) {
                position++
                return true
            }
            return false
        }

        private fun expect(char: Char) {
            if (!consume(char)) fail("'$char' attendu")
        }

        private fun fail(message: String): Nothing =
            throw ProtocolException("JSON invalide à la position $position: $message")
    }
}
