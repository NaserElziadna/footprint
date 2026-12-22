package io.github.naserelziadna.footprint.core

internal object Html {
    private val entity = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[A-Za-z][A-Za-z0-9]{1,31});")

    private val named = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0",
        "hellip" to "…", "mdash" to "—", "ndash" to "–", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
        "bull" to "•", "middot" to "·", "copy" to "©", "reg" to "®", "trade" to "™", "laquo" to "«", "raquo" to "»",
        "euro" to "€", "pound" to "£", "deg" to "°", "times" to "×", "szlig" to "ß", "ccedil" to "ç", "ntilde" to "ñ",
        "aacute" to "á", "eacute" to "é", "iacute" to "í", "oacute" to "ó", "uacute" to "ú",
        "agrave" to "à", "egrave" to "è", "ecirc" to "ê", "auml" to "ä", "ouml" to "ö", "uuml" to "ü",
        "Auml" to "Ä", "Ouml" to "Ö", "Uuml" to "Ü", "Eacute" to "É", "aring" to "å", "oslash" to "ø", "aelig" to "æ",
    )

    fun decode(s: String): String {
        if ('&' !in s) return s
        return entity.replace(s) { m ->
            val e = m.groupValues[1]
            val code = when {
                e.startsWith("#x", ignoreCase = true) -> e.substring(2).toInt(16)
                e.startsWith("#") -> e.substring(1).toInt()
                else -> return@replace named[e] ?: m.value
            }
            val valid = code in 1..0x10FFFF && code !in 0xD800..0xDFFF
            if (valid) String(Character.toChars(code)) else m.value
        }
    }

    fun encode(s: String): String = buildString(s.length + 16) {
        for (c in s) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(c)
        }
    }
}

/** Pulls a display name and bio from a found profile page's Open Graph / Twitter / meta tags. */
object ProfileExtractor {
    private const val KEYS = "og:title|og:description|twitter:title|twitter:description|description"
    private const val VALUE = """content\s*=\s*["']([^"']{1,600})["']"""
    private const val KEY = """(?:property|name)\s*=\s*["']($KEYS)["']"""
    private val propertyFirst = Regex("""<meta\s+[^>]*?$KEY[^>]*?$VALUE""", RegexOption.IGNORE_CASE)
    private val contentFirst = Regex("""<meta\s+[^>]*?$VALUE[^>]*?$KEY""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("""\s+""")

    fun fromHtml(body: String): Map<String, String> {
        val first = body.firstOrNull { !it.isWhitespace() }
        if (first == null || first == '{' || first == '[') return emptyMap()
        val head = body.take(200_000)
        val tags = HashMap<String, String>()
        for (m in propertyFirst.findAll(head)) tags.putIfAbsent(m.groupValues[1].lowercase(), clean(m.groupValues[2]))
        for (m in contentFirst.findAll(head)) tags.putIfAbsent(m.groupValues[2].lowercase(), clean(m.groupValues[1]))

        val name = tags["og:title"] ?: tags["twitter:title"]
        val bio = tags["og:description"] ?: tags["twitter:description"] ?: tags["description"]
        return buildMap {
            if (!name.isNullOrBlank()) put("name", shorten(name, 120))
            if (!bio.isNullOrBlank() && bio != name) put("bio", shorten(bio, 240))
        }
    }

    private fun clean(s: String) = spaces.replace(Html.decode(s), " ").trim()

    private fun shorten(s: String, max: Int) = if (s.length <= max) s else s.take(max - 1).trimEnd() + "…"
}
