package chimahon.dictionary.ko.morph

import chimahon.dictionary.ko.morph.Hangul.NONE

/** One way a lemma may conjugate. */
internal data class StemReading(
    val cls: StemClass,
    /** Harmony for ㅡ stems when it does not follow the syllable before (손써, not 손싸). */
    val yang: Boolean? = null,
    val honSi: Boolean = false,
    val copLike: Boolean = false,
    /** Where the class stands among those the stem allows: 0 is the usual one. */
    val rank: Int = 0,
    /** The stem drops its final consonant (놓다's colloquial 노-: 논다, 노라). */
    val dropsFinal: Boolean = false,
    /** The register of every form this reading makes. */
    val register: Register? = null,
    val inferred: Boolean = false,
) {
    fun host(stem: String): Host {
        val text = if (dropsFinal) stem.dropLast(1) + Hangul.withoutFinal(stem.last()) else stem
        return Host(text, cls, yang, honSi, copLike, inferred)
    }
}

/**
 * Lexical facts that no rule predicts and no dictionary field marks (`lexicon.kg`). Each list is
 * closed and small; each has a reason in the file and a test.
 */
internal data class LexicalFacts(
    /** Stems whose final 시 behaves like the honorific -(으)시- (계세요, 주무세요). */
    val honSi: Set<String> = emptySet(),
    /** Existential predicates: take the 는 forms like verbs (있는, 없는군). */
    val exist: Set<String> = emptySet(),
    /** The copula and its negation. */
    val copula: Set<String> = emptySet(),
    /** Stems that take only consonant endings (갖다, 머물다, 서둘다). */
    val defective: Set<String> = emptySet(),
    /**
     * The attested classes (ㅂ→오, 놓다, the 이렇다 group), each with its lemmas. `*곱다`
     * is 곱다 and every word that ends in it (곱디곱다); a plain lemma is that word only.
     */
    val classes: Map<StemClass, List<String>> = emptyMap(),
    /** Suppletive or irregular whole forms: 마 = 말다 -아/어/여. */
    val forms: List<FormFact> = emptyList(),
    /** Listed words that have a regular homonym too (곱다 "numb": 곱아). */
    val alsoRegular: Set<String> = emptySet(),
    /** Spelling contractions across a morpheme boundary: 지요 → 죠, 것을 → 걸. */
    val contractions: List<Contraction> = emptyList(),
    /** Respellings of an ending: 구 for 고 (가려구, 맛있더라구요). */
    val spellings: List<Respelling> = emptyList(),
    /** Homographs with both 르 and 러 conjugations (일러 and 이르러). */
    val alsoReu: Set<String> = emptySet(),
    /** Predicate bases whose compounds keep 어 on dropping ㅡ (손써). */
    val euBases: Set<String> = emptySet(),
)

/** `지요 → 죠`: where [full] spans a morpheme boundary it may be written [short]. */
internal data class Contraction(val full: String, val short: String)

/** `고 → 구` under `[colloquial spellings]`: [standard] in an ending may be [written] so, in [register]. */
internal data class Respelling(val standard: String, val written: String, val register: Register)

/** `form 내가 = 나 이/가`: [surface] is [lemma] followed by the morphemes [patterns]. */
internal data class FormFact(val surface: String, val lemma: String, val patterns: List<String>)

/** Resolve classes independently of dictionary coverage. Only an explicit * pattern is inherited. */
internal class StemClasses(private val facts: LexicalFacts) {
    private val classes = buildMap {
        for ((cls, words) in facts.classes) for (word in words) put(word, cls)
    }

    fun readings(lemma: String): List<StemReading> {
        if (!lemma.endsWith("다") || lemma.length < 2) return emptyList()
        val stem = lemma.dropLast(1)
        if (!Hangul.allSyllables(stem)) return emptyList()
        val base = when {
            lemma in facts.copula -> listOf(StemReading(StemClass.REGULAR, copLike = true))
            lemma in facts.defective -> listOf(StemReading(StemClass.DEFECTIVE))
            facts.euBases.any { lemma.endsWith(it) } -> listOf(StemReading(StemClass.REGULAR, yang = false))
            else -> listed(lemma) ?: shapeReadings(stem)
        }
        return if (isHonSi(lemma)) base.map { it.copy(honSi = true) } else base
    }

    /** Exact words take precedence, then the longest explicitly listed suffix. */
    private fun listed(lemma: String): List<StemReading>? {
        val cls = classes[lemma] ?: (0 until lemma.length - 1).firstNotNullOfOrNull {
            classes["*" + lemma.substring(it)]
        } ?: return null
        val readings = listedReadings(cls)
        return when (lemma) {
            in facts.alsoRegular -> readings + StemReading(StemClass.REGULAR, rank = readings.size)
            in facts.alsoReu -> readings + StemReading(StemClass.REU, rank = readings.size)
            else -> readings
        }
    }

    private fun isHonSi(lemma: String): Boolean {
        if (lemma in facts.honSi) return true
        // Compounds of a listed stem inherit it (X계시다).
        for (k in 1 until lemma.length - 2) if (lemma.substring(k) in facts.honSi) return true
        return false
    }

    companion object {
        /** The classes supported in `lexicon.kg`, by the lemma its section names (`[conjugates like 돕다]`). */
        val LISTED: Map<String, StemClass> = mapOf(
            "믿다" to StemClass.REGULAR,
            "듣다" to StemClass.D,
            "낫다" to StemClass.S,
            "춥다" to StemClass.B_WU,
            "돕다" to StemClass.B_O,
            "빨갛다" to StemClass.H,
            "모르다" to StemClass.REU,
            "푸르다" to StemClass.REO,
            "푸다" to StemClass.PU,
            "놓다" to StemClass.NOH,
            "이렇다" to StemClass.H_AE,
            "이러다" to StemClass.IREO,
        )

        /**
         * The readings of a lemma `lexicon.kg` puts in [cls]: that class alone, so 그렇으면 and
         * 돕아 are no words. 놓다 also has its colloquial stem 노- (논다, 노니), which drops ㅎ.
         */
        fun listedReadings(cls: StemClass): List<StemReading> = when (cls) {
            StemClass.NOH -> listOf(
                StemReading(cls),
                StemReading(StemClass.NO, rank = 1, dropsFinal = true, register = Register.COLLOQUIAL),
            )
            else -> listOf(StemReading(cls))
        }

        /** The readings a stem's last syllable allows, the most usual first. */
        fun shapeReadings(stem: String): List<StemReading> {
            val last = stem.last()
            val v = Hangul.vowel(last)
            val f = Hangul.final(last)
            // Harmony from the syllable before: 아파, 바빠, 따라; a one-syllable stem takes 어 (써, 커).
            val yang = stem.getOrNull(stem.length - 2)?.let { Hangul.isYang(Hangul.vowel(it)) } ?: false
            // The other harmony (아퍼, 바뻐) is a common spoken spelling, nonstandard; a stem of one
            // syllable never takes it (싸서 is 싸다, never 쓰다).
            val otherHarmony = StemReading(StemClass.REGULAR, !yang, register = Register.NONSTANDARD)
            val classes: List<Pair<StemClass, Boolean?>> = when {
                last == '하' -> listOf(StemClass.HA to null)
                f == 'ㄷ' -> listOf(StemClass.REGULAR to null, StemClass.D to null)
                f == 'ㅅ' -> listOf(StemClass.S to null, StemClass.REGULAR to null)
                f == 'ㅂ' -> listOf(StemClass.B_WU to null, StemClass.REGULAR to null)
                f == 'ㄼ' -> listOf(StemClass.REGULAR to null, StemClass.B_WU to null)
                // 빨갛다 → 빨개, 하얗다 → 하얘, 누렇다 → 누레; 좋다 and 넣다 are regular.
                f == 'ㅎ' && v in "ㅏㅑㅓㅕ" -> listOf(StemClass.H to null, StemClass.REGULAR to null)
                last == '르' -> listOf(StemClass.REU to null, StemClass.REGULAR to yang, StemClass.REO to null)
                f == NONE && v == 'ㅡ' -> listOf(StemClass.REGULAR to yang)
                last == '푸' -> listOf(StemClass.PU to null, StemClass.REGULAR to null)
                else -> listOf(StemClass.REGULAR to null)
            }
            val readings = classes.mapIndexed { i, (cls, harmony) -> StemReading(cls, harmony, rank = i, inferred = classes.size > 1) }
            val harmonic = stem.length >= 2 && f == NONE && (v == 'ㅡ' || last == '르')
            return if (harmonic) readings + otherHarmony.copy(rank = readings.size) else readings
        }
    }
}
