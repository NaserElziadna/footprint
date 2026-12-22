package io.github.naserelziadna.footprint.core

/**
 * Writes names from other alphabets in Latin letters, the way people do in usernames.
 * Arabic and Hebrew leave out most vowels, so one name has several usual spellings.
 */
object Romanizer {
    /** Handles alphabets that are not covered here, for example with the transliterator that comes with Android. */
    @Volatile var fallback: ((String) -> String?)? = null

    private const val MAX_SPELLINGS = 4

    private val names: Map<String, List<String>> = """
        نصر nasr naser nasser|ناصر nasser naser nasir|محمد mohammad mohammed muhammad mohamed|احمد ahmad ahmed|محمود mahmoud mahmud|علي ali
        حسن hasan hassan|حسين hussein hussain hossein|ابراهيم ibrahim ebrahim|يوسف yousef yusuf youssef yosef|خالد khaled khalid|عمر omar umar
        عمرو amr amro|مصطفي mustafa mostafa|عبدالله abdullah abdallah|سعيد saeed said saeid|سالم salem salim|سليم salim saleem|سليمان suleiman sulaiman soliman
        فاطمه fatima fatma fatmah|مريم mariam maryam|نور nour noor nur|ساره sara sarah|ليلي layla laila leila|زينب zainab zeinab|عايشه aisha aysha
        كريم karim kareem|طارق tareq tariq tarek|زياد ziad zeyad ziyad|رامي rami ramy|سامي sami samy|وليد walid waleed|ايمن ayman aiman
        جمال jamal gamal|كمال kamal|بلال bilal belal|حمزه hamza hamzah|اسماعيل ismail esmail|عيسي issa eisa isa|موسي musa mousa moussa|ياسر yasser yaser yasir
        ماجد majed majid|احسان ihsan ehsan|امير amir ameer|امين amin ameen|انس anas|ايهاب ihab ehab|هاني hani hany|هشام hisham hesham|عادل adel adil
        عماد imad emad|غاده ghada|هدي huda hoda|مني mona muna|رنا rana|ريم reem rim|دانا dana|لينا lina leena|صالح saleh salih|صلاح salah|عثمان othman osman uthman
        فهد fahd fahad|سلطان sultan|فيصل faisal faysal|سعد saad|ماهر maher mahir|منصور mansour mansoor|مهند mohannad muhannad|معاذ moath muath moaz|رحمن rahman|رحيم rahim raheem
        بن bin ben|ابن ibn|بنت bint|ابو abu abo|ام um umm|عبد abed abd|الله allah
        נסר nasr naser nasser|נאסר nasser naser|מוחמד mohammad muhammad mohammed|מחמד mohammad mohamed|אחמד ahmad ahmed|מחמוד mahmoud mahmud|עלי ali
        יוסף yosef yousef joseph|יוסי yossi yosi|דוד david|משה moshe|כהן cohen kohen|לוי levi levy|ישראל israel yisrael|יעקב yaakov jacob yakov
        שרה sara sarah|רחל rachel|אברהם avraham abraham|יצחק yitzhak itzhak isaac|מיכאל michael|דניאל daniel|נועה noa|תמר tamar|יונתן yonatan jonathan
        איתי itay itai|עומר omer omar|אורי ori uri|גל gal|טל tal|רון ron|חיים haim chaim|אהרון aharon aaron|מרים miriam|לאה leah lea|רבקה rivka|אסתר esther ester
        יהודה yehuda|שלמה shlomo|שמעון shimon|אליהו eliyahu|נתן natan nathan|בן ben|בר bar|בת bat|חאלד khaled khalid|חסן hasan hassan|חוסיין hussein|עבד abed abd
    """.split('|', '\n').map { it.trim().split(' ') }.filter { it.size > 1 }.associate { it[0] to it.drop(1) }

    private fun table(pairs: String) = pairs.trim().split(Regex("""\s+""")).associate { it[0] to it.drop(1) }

    /** Letters that are always consonants. A lone letter is a sound without a Latin letter, such as ع. */
    private val consonants = table(
        """بb تt ثth جj حh خkh دd ذth رr زz سs شsh صs ضd طt ظz ع غgh فf قq كk لl مm نn هh پp چch ژzh گg کk
           בb גg דd הh זz חh טt כk ךk לl מm םm נn ןn סs ע פf ףf צtz ץtz קk רr שsh תt""",
    )
    private const val A = "اא"
    private const val I = "يיی"
    private const val U = "وו"

    private val direct = table(
        """аa бb вv гg дd еe жzh зz иi кk лl мm нn оo пp рr сs тt уu фf хkh цts чch шsh щshch ъ ыy ьь эe юyu яya іi єye ґg ђdj јj љlj њnj ћc џdz
           ßss øo łl đd ðd æae œoe ıi þth ħh""",
    ) + ('ь' to "")

    /** The usual Latin spellings of one lowercase word without accents, best first; empty when the alphabet is unknown. */
    fun spellings(word: String): List<String> {
        val letters = fold(word)
        val all = when {
            letters.all { it in 'a'..'z' || it in '0'..'9' } -> listOf(letters)
            letters.any { it in '\u0590'..'\u05FF' || it in '\u0600'..'\u06FF' } -> semitic(letters)
            letters.all { it in direct || it in 'a'..'z' || it in '0'..'9' } -> letters.map { direct[it] ?: "$it" }.joinToString("").let { latin ->
                if (letters.any { it in '\u0400'..'\u04FF' } && latin.endsWith("i")) listOf(latin.dropLast(1).removeSuffix("i") + "y", latin) else listOf(latin)
            }
            else -> listOfNotNull(fallback?.invoke(word)?.lowercase())
        }
        return all.map { spelling -> spelling.filter { it in 'a'..'z' || it in '0'..'9' } }.filter { it.isNotEmpty() }.distinct().take(MAX_SPELLINGS)
    }

    /** Joins what belongs to one name: "عبد الله" and "ابو علي". */
    fun join(words: List<String>): List<String> = words.fold(emptyList()) { done, word ->
        val before = done.lastOrNull()?.let(::fold)
        if (before == "عبد" && fold(word).startsWith("ال") || before == "ابو") done.dropLast(1) + (done.last() + word) else done + word
    }

    /** Letters that people use for each other. */
    fun fold(word: String) = word.replace('ة', 'ه').replace('ى', 'ي').replace('ی', 'ي').replace('ک', 'ك').replace("ـ", "")

    private fun semitic(word: String): List<String> {
        names[word]?.let { return it }
        fun prefixed(prefix: String, vararg latin: String): List<String>? {
            val rest = word.removePrefix(prefix)
            if (rest == word || rest.length < 2) return null
            val spelled = semitic(rest)
            return (0..1).flatMap { i -> latin.mapNotNull { start -> spelled.getOrNull(i)?.let { start + it } } }
        }
        return prefixed("عبدال", "abdul", "abdel", "abdal") ?: prefixed("ابو", "abu", "abo")
            ?: prefixed("ال", "al", "el") ?: prefixed("אל", "al", "el")?.takeIf { word.length > 4 }
            ?: listOf(sound(word, short = "e", long = false), sound(word, short = "i", long = true), sound(word, short = "", long = false)).distinct()
    }

    /** Reads the letters one by one and adds the vowels that the script leaves out. */
    private fun sound(word: String, short: String, long: Boolean): String {
        val out = StringBuilder()
        var row = 0 // consonants since the last vowel
        var vowels = 0
        word.forEachIndexed { i, c ->
            val next = word.getOrNull(i + 1)
            val glides = i == 0 || (next != null && c in U && (next in A || next in I))
            val vowel = when {
                c in A -> "a"
                (c == 'ه' || c == 'ה') && next == null && i > 0 -> "a"
                c in I && !glides -> if (long && next != null && next !in A) "ee" else "i"
                c in U && !glides -> if (long) "ou" else if (c == 'ו') "o" else "u"
                else -> null
            }
            if (vowel != null) {
                if (!(vowel == "a" && out.endsWith("a"))) out.append(vowel)
                row = 0
                vowels++
                return@forEachIndexed
            }
            if (row > 0) {
                if (vowels == 0) {
                    out.append('a')
                    vowels++
                    row = 0
                } else if (next == null) out.append(short)
            }
            out.append(if (c in I) "y" else if (c in U) (if (c == 'ו') "v" else "w") else consonants[c] ?: "")
            row++
        }
        return out.toString()
    }
}
