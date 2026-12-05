package com.am2cc.dic.core

/** Penulis & pembaca JSON kecil, tanpa library, supaya bisa diuji di luar Android. */
object Json {
    fun tulis(v: Any?): String = StringBuilder().also { isi(it, v) }.toString()

    private fun isi(s: StringBuilder, v: Any?) {
        when (v) {
            null -> s.append("null")
            is String -> kutip(s, v)
            is Boolean, is Int, is Long -> s.append(v.toString())
            is Number -> v.toDouble().let { s.append(if (it.isNaN() || it.isInfinite()) "0" else it.toString()) }
            is Map<*, *> -> {
                s.append('{')
                v.entries.forEachIndexed { i, e ->
                    if (i > 0) s.append(',')
                    kutip(s, e.key.toString()); s.append(':'); isi(s, e.value)
                }
                s.append('}')
            }
            is Iterable<*> -> {
                s.append('[')
                v.forEachIndexed { i, x -> if (i > 0) s.append(','); isi(s, x) }
                s.append(']')
            }
            else -> kutip(s, v.toString())
        }
    }

    private fun kutip(s: StringBuilder, t: String) {
        s.append('"')
        for (c in t) when {
            c == '"' -> s.append("\\\"")
            c == '\\' -> s.append("\\\\")
            c == '\n' -> s.append("\\n")
            c < ' ' -> s.append("\\u%04x".format(c.code))
            else -> s.append(c)
        }
        s.append('"')
    }

    fun baca(teks: String): Any? {
        val p = Pembaca(teks)
        val hasil = p.nilai(0)
        p.spasi()
        require(p.i == teks.length) { "JSON tidak valid" }
        return hasil
    }

    private class Pembaca(val s: String) {
        var i = 0
        fun spasi() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun cek(c: Char) { spasi(); require(i < s.length && s[i] == c) { "JSON tidak valid" }; i++ }
        private fun coba(c: Char): Boolean { spasi(); if (i < s.length && s[i] == c) { i++; return true }; return false }

        fun nilai(dalam: Int): Any? {
            require(dalam < 100) { "JSON terlalu dalam" }
            spasi()
            require(i < s.length) { "JSON terpotong" }
            return when (s[i]) {
                '{' -> {
                    i++
                    val m = LinkedHashMap<String, Any?>()
                    if (!coba('}')) {
                        do { spasi(); val k = string(); cek(':'); m[k] = nilai(dalam + 1) } while (coba(','))
                        cek('}')
                    }
                    m
                }
                '[' -> {
                    i++
                    val l = ArrayList<Any?>()
                    if (!coba(']')) {
                        do { l.add(nilai(dalam + 1)) } while (coba(','))
                        cek(']')
                    }
                    l
                }
                '"' -> string()
                else -> {
                    val a = i
                    while (i < s.length && s[i] !in ",}] \n\r\t") i++
                    when (val w = s.substring(a, i)) {
                        "true" -> true
                        "false" -> false
                        "null" -> null
                        else -> w.toDouble()
                    }
                }
            }
        }

        private fun string(): String {
            cek('"')
            val b = StringBuilder()
            while (true) {
                require(i < s.length) { "JSON terpotong" }
                val c = s[i++]
                if (c == '"') return b.toString()
                if (c != '\\') { b.append(c); continue }
                require(i < s.length) { "JSON terpotong" }
                when (val e = s[i++]) {
                    'n' -> b.append('\n')
                    't' -> b.append('\t')
                    'r' -> b.append('\r')
                    'b' -> b.append('\b')
                    'f' -> b.append('\u000c')
                    'u' -> { require(i + 4 <= s.length); b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                    else -> b.append(e)
                }
            }
        }
    }
}
