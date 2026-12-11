package com.assistant.app

import java.util.Locale

object Tools {

    fun evaluate(raw: String): Double? {
        val cleaned = raw.lowercase(Locale.ROOT)
            .replace(",", ".")
            .replace("х", "*")
            .replace("×", "*")
            .replace("x", "*")
            .replace("÷", "/")
            .replace(":", "/")
        if (cleaned.any { !it.isDigit() && it !in "+-*/().^ " }) return null
        if (cleaned.none { it.isDigit() }) return null
        return try {
            val parser = Parser(cleaned.filterNot { it == ' ' })
            val value = parser.parseExpression()
            if (parser.pos < parser.src.length) {
                null
            } else if (value.isFinite()) {
                Math.round(value * 1e10) / 1e10
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private class Parser(val src: String) {
        var pos = 0

        fun parseExpression(): Double {
            var value = parseTerm()
            while (pos < src.length && (src[pos] == '+' || src[pos] == '-')) {
                val op = src[pos++]
                val right = parseTerm()
                value = if (op == '+') value + right else value - right
            }
            return value
        }

        fun parseTerm(): Double {
            var value = parseFactor()
            while (pos < src.length && (src[pos] == '*' || src[pos] == '/')) {
                val op = src[pos++]
                val right = parseFactor()
                value = if (op == '*') value * right else value / right
            }
            return value
        }

        fun parseFactor(): Double {
            if (pos < src.length && src[pos] == '-') {
                pos++
                return -parseFactor()
            }
            if (pos < src.length && src[pos] == '+') {
                pos++
                return parseFactor()
            }
            if (pos < src.length && src[pos] == '(') {
                pos++
                val value = parseExpression()
                if (pos >= src.length || src[pos] != ')') throw Exception("Ожидалась закрывающая скобка")
                pos++
                return value
            }
            val start = pos
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
            if (start == pos) throw Exception("Ожидалось число")
            return src.substring(start, pos).toDouble()
        }
    }
}