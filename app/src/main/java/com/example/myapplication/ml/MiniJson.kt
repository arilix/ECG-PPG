package com.example.myapplication.ml

/** Pembaca JSON minimal (objek, larik, angka, string, true/false/null) tanpa dependensi, agar juga jalan di uji JVM. */
object MiniJson {
    fun parse(s: String): Any? { val p = P(s); val v = p.value(); p.ws(); require(p.i == s.length) { "JSON: sisa teks di posisi ${p.i}" }; return v }

    private class P(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws()
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> if (c == '-' || c.isDigit()) num() else error("JSON: karakter tak terduga '$c' di $i")
            }
        }
        fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>(); i++; ws()
            if (s[i] == '}') { i++; return m }
            while (true) { ws(); val k = str(); ws(); i++; m[k] = value(); ws(); if (s[i] == ',') i++ else { i++; return m } }
        }
        fun arr(): List<Any?> {
            val l = ArrayList<Any?>(); i++; ws()
            if (s[i] == ']') { i++; return l }
            while (true) { l.add(value()); ws(); if (s[i] == ',') i++ else { i++; return l } }
        }
        fun str(): String {
            i++; val sb = StringBuilder()
            while (s[i] != '"') { if (s[i] == '\\') { i++; when (s[i]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'u' -> { sb.append(s.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }; else -> sb.append(s[i]) } } else sb.append(s[i]); i++ }
            i++; return sb.toString()
        }
        fun num(): Double {
            val st = i; i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            return s.substring(st, i).toDouble()
        }
    }
}
