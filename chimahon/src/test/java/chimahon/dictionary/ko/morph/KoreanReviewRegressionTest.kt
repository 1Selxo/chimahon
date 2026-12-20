package chimahon.dictionary.ko.morph

import chimahon.GlossaryEntry
import chimahon.TermResult
import chimahon.dictionary.morph.Lexicon
import chimahon.dictionary.morph.Pos
import chimahon.dictionary.resolveDictionaryDeinflections
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Check both the linguistic analysis and the breakdown delivered to dictionary cards. */
class KoreanReviewRegressionTest {
    private val lookup = KoreanMorphologyLookup

    private fun parses(text: String, lexicon: Lexicon = Fixtures.lexiconA) =
        Fixtures.analyzer.analyze(Normalized.of(text, lookup.MAX_CHARS).text, lexicon)

    private fun standard(text: String, lemma: String, lexicon: Lexicon) =
        parses(text, lexicon).any { it.end == text.length && it.lemma == lemma && it.flags.isEmpty() }

    @Test
    fun unrelatedSuffixDoesNotChangeTheVowelOfAnAdjective() {
        val small = FixtureLexicon(mapOf("아프다" to setOf(Pos.ADJ)))
        val large = small.with("프다" to setOf(Pos.VERB))
        for (lex in listOf(small, large)) {
            assertTrue(standard("아팠어요", "아프다", lex), "아팠어요")
            assertFalse(standard("아펐어요", "아프다", lex), "아펐어요")
        }
    }

    @Test
    fun compoundDoesNotRequireASeparateEntryForItsBase() {
        val small = FixtureLexicon.of("손쓰다")
        assertTrue(standard("손써", "손쓰다", small))
        assertFalse(standard("손싸", "손쓰다", small))
    }

    @Test
    fun irregularClassesAreLexical() {
        val lex = FixtureLexicon.of("밀다", "믿다", "묻다", "듣다", "입다", "웃다")
        for ((text, lemma) in listOf("밀어" to "밀다", "믿어" to "믿다", "들어" to "듣다",
                "묻어" to "묻다", "물어" to "묻다", "입어요" to "입다", "웃어" to "웃다")) {
            assertTrue(standard(text, lemma, lex), "$text from $lemma")
        }
        val invalid = listOf("밀어" to "믿다", "듣어요" to "듣다", "이워요" to "입다", "우어" to "웃다")
        assertEquals(emptyList<Pair<String, String>>(), invalid.filter { (q, lemma) -> standard(q, lemma, lex) })
    }

    @Test
    fun irregularSpellingDependsOnTheLemmaAndTheFollowingEnding() {
        val pairs = listOf(
            Triple("잇다", "이어서", "잇어서"),
            Triple("짓다", "지어", "짓어"),
            Triple("짓다", "지으면", "짓으면"),
            Triple("웃다", "웃으면", "우으면"),
            Triple("걷다", "걸으면", "거으면"),
            Triple("듣다", "들으면", "듣으면"),
            Triple("지르다", "질러", "지러"),
            Triple("누렇다", "누레", "누렇어"),
            Triple("따르다", "따라", "딸라"),
            Triple("그립다", "그리워", "그립어"),
            Triple("짧다", "짧아", "짤워"),
        )
        for ((lemma, valid, invalid) in pairs) {
            val lex = FixtureLexicon.of(lemma)
            assertTrue(standard(valid, lemma, lex), valid)
            assertFalse(standard(invalid, lemma, lex), invalid)
        }
        for (text in listOf("일러", "이르러")) assertTrue(standard(text, "이르다", Fixtures.lexiconA), text)
    }

    @Test
    fun noCrossWordMatchEndingInsideAnUnrelatedWord() {
        val lex = Fixtures.lexiconA.with("한약" to setOf(Pos.NOUN), "나무" to setOf(Pos.NOUN))
        for (text in listOf("먹고 나서", "먹은 후에도", "갈 수도 있다")) {
            assertEquals(text.length, parses(text, lex).first().end, text)
        }
        for (text in listOf("먹는 한약", "먹고 나무를", "읽는 한글")) {
            assertEquals(text.substringBefore(' '), text.take(parses(text, lex).first().end), text)
        }
    }

    @Test
    fun noPosStillPrefersQuotativeOverAnUnconfirmedNoun() {
        for (lex in listOf(Fixtures.lexiconA, Fixtures.lexiconB)) {
            val sea = parses("바다는", lex.with("바다" to emptySet())).first()
            assertEquals("바다", sea.lemma)
            assertEquals(RootType.NOUN, sea.root)
            for (text in listOf("있다는", "없다는", "아프다는")) {
                val best = parses(text, lex).first()
                assertEquals(RootType.PREDICATE, best.root, "$text gave ${best.summary}")
                assertEquals(text.dropLast(1) + "고 하는", best.full, text)
            }
        }
    }

    @Test
    fun doublePastTakesTheCorrectConnective() {
        for (text in listOf("먹었었는데", "갔었는지", "했었는데요")) {
            val best = parses(text).first()
            assertEquals(text.length, best.end, "$text gave ${best.summary}")
            assertTrue(best.parts.any { it.form in setOf("-는데", "-는지") })
        }
        assertFalse(standard("먹었었은데", "먹다", Fixtures.lexiconA))
    }

    @Test
    fun prefinalOrderAloneDoesNotLicenseTheNextEnding() {
        for (text in listOf("먹으러", "먹읍시다", "먹은", "먹더라", "먹었던", "먹으려고", "먹었었는데")) {
            assertTrue(standard(text, "먹다", Fixtures.lexiconA), text)
        }
        val invalid = listOf("먹었으러", "먹었읍시다", "먹었은", "먹었더고", "먹었으려고", "먹었었은", "먹었었는")
        assertEquals(emptyList<String>(), invalid.filter { standard(it, "먹다", Fixtures.lexiconA) })
    }

    @Test
    fun exclamatoryDaniIsNotAReconstructedQuotation() {
        val best = parses("가다니").first()
        assertEquals("가다 + -다니", best.summary, "got ${best.summary}, full form ${best.full}")
        assertEquals(null, best.full)
        for (lex in listOf(Fixtures.lexiconA, Fixtures.lexiconB)) {
            assertFalse(parses("가다니", lex).any { it.full == "가다고 하니" })
            assertTrue(parses("간다니", lex).any { it.full == "간다고 하니" })
        }
        assertTrue(parses("아프다니").any { it.full == "아프다고 하니" })
    }

    @Test
    fun emphaticGaIsPossibleBeforeTheNegativeAuxiliary() {
        val lex = Fixtures.lexiconA.with("믿어지다" to setOf(Pos.VERB))
        val text = "믿어지지가 않아요"
        assertTrue(standard(text, "믿어지다", lex), Fixtures.dump(parses(text, lex)))
        val part = parses(text, lex).first().parts.first().inner.single()
        assertEquals(ParticleCat.AUX, part.line?.particleCat)
        assertEquals("가", part.form)
        assertTrue(standard("먹지가 못했다", "먹다", lex))
        assertFalse(standard("먹지가 말다", "먹다", lex))
    }

    @Test
    fun aLinkFollowsTheDisplayedAllomorphAfterFusion() {
        for (hyphens in listOf(false, true)) {
            fun key(t: String) = if (hyphens) t else t.trim('-')
            val endings = listOf("-았-", "-었-", "-였-", "-아요", "-어요", "-여요", "-ㄴ다", "-다")
            val lex = Fixtures.lexiconA.with(*endings.map { key(it) to emptySet<Pos>() }.toTypedArray())
            for ((text, form) in listOf("했어요" to "-였-", "먹어버렸습니다" to "-었-", "가세요" to "-어요", "간다" to "-ㄴ다")) {
                val part = lookup.breakdown(parses(text, lex).first(), emptyList(), lex).parts.first { it.form == form }
                assertEquals(key(form), part.lookup, text)
            }
        }
    }

    @Test
    fun identicalFormsRetainTheirDifferentFunctionsOnTheCard() {
        val lex = Fixtures.lexiconA
        for (text in listOf("먹게", "가자")) {
            val group = KoreanAnalyzer.group(parses(text, lex)).first()
            val card = lookup.breakdown(group.best, group.alternatives, lex)
            val main = card.parts.single()
            val alternative = card.alternatives.mapNotNull { it.parts.singleOrNull() }
                .single { it.form == main.form && it.kind != main.kind }
            assertEquals(setOf(Kind.CONN.label, Kind.FINAL.label), setOf(main.kind, alternative.kind))
            assertTrue(main.gloss != alternative.gloss)
        }
    }

    @Test
    fun aBareSingleSyllableInsideAnUnknownWordAllowsLegacyFallback() {
        val lex = FixtureLexicon.of("아")
        fun fallback(text: String) = lookup.prefixOnly(text, KoreanAnalyzer.group(parses(text, lex)))
        assertTrue(fallback("아팠어요"))
        for (text in listOf("아", "아!", "아 그래")) assertFalse(fallback(text), text)
        val good = FixtureLexicon.of("아", "아프다")
        assertFalse(lookup.prefixOnly("아팠어요", KoreanAnalyzer.group(parses("아팠어요", good))))
    }

    @Test
    fun directHomophonesLeaveRoomForAFullPredicateReading() {
        val text = "가면"
        val lex = Fixtures.lexiconA.with(text to setOf(Pos.NOUN))
        val groups = KoreanAnalyzer.group(parses(text, lex))
        fun query(s: String) = (if (s == text) listOf(text, "假面", "假眠") else listOf(s)).map {
            TermResult(it, s, "", emptyArray(), emptyArray(), emptyArray())
        }.toTypedArray()
        fun cards(n: Int) = lookup.results(groups, Normalized.of(text, lookup.MAX_CHARS), text, lex, n, ::query)
        assertEquals(text, cards(1).single().term.expression)
        val pair = cards(2)
        assertEquals(text, pair.first().term.expression)
        assertEquals("가다", pair.last().breakdown?.lemma)
        assertEquals(3, cards(10).count { it.deinflected == text })
    }

    @Test
    fun auditDistinguishesIdenticallySpelledEndingsAndParticles() {
        val ending = parses("먹는").first()
        val particle = parses("학교는").first()
        assertTrue(ending.demonstrates("는", particle = false, prefinal = false))
        assertFalse(ending.demonstrates("는", particle = true, prefinal = false))
        assertTrue(particle.demonstrates("는", particle = true, prefinal = false))
        assertFalse(particle.demonstrates("는", particle = false, prefinal = false))
        val past = parses("먹었어요").first()
        assertTrue(past.demonstrates("었", particle = false, prefinal = true))
        assertFalse(past.demonstrates("았", particle = false, prefinal = true))
    }

    @Test
    fun aDictionaryRedirectToTheSameLemmaPreservesTheAnalysis() {
        fun term(text: String, glossary: String) = TermResult(
            text, text, "v", arrayOf(GlossaryEntry("test", glossary, "", "")), emptyArray(), emptyArray(),
        )
        val surface = "먹었어요"
        val entries = mapOf(
            surface to term(surface, """[["먹다",["past"]]]"""),
            "먹다" to term("먹다", """["eat"]"""),
        )
        val lex = FixtureLexicon(entries.keys.associateWith { setOf(Pos.VERB) })
        fun query(s: String) = listOfNotNull(entries[s]).toTypedArray()
        val groups = KoreanAnalyzer.group(parses(surface, lex))
        val raw = lookup.results(groups, Normalized.of(surface, lookup.MAX_CHARS), surface, lex, 20, ::query)
        assertNotNull(raw.single { it.deinflected == "먹다" }.breakdown)
        for (order in listOf(raw, raw.reversed())) {
            val merged = resolveDictionaryDeinflections(order, ::query).results.single { it.deinflected == "먹다" }
            assertEquals("먹다", merged.breakdown?.lemma)
            assertTrue(merged.process.isNotEmpty())
        }
    }
}
