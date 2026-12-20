# Korean grammar for the morpheme analyzer

These files are the grammar the Korean "Morpheme analyzer" uses. They are written in learner
notation, and **the pattern is what the breakdown shows**: `먹어버렸습니다` is shown as
`먹다 + -아/어/여 버리다 + -았/었/였- + -(스)ㅂ니다`.

The analyzer never trusts a pattern blindly. It proposes a stem and a chain of lines, realizes the
chain forward with the sound rules in `Phonology.kt`, and keeps the parse only when the result is
exactly the input. A new line therefore cannot make the analyzer accept a misspelling; it can only
add readings for words it produces.

## Adding an ending

1. Add one entry to the right file, under the section it belongs to.
2. Add a row to `chimahon/src/test/resources/ko/cases.tsv` with a word that uses it and the
   expected breakdown.
3. Run `./gradlew :chimahon:testDebugUnitTest --tests "chimahon.dictionary.ko.*"`.
   `GrammarFileTest` checks the entry parses; `RoundTripTest` runs it on every stem class.

## Files

| File | Contents |
|---|---|
| `prefinals.kg` | 선어말 어미: -(으)시-, -았/었/였-, -겠-, -더- … |
| `finals.kg` | 종결 어미, by speech level |
| `connectives.kg` | 연결 어미, including multi-word ones (-기 때문에) |
| `adnominals.kg` | -는, -(으)ㄴ, -(으)ㄹ, -던; nominalizers -기, -(으)ㅁ |
| `copula.kg` | endings only 이다 / 아니다 take (-야, -에요, -라서 …) |
| `particles.kg` | 조사 with their categories |
| `quotatives.kg` | indirect quotation (-(ㄴ/는)다고 하다 …) and direct-quote markers |
| `constructions.kg` | auxiliaries and bound-noun patterns |
| `derivation.kg` | productive derivational suffixes |
| `lexicon.kg` | lexical facts including conjugation families and homographs |

## File format

```
[final] [해체]                         ← a section: the tags every entry below it has
-(으)ㄹ까          shall (I/we) …?; I wonder
-(으)ㄹ래          want to …; will you …?  [verbs]
-(으)ㄹ{게|께:nonstandard}  I'll … (for you)  [verbs]
  ↑ pattern         ↑ gloss                 ↑ the entry's own tags
```

- A line made only of `[tags]` starts a section. Its tags apply to every entry until the next
  section, which replaces them all.
- An entry is the pattern, at least two spaces (or a tab), the gloss, and then any tags of its own
  in `[brackets]`. An entry's tag replaces a section tag of the same sort: `[no 요]` replaces
  `[takes 요]`, and `[adjectives]` replaces `[verbs]`.
- `#` starts a comment. Columns need not line up.

### Kinds

Every section names one kind.

| Tag | Meaning |
|---|---|
| `[pre-final]` | pre-final ending, written `-X-`; needs `[order N]` |
| `[final]` | sentence-final ending |
| `[connective]` | connective ending |
| `[adnominal]` | adnominal ending (ends the word) |
| `[nominalizer]` | nominalizer (the word continues as a noun) |
| `[particle]` | particle; needs a category |
| `[quote marker]` | direct-quote marker, after a whole sentence |
| `[construction]` | construction ending in a predicate or `(이)다` |
| `[suffix]` | derivational suffix; needs `[makes …]` |

### Pattern marks

| Mark | Meaning | Example |
|---|---|---|
| leading `-` | attaches to what comes before | `-고` |
| `아/어/여`, `았/었/였` | vowel ending; harmony and 하 → 여 are automatic | `-아/어/여서` |
| `(으)` | 으 after a consonant other than ㄹ | `-(으)면` |
| `(스)` | 스 before ㅂ after a consonant | `-(스)ㅂ니다` |
| `(ㄴ/는)` | 는 / ㄴ for a present verb, nothing otherwise | `-(ㄴ/는)다` |
| `(는)`, `(느)` | 는 / 느 for a present verb (or 있다/없다) | `-(는)군` |
| `(느/으)` | 느 for a present verb, (으) otherwise | `-(느/으)냐` |
| `(으)ㄴ/는` | 는 for a present verb, (으)ㄴ otherwise | `-(으)ㄴ/는데` |
| leading `ㄴ ㄹ ㅁ ㅂ` | attaches as the final consonant | `-(으)ㄹ까`, `-ㅂ시오` |
| `(이)` | 이 after a consonant only | `(이)나` |
| `X/Y` (particles) | X after a consonant, Y after a vowel | `이/가`, `와/과 … vc` |
| `{a\|b}` | alternatives; groups with the same options agree | `-(으)ㄹ{락\|랑} 말{락\|랑} 하다` |
| `{a\|b:tag}` | an alternative with a register; the breakdown shows the first option and notes the other ("께 for 게") | `-(으)ㄹ{게\|께:nonstandard}` |
| `{a\|}` | optional text | `-(으)ㄴ 후{에\|}` |
| space | junction: the space may be dropped, and particles may stand in it | `-(으)ㄹ 수 {있다\|없다}` |
| `~` | a junction the standard spelling writes together: shown without a space, still accepts one (and particles, unless it follows the ending directly) | `-아/어/여~지다`, `-(으)ㄹ 만~하다` |
| last word `…다` | the construction inflects like that predicate | `-고 싶다` |
| last word `X(이)다` | the construction ends in the copula | `-고 난리(이)다` |

"Present verb" means the predicate is a verb (or, except for `(ㄴ/는)`, an existential such as
있다) and no -았/었-, -겠-, -더- or -리- stands right before the ending.

### Junctions

A space in a pattern is a junction. Writers may leave the space out (`먹을수있다`).
When a construction crosses a written space, the analysis must reach the next word boundary.
This check runs after matching endings and particles, so `먹은 후에도` works and `먹는 한약`
stops at `먹는`. Exact dictionary entries remain available.

- Connectives take 보조사 (`잊어만 가다`, `먹지는 않다`). After `-지` the object particle is
  also possible (`먹지를 않다`). Emphatic 가 appears before a negative auxiliary (`먹지가 않다`).
- A noun or nominalizer such as `수`, `적` or `-기` admits particles (`갈 수도 있다`).
- An adnominal such as `-(으)ㄴ` or `-(으)ㄹ` admits none.

Nothing lists the combinations. Write `~` instead of a space where the standard spelling joins the
words (`-는 척~하다`): the breakdown shows 척하다, and 척 하다 and 척을 하다 are still recognized. A `~`
right after the ending (`-아/어/여~지다`, `-아/어/여~하다`) takes a space (예뻐 지다) but no particle.

A connective tagged `[ends in a noun]` (`-(으)ㄹ 때`, `-(으)ㄴ 후{에|}`) may also go on as that
noun: with particles (갈 때도), with the copula (갈 때다, 갈때임), spaced or not (먹은후에).

### Tags

In conditions, `-었-` includes the double past `-었었-` (`먹었었는데`). They retain distinct
pre-final keys at the same stacking order. An ending can follow retrospective `-더-` only
when its `[after …]` explicitly names `-더-`. For example, `먹더라` and `먹던데` are possible.
Purpose `-(으)러` and propositive `-(으)ㅂ시다` attach only to a stem or honorific `-시-`.

| Tag | Meaning |
|---|---|
| `[해라체]` `[해체]` `[해요체]` `[하게체]` `[하오체]` `[하십시오체]` | speech level (finals) |
| `[verbs]` `[adjectives]` `[있다/없다]` | soft host condition, combinable: another category is allowed but flagged "cross-category" and ranked lower |
| `[copula only]` | only directly after 이다 / 아니다 |
| `[after …]` | only directly after these, separated by spaces: `stem`, a pre-final in its short form (`-시-` `-었-` `-었었-` `-겠-` `-리-` `-더-` …) or a predicate (`있다`, `이다` for the copula). Constructions default to `[after stem -시-]` |
| `[after anything]` | lifts that default |
| `[after a consonant]` / `[after a vowel]` | the host must end in a consonant / a vowel |
| `[not after …]` | never directly after these |
| `[는 form after …]` | use the 는 / 느 form after these pre-finals too (`먹었는데`) |
| `[colloquial]` `[North Korean]` `[archaic]` `[nonstandard]` | register: accepted, labelled, ranked lower (see below) |
| `[takes 요]` / `[no 요]` | allow / forbid 요 after it (default: 해체 finals and connectives take 요) |
| `[quotative]` | construction: 고 may drop and 하 may fuse (간다고 해도 → 간대도) |
| `[하 may contract]` | after a 하다 word, 하 may contract before it: 생각지 않다, 흔치 않다, 간편케 (only these endings, so 정치 stays a noun) |
| `[ends in a noun]` | connective: its last word is a noun the word may go on as (see Junctions) |
| `[show contracted]` | construction: show the contracted form as one part instead of the full construction |
| `[order N]` | pre-final order |
| `[case]` `[possessive]` `[adverbial]` `[conjunctive]` `[보조사]` `[요]` `[vocative]` | particle category |
| `[before negative auxiliary]` | only between `-지` and `않다`, `못하다` or `아니하다` |
| `[after sentence enders]` | particle: may also follow a sentence ender other than a 해 / 해요 form (했다만, 합니다만) |
| `[vowel form first]` | particle pair written vowel form first (와/과) |
| `[nouns of N+ syllables]` | particle: the host noun needs at least N syllables |
| `[short for 은/는]` | particle: a contracted form of these (ㄴ, ㄹ); it also counts as them inside constructions (먹질 않다) |
| `[makes verbs]` `[makes adjectives]` `[makes verbs or adjectives]` `[makes adverbs]` `[makes nouns]` | suffix: what the derived word is |
| `[expects X하다]` | suffix: flag the derived word when the base lacks this form (X시키다 with no X하다) |

A derived predicate conjugates as its suffix's shape usually does: -답다 and -스럽다 like ㅂ stems
(공주다워요), -하다 like 하다.

## Registers

A register says a form is outside today's standard. `archaic` is for obsolete forms and spellings:
-읍니다, -옵-, and -(으)리-, whose tag also keeps -리- from beating a modern reading before a vowel
ending (먹으려야). Written, literary and formal forms that are still in use carry no tag: -노라,
-노니, -(느/으)니라, -(으)소서, (이)여, -거늘, -으되, -(으)ㄹ진대, -(으)ㄹ지어다, -로구나.
`colloquial` is for spoken spellings (ㄹ려고, 서는 → 선), `North Korean` for the North Korean
standard (되여), and `nonstandard` for common misspellings (되요, 할께, 할꺼야). Inside `{a|b}` a
register follows the option: `{게|께:nonstandard}`.

Two spoken respellings apply to every ending and particle, so no line lists them: a final ㅇ, ㅋ or
ㅎ added to the last syllable (했습니당, 좋앜ㅋㅋ, 가랗ㅎㅎ), and the `[colloquial spellings]` of
`lexicon.kg` (고 → 구: 가려구, 먹구 싶어). Both are flagged colloquial and are a last resort: a
reading with one is kept only when it reaches further than every reading without (강 stays the
noun, and so does 가구).

## Particle stacking

At most three particles stack. A possessive (의), 요 and a vocative end the word. A case or
conjunctive particle may start a stack or follow an adverbial or a 보조사; an adverbial may follow
an adverbial or a 보조사 (에서처럼, 에게로); a 보조사 may follow anything but case or the possessive
(에서도, 만으로는; never 책을도); the possessive may follow an adverbial, a 보조사 or a conjunctive
particle (에서의, 너와의). After a vowel 는 and 를 may contract to ㄴ and ㄹ (에겐, 뭘, 먹곤, 먹질),
flagged colloquial; after an ending, never where another ending is spelled the same (가면 is
-(으)면, not -(으)며 + 는).

## lexicon.kg

Separate words with spaces or write one fact per line. Conjugation classes follow the
[National Institute of Korean Language’s spelling rules, §18](https://www.korean.go.kr/kornorms/regltn/regltnView.do?regltn_code=0001&regltn_no=223).
A lemma inherits only explicitly listed compound patterns. Vowel harmony normally uses the full
stem, so adding 프다 to a dictionary cannot change 아파 or 고파.

| Section | Contents |
|---|---|
| `[honorific 시]` | stems whose final 시 is honorific (계세요) |
| `[existential]` | existential predicates (있는, 없는데) |
| `[copula]` | 이다, 아니다 |
| `[consonant endings only]` | defective stems (갖다: no 갖어) |
| `[compound bases taking 어]` | keep 어 in compounds of the listed bases (`손써`, `받아써`) |
| `[conjugates like 믿다]` | regular stems where shape alone leaves a choice |
| `[conjugates like 듣다]`, `[conjugates like 낫다]` | ㄷ and ㅅ irregulars (`들어`, `나아`) |
| `[conjugates like 춥다]`, `[conjugates like 빨갛다]` | ㅂ and ㅎ irregulars (`추워`, `빨개`) |
| `[conjugates like 모르다]`, `[conjugates like 푸르다]` | 르 and 러 irregulars (`몰라`, `푸르러`) |
| `[also like 모르다]` | a second 르 reading for a listed 러 lemma (`일러` and `이르러`) |
| `[conjugates like 푸다]` | ㅜ drops before 어 (`퍼`) |
| `[conjugates like 돕다]` | ㅂ becomes 오 (도와) |
| `[also regular]` | listed words that also have a regular homonym (곱다 "numb": 곱아) |
| `[conjugates like 놓다]` | 놓아 / 놔; colloquially a stem 노- before ㄴ and (으) endings (논다, 노니) |
| `[conjugates like 이렇다]` | ㅎ + 어 becomes ㅐ (이래) |
| `[conjugates like 이러다]` | ㅓ + 어 becomes ㅐ (이래, 어째); other stems in ㅓ keep it (건너) |
| `[forms]` | `<form> = <lemma> <patterns…>`: whole forms no rule makes (마 = 말다 -아/어/여) |
| `[contractions]` | `<full> → <short>`: spelling contractions across morphemes (지요 → 죠) |
| `[colloquial spellings]` | `<standard> → <written>`: how an ending may be written in speech-like text (고 → 구; see Registers) |

The class lists use `*X` for X and words ending in X. Exact lemmas take precedence over suffixes,
then the longest matching suffix wins. Use `[also regular]` for an attested regular homograph
such as 묻다 (`묻어` and `물어`). The inverse index still proposes every possible stem shape.
Unlisted lemmas keep those readings, with an uncertainty tag when a join depends on the guess.

## Ranking and dictionary results

Only parses that reproduce the input are eligible. The analyzer prefers longer matches, exact
headwords and fewer penalties. Ties favor shorter chains, confirmed parts of speech, and more
of the lemma written unchanged. Lexical class rank and speech level help break remaining ties.
For an untagged lemma ending in 다, a matching quotative can outrank a guessed topic reading
(`있다는`, `아프다는`). Both readings remain available. `바다는` still favors the noun.

The analyzer uses only headword membership and recognized Yomitan rules (`v`, `adj`, `n`).
A direct lookup stays first. If at least two results fit, a full unflagged predicate reading can
appear alongside it before other homophones. A lone one-syllable headword inside a longer Hangul
word allows the repository to try legacy lookup. Different grammatical functions of one form
remain distinct in the expanded card. Links try the displayed allomorph in hyphenated and bare
dictionary formats before other spellings.

## Opt-in tests

Some tests need a file or a quiet machine, so they run only when an environment variable is set:

| Variable | Test | What it does |
|---|---|---|
| `KO_PERF=1` | `PerformanceTest` | JVM time budget per case and for a long sentence |
| `KO_AUDIT=<endings.tsv>` | `CoverageAuditTest` | checks the ending or particle function with a host and reports gaps in `build/reports/ko-audit.txt` after `coverage_waivers.tsv` |
| `KO_CORPUS=<book.epub>` and `KO_DICT=<dictionary.zip>` | `CorpusTest` | words of a book the analyzer leaves unparsed, over a real dictionary; report in `build/reports/` |
