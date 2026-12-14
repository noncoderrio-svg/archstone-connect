package com.archstone.connect.voice

import java.text.Normalizer

/**
 * The read-aloud rule, ported line by line from shared/voiceText.ts (and lastWord / NOT_LEAD_WORDS from
 * shared/leadRefs.ts), so the app says exactly what the web assistant says:
 * - markdown, links, `[... hidden]` markers and symbols are never read;
 * - lead ids are read as "lead 12" (and names before ids are left out when the admin's `speak_names` is off);
 * - 10 or more digits in a row (phones, Aadhaar, account numbers) are NEVER spoken, dates are kept;
 * - only the opening of an answer is read, then "The details are on screen."
 * Pure Kotlin: no Android, so the JVM tests check it.
 *
 * Regex notes: JavaScript's `\b` and `\d` are ASCII-only; Android's regex engine (ICU) makes them Unicode. [js] turns
 * them into explicit ASCII forms so the phone matches the web exactly.
 */
enum class VoiceLang(val code: String, val tag: String, val label: String) {
    En("en", "en-IN", "English"),
    Hi("hi", "hi-IN", "हिन्दी"),
    Mr("mr", "mr-IN", "मराठी");

    companion object {
        fun of(code: String?): VoiceLang? = entries.firstOrNull { it.code == code }
    }
}

object VoiceText {
    /** Said after the spoken part when a list, table or later paragraphs were left out. */
    val DETAILS_ON_SCREEN = mapOf(
        VoiceLang.En to "The details are on screen.",
        VoiceLang.Hi to "बाकी जानकारी स्क्रीन पर है।",
        VoiceLang.Mr to "बाकी माहिती स्क्रीनवर आहे.",
    )

    /** Said when a card has to be answered by tap (web Assistant.tsx ON_SCREEN). */
    val ON_SCREEN = mapOf(
        VoiceLang.En to "Please check and confirm this one on screen.",
        VoiceLang.Hi to "कृपया इसे स्क्रीन पर देखकर पुष्टि करें।",
        VoiceLang.Mr to "कृपया हे स्क्रीनवर पाहून खात्री करा.",
    )
    val SAY_YES_NO = mapOf(
        VoiceLang.En to "Please say yes or no, or tap the card.",
        VoiceLang.Hi to "कृपया हाँ या नहीं बोलें, या कार्ड पर टैप करें।",
        VoiceLang.Mr to "कृपया हो किंवा नाही म्हणा, किंवा कार्डवर टॅप करा.",
    )
    val TAP_CARD = mapOf(
        VoiceLang.En to "Tap Yes or No on the card.",
        VoiceLang.Hi to "कार्ड पर Yes या No टैप करें।",
        VoiceLang.Mr to "कार्डवर Yes किंवा No टॅप करा.",
    )

    private class Words(val lead: String, val lakh: String, val crore: String, val rupees: String, val to: String, val and: String, val months: List<String>)

    private val WORDS = mapOf(
        VoiceLang.En to Words("lead", "lakh", "crore", "rupees", "to", "and",
            listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")),
        VoiceLang.Hi to Words("लीड", "लाख", "करोड़", "रुपये", "से", "और",
            listOf("जनवरी", "फ़रवरी", "मार्च", "अप्रैल", "मई", "जून", "जुलाई", "अगस्त", "सितंबर", "अक्टूबर", "नवंबर", "दिसंबर")),
        VoiceLang.Mr to Words("लीड", "लाख", "कोटी", "रुपये", "ते", "आणि",
            listOf("जानेवारी", "फेब्रुवारी", "मार्च", "एप्रिल", "मे", "जून", "जुलै", "ऑगस्ट", "सप्टेंबर", "ऑक्टोबर", "नोव्हेंबर", "डिसेंबर")),
    )

    // Release G: the whole short answer is read (it is 1 to 4 sentences), up to the first list.
    const val DEFAULT_MAX_CHARS = 700

    private const val W = "[A-Za-z0-9_]"
    private const val BOUND = "(?:(?<=$W)(?!$W)|(?<!$W)(?=$W))"

    /** JavaScript regex source to the same meaning here: ASCII `\b` and `\d` (see the class note). */
    internal fun js(src: String): String {
        val out = StringBuilder()
        var depth = 0
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (c == '\\' && i + 1 < src.length) {
                val n = src[i + 1]
                when {
                    n == 'b' && depth == 0 -> out.append(BOUND)
                    n == 'd' -> out.append(if (depth == 0) "[0-9]" else "0-9")
                    else -> out.append(c).append(n)
                }
                i += 2
                continue
            }
            if (c == '[') depth++ else if (c == ']' && depth > 0) depth--
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun re(src: String, ignoreCase: Boolean = false) =
        if (ignoreCase) Regex(js(src), RegexOption.IGNORE_CASE) else Regex(js(src))

    // Line kinds.
    private val FENCE = re("""^\s*(```|~~~)""")
    private val LIST_ITEM = re("""^\s*(?:[-*+•●▪◦‣–]|\d{1,3}[.)])\s+""")
    private const val TABLE_SEP_SRC = """^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)+\|?\s*$"""
    private val TABLE_SEP = re(TABLE_SEP_SRC)
    private val TABLE_ROW = re("""^\s*\|.*\|\s*$|""" + TABLE_SEP_SRC)
    private val RULE = re("""^\s*([-*_])(\s*\1){2,}\s*$""")
    private val HEADING = re("""^\s*#{1,6}\s+""")
    private val QUOTE = re("""^\s*>\s?""")

    // A sentence ends with . ? ! or the Devanagari danda, followed by a space or the end. A full stop after a short title
    // or abbreviation (Dr., Mr., e.g., No. 5) is not a sentence end. (Same rule as the web, written without a look-ahead
    // inside the look-behind.)
    private const val ABBR = """(?:Dr|Mr|Mrs|Ms|Mt|Sr|Jr|St|Shri|Smt|vs|e\.g|i\.e|approx|Rs)"""
    private val SENTENCE_END = re("""(?:(?<!\b$ABBR)(?<!\bNo)\.|(?<=\bNo)\.(?!\s*\d)|[?!।॥])(?=["'”’)]*(\s|$))""")

    private const val DEVA_WORD = """[ऀ-ॣॱ-ॿ]+"""
    private const val LATIN_NAME_WORD = """[A-Z][\p{L}\p{M}'’.-]*"""
    private const val IDS = """[(\[]\s*(?:[Ll]ead\s*)?#\s*(\d{1,9})\s*((?:,\s*#\s*\d{1,9}\s*)*)[)\]]"""
    private val NAME_BEFORE_ID = re(
        """(?:(?:$LATIN_NAME_WORD)(?:\s+$LATIN_NAME_WORD){0,5}|$DEVA_WORD(?:\s+$DEVA_WORD){0,2})\s*$IDS""",
    )
    private val NOT_NAME = setOf("call", "meet", "ask", "tell", "send", "visit", "remind", "contact", "check", "message", "whatsapp",
        "email", "lead", "leads", "customer", "client", "buyer", "and", "or", "with", "for", "to", "the", "today", "next", "also",
        "then", "both", "from", "by", "about", "after", "before", "follow", "up", "please", "only", "new", "hot", "warm", "cold",
        "आज", "कल", "परसों", "अभी", "की", "का", "के", "को", "ने", "से", "में", "पर", "और", "या", "साथ", "लिए", "बाद", "पहले",
        "मीटिंग", "लीड", "ग्राहक", "कॉल", "फ़ोन", "फोन", "विज़िट", "नया", "नई", "नवीन", "अगला", "अगली", "हॉट",
        "उद्या", "आणि", "किंवा", "सोबत", "यांना", "यांची", "यांचा", "यांचे", "ला", "चा", "ची", "चे", "भेट", "भेटी", "पुढील")
    private val ID_IN_BRACKETS = re("""\s*[(\[]\s*(?:lead\s*)?#\s*\d{1,9}\s*(?:,\s*#\s*\d{1,9}\s*)*[)\]]""", ignoreCase = true)
    // A bare "#12" reads as "lead 12", unless "lead" is already said just before it.
    private val BARE_ID = re("""(?<![\p{L}\p{N}&])(?<!(?:\blead|लीड)\s?)#\s?(\d{1,9})(?!\p{N})""", ignoreCase = true)

    /** shared/leadRefs.ts: words after which "#12" is a flat, booking, task... and not a lead. */
    val NOT_LEAD_WORDS = setOf("action", "actions", "booking", "bookings", "task", "tasks", "visit", "visits", "flat", "flats",
        "unit", "units", "tower", "towers", "payment", "payments", "receipt", "receipts", "project", "projects", "plot", "plots", "room",
        "staff", "invoice", "order", "card", "command", "job", "step", "no", "number", "item", "ticket", "block", "wing", "floor", "site")
    private val LAST_WORD = Regex("""([\p{L}\p{M}]+)[^\p{L}\p{M}\p{N}]*$""")
    fun lastWord(t: String): String = (LAST_WORD.find(t)?.groupValues?.get(1) ?: "").lowercase()

    // Dates kept whole while long numbers are removed (not when part of a longer digit run like 98-76-54-32-10).
    private val DATE_TOKEN = re(
        """(?<!\d[/.-])\b(?:\d{4}-\d{2}-\d{2}(?:[ T]\d{2}:\d{2}(?::\d{2})?)?|\d{1,2}[/.-]\d{1,2}[/.-]\d{2,4}(?:,?\s\d{1,2}[:.]\d{2})?)\b(?![/.-]\d)""",
    )
    // Ten or more digits in any script, with spaces, dashes, dots, slashes or brackets between them.
    private val LONG_NUMBER = re("""\+?\(?(?<!\p{Nd})\p{Nd}(?:[\s\-./()]{0,2}\p{Nd}){9,}(?!\p{Nd})""")
    private val LONG_DIGITS = Regex("""\p{Nd}{10,}""")
    private val ISO_DATE = re("""\b(\d{4})-(\d{2})-(\d{2})\b""")
    private val IST = re("""\s?\bIST\b""")

    private const val NUM = """\d[\d,]*(?:\.\d+)?"""
    private const val NUM_RANGE = """$NUM(?:\s?(?:–|—|-|to)\s?$NUM)?"""
    private val LAKH = re("""(?:₹|Rs\.?|INR)?\s?($NUM_RANGE)\s?(?:L\b|lakhs?\b|lacs?\b|लाख)""", ignoreCase = true)
    private val CRORE = re("""(?:₹|Rs\.?|INR)?\s?($NUM_RANGE)\s?(?:Cr\b(\.(?=\s+(\p{L})))?|crores?\b|करोड़|कोटी)""", ignoreCase = true)
    private val RUPEE_AMOUNT = re("""(?:₹|\bRs\.?|\bINR)\s?($NUM_RANGE)(?![\d,])""")
    private val RANGE_SEP = re("""\s?(?:–|—|-|to)\s?(?=\d)""")
    private val DIGIT_DASH = re("""(\d)\s?–\s?(\d)""")
    private val DEVA = Regex("[ऀ-ॿ]")

    private val IMAGE = Regex("""!\[([^\]]*)\]\([^)]*\)""")
    private val LINK = Regex("""\[([^\]]+)\]\((?:[^)\s]+)(?:\s+"[^"]*")?\)""")
    private val ANGLE_URL = Regex("""<(?:https?://|mailto:)[^>]*>""", RegexOption.IGNORE_CASE)
    private val BARE_URL = re("""\b(?:https?://|www\.)[^\s<>()]+""", ignoreCase = true)
    private val HIDDEN = re("""\[[^\]\n]{0,40}\bhidden\s*\]""", ignoreCase = true)
    private val CODE = Regex("""`+([^`]*)`+""")
    private val STRONG = Regex("""\*\*|__|~~""")
    private val EMPHASIS = Regex("""(^|[\s(])[*_]([^*_\n]+)[*_](?=[\s).,!?:;।]|$)""")
    private val SYMBOLS = Regex("""[#|<>{}\[\]^~=\\@→←⇒•●▪◦‣]""")

    /** \p{Extended_Pictographic}, ️ and ‍, by code point (the same on the phone and in tests). */
    private fun pictographic(cp: Int): Boolean =
        cp == 0xFE0F || cp == 0x200D || cp == 0xA9 || cp == 0xAE || cp == 0x203C || cp == 0x2049 || cp == 0x2122 || cp == 0x2139 ||
            cp in 0x2194..0x2199 || cp in 0x21A9..0x21AA || cp in 0x231A..0x23FF || cp == 0x24C2 || cp in 0x25AA..0x25FE ||
            cp in 0x2600..0x27BF || cp in 0x2934..0x2935 || cp in 0x2B05..0x2B55 || cp == 0x3030 || cp == 0x303D ||
            cp == 0x3297 || cp == 0x3299 || cp in 0x1F000..0x1FAFF || cp in 0x1FC00..0x1FFFD

    private fun dropPictographs(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!pictographic(cp)) out.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    /** One line of text, cleaned for speaking (no block structure left). */
    private fun cleanInline(line: String, lang: VoiceLang, names: Boolean): String {
        val w = WORDS.getValue(lang)
        var s = line
        // Images and links: keep the words, drop the address.
        s = IMAGE.replace(s, "")
        s = LINK.replace(s) { it.groupValues[1] }
        s = ANGLE_URL.replace(s, "")
        s = BARE_URL.replace(s, "")
        // Hidden-detail markers: [number hidden], [email hidden], [ID hidden], any [... hidden].
        s = HIDDEN.replace(s, "")
        // Inline code and emphasis marks.
        s = CODE.replace(s) { it.groupValues[1] }.replace("`", "")
        s = STRONG.replace(s, "")
        s = EMPHASIS.replace(s) { it.groupValues[1] + it.groupValues[2] }
        s = s.replace("*", "")
        // Lead ids.
        if (names) {
            s = ID_IN_BRACKETS.replace(s, "")
        } else {
            s = NAME_BEFORE_ID.replace(s) { m ->
                val whole = m.value
                val cut = whole.indexOfFirst { it == '(' || it == '[' }
                val words = whole.substring(0, cut).trim().split(Regex("""\s+""")).toMutableList()
                val keep = mutableListOf<String>()
                while (words.size > 1 && words[0].lowercase().replace(Regex("""[.'’-]"""), "") in NOT_NAME) keep.add(words.removeAt(0))
                if (words.size == 1 && words[0].lowercase() in NOT_NAME) keep.add(words.removeAt(0))
                val ids = (listOf(m.groupValues[1]) + Regex("[0-9]+").findAll(m.groupValues[2]).map { it.value }).joinToString(" ${w.and} ")
                // "Lead Rahul (#12)" reads "Lead 12", not "Lead lead 12".
                val saidLead = Regex("^(?:leads?|लीड)$", RegexOption.IGNORE_CASE).matches(keep.lastOrNull() ?: "")
                (if (keep.isNotEmpty()) keep.joinToString(" ") + " " else "") + (if (saidLead) "" else "${w.lead} ") + ids
            }
            s = ID_IN_BRACKETS.replace(s, "")
        }
        // "Flat #304" or "Booking #45" is not a lead: only the number is said.
        val before = s
        s = BARE_ID.replace(s) { m ->
            val id = m.groupValues[1]
            if (lastWord(before.substring(0, m.range.first)) in NOT_LEAD_WORDS) id else "${w.lead} $id"
        }
        // Long numbers (phone, Aadhaar, account numbers) are never spoken; dates are kept.
        val kept = mutableListOf<String>()
        s = DATE_TOKEN.replace(s) { m -> kept.add(m.value); "\u0000${kept.size - 1}\u0000" }
        s = LONG_NUMBER.replace(s, "")
        s = LONG_DIGITS.replace(s, "")
        s = Regex("\u0000([0-9]+)\u0000").replace(s) { kept.getOrNull(it.groupValues[1].toInt()) ?: "" }
        // Dates and times.
        s = ISO_DATE.replace(s) { m ->
            val (y, mo, d) = m.destructured
            val month = w.months.getOrNull(mo.toInt() - 1)
            if (month != null && d.toInt() in 1..31) "${d.toInt()} $month $y" else m.value
        }
        s = IST.replace(s, "")
        // Money.
        fun range(r: String) = RANGE_SEP.replaceFirst(r, " ${w.to} ")
        s = CRORE.replace(s) { m ->
            val n = m.groupValues[1]
            val dot = m.groups[2]?.value.orEmpty()
            val next = m.groups[3]?.value.orEmpty()
            // Hindi ends sentences with a danda, so "Cr. का" goes on; in Marathi "Cr. पुढे" is a new sentence.
            val goesOn = next != next.uppercase() || (lang == VoiceLang.Hi && DEVA.containsMatchIn(next))
            " ${range(n)} ${w.crore}${if (dot.isNotEmpty() && !goesOn) "." else ""}"
        }
        s = LAKH.replace(s) { m -> " ${range(m.groupValues[1])} ${w.lakh}" }
        s = RUPEE_AMOUNT.replace(s) { m -> "${range(m.groupValues[1])} ${w.rupees}" }
        s = s.replace("₹", " ${w.rupees} ")
        s = DIGIT_DASH.replace(s) { m -> "${m.groupValues[1]} ${w.to} ${m.groupValues[2]}" }
        // Symbols a voice would read out.
        s = Regex("""\s&\s""").replace(s) { " ${w.and} " }
        s = dropPictographs(s)
        s = SYMBOLS.replace(s, " ")
        s = Regex("""\(\s*\)""").replace(s, " ")
        // Tidy spaces and punctuation.
        s = Regex("""\s+""").replace(s, " ")
        s = Regex("""\s+([.,;:!?।)])""").replace(s) { it.groupValues[1] }
        s = Regex("""\(\s+""").replace(s, "(")
        s = Regex("""([,;:])(?=[.?!।])""").replace(s, "")
        s = Regex("""([.?!।])[.,;:]+""").replace(s) { it.groupValues[1] }
        s = Regex("""^[\s,.;:–—-]+""").replace(s, "")
        return s.trim()
    }

    private val ENDS_SENTENCE = Regex("""[.?!।॥]["'”’)]*$""")
    private val TRAILING_PUNCT = Regex("""[,;:–—-]+$""")

    /** Ends a heading or list item with a full stop so the voice pauses. */
    private fun endSentence(text: String, lang: VoiceLang): String {
        if (text.isEmpty()) return text
        if (ENDS_SENTENCE.containsMatchIn(text)) return text
        val stripped = TRAILING_PUNCT.replace(text, "")
        return stripped + if (lang == VoiceLang.En || lang == VoiceLang.Mr) "." else "।"
    }

    /** The longest start of [text] that fits in [max] characters and ends at a sentence end, or "" if none. */
    private fun cutAtSentence(text: String, max: Int): String {
        if (text.length <= max) return text
        var best = -1
        for (m in SENTENCE_END.findAll(text)) {
            var end = m.range.last + 1
            while (end < text.length && text[end] in "\"'”’)") end++
            if (end > max) break
            best = end
        }
        return if (best > 0) text.substring(0, best).trim() else ""
    }

    private enum class Stage { Prose, List, Rest }

    /** The part of an answer to read aloud: plain words, no markdown, ids, hidden-markers or symbols. */
    fun speakable(text: String?, lang: VoiceLang, names: Boolean, maxChars: Int = DEFAULT_MAX_CHARS): String {
        val max = maxOf(40, maxChars)
        val lines = (text ?: "").replace(Regex("\r\n?"), "\n").split("\n")

        // Opening prose: every paragraph before the first list, table or code block.
        val prose = mutableListOf<String>()
        val proseText = mutableListOf<String>() // prose lines that are not headings
        val firstList = mutableListOf<String>()
        var leftOut = false
        var inFence = false
        var stage = Stage.Prose
        val paragraph = mutableListOf<String>()
        fun flush() {
            if (paragraph.isNotEmpty()) prose.add(paragraph.joinToString(" "))
            paragraph.clear()
        }

        for (raw in lines) {
            if (FENCE.containsMatchIn(raw)) {
                inFence = !inFence; leftOut = true
                if (stage == Stage.Prose) { flush(); stage = Stage.Rest }
                continue
            }
            if (inFence) continue
            if (raw.isBlank()) {
                if (stage == Stage.Prose) flush() else if (stage == Stage.List && firstList.isNotEmpty()) stage = Stage.Rest
                continue
            }
            if (RULE.containsMatchIn(raw)) continue
            val isTable = TABLE_ROW.containsMatchIn(raw)
            val isList = !isTable && LIST_ITEM.containsMatchIn(raw)
            if (stage == Stage.Prose) {
                if (isTable) {
                    // A table without outer pipes: its header line is already in the paragraph.
                    if (TABLE_SEP.containsMatchIn(raw) && paragraph.isNotEmpty() && paragraph.last().contains('|')) {
                        val popped = paragraph.removeAt(paragraph.lastIndex)
                        val at = proseText.lastIndexOf(popped)
                        // (JavaScript's splice(-1, 1) removes the last one when it is not found.)
                        if (at >= 0) proseText.removeAt(at) else if (proseText.isNotEmpty()) proseText.removeAt(proseText.lastIndex)
                    }
                    flush(); stage = Stage.Rest; leftOut = true
                    continue
                }
                if (isList) {
                    flush()
                    // Only a heading (or nothing speakable) so far: read the heading and the list items.
                    if (proseText.any { cleanInline(it, lang, names).isNotEmpty() }) { stage = Stage.Rest; leftOut = true; continue }
                    stage = Stage.List
                } else {
                    val heading = HEADING.containsMatchIn(raw)
                    val line = QUOTE.replaceFirst(HEADING.replaceFirst(raw, ""), "")
                    if (heading) { flush(); paragraph.add(endSentence(cleanInline(line, lang, names), lang)); flush() }
                    else { paragraph.add(line); proseText.add(line) }
                    continue
                }
            }
            if (stage == Stage.List) {
                // The answer starts with a list and has no opening sentence: read the list items instead.
                if (isList) {
                    val item = endSentence(cleanInline(LIST_ITEM.replaceFirst(raw, ""), lang, names), lang)
                    if (item.isNotEmpty()) firstList.add(item)
                } else if (isTable || HEADING.containsMatchIn(raw)) {
                    stage = Stage.Rest; leftOut = true
                } else if (firstList.isNotEmpty()) {
                    // A wrapped continuation of the item above.
                    val more = cleanInline(raw, lang, names)
                    if (more.isNotEmpty()) {
                        firstList[firstList.lastIndex] = endSentence("${firstList.last().replace(Regex("[.।]$"), "")} $more", lang)
                    }
                }
                continue
            }
            // Stage Rest: something speakable remains unread.
            leftOut = true
        }
        flush()

        val parts = (prose + firstList).map { cleanInline(it, lang, names) }.filter { it.isNotEmpty() }
        var body = Regex("""\s+""").replace(parts.joinToString(" ") { endSentence(it, lang) }, " ").trim()
        if (body.length > max) {
            val cut = cutAtSentence(body, max)
            body = if (cut.isNotEmpty()) cut else {
                // One very long sentence: stop at the last word that fits.
                val slice = body.substring(0, max)
                val space = slice.lastIndexOf(' ')
                endSentence((if (space > max / 2) slice.substring(0, space) else slice).trim(), lang)
            }
            leftOut = true
        }
        if (body.isEmpty() && !leftOut) return ""
        if (!leftOut) return body
        val details = DETAILS_ON_SCREEN.getValue(lang)
        return if (body.isNotEmpty()) "$body $details" else details
    }

    // ---------- Spoken yes or no for a change card ----------
    // Only a whole, plain answer counts. "ok", "theek hai", "hmm", Marathi "हा" ("this"), anything with extra words, or with
    // both a yes and a no, give null: the assistant asks again or leaves the card to be tapped. Unclear is NEVER yes.
    private class YesNo(val yes: List<String>, val no: List<String>)

    private val YES_NO = mapOf(
        VoiceLang.En to YesNo(
            listOf("yes", "yes please", "yes confirm", "confirm", "confirm it", "go ahead", "yes go ahead", "do it", "yes do it"),
            listOf("no", "no thanks", "cancel", "cancel it", "dont", "do not", "stop"),
        ),
        VoiceLang.Hi to YesNo(
            listOf("हाँ", "हां", "हाँ जी", "हां जी", "जी हाँ", "जी हां", "हाँ कर दो", "हां कर दो", "कर दो", "haan", "haan ji", "kar do"),
            listOf("नहीं", "ना", "मत करो", "रहने दो", "कैंसल", "रद्द करो", "nahi", "mat karo"),
        ),
        VoiceLang.Mr to YesNo(
            listOf("हो", "होय", "हो करा", "करा", "ho", "hoy"),
            listOf("नाही", "नको", "नको करू", "रद्द करा", "nahi", "nako"),
        ),
    )

    private val NOTES = Regex("""\[[^\]]*\]|\([^)]*\)""")

    /** Lower case, one form of each letter, no punctuation (danda too), no "[inaudible]"-type notes, single spaces. */
    private fun plainAnswer(text: String?): String {
        var s = Normalizer.normalize(text ?: "", Normalizer.Form.NFC).lowercase()
        s = NOTES.replace(s, " ")
        s = Regex("""['’‘`´]""").replace(s, "")
        s = Regex("""[.,!?;:।॥"“”«»…–—_/-]+""").replace(s, " ")
        return Regex("""\s+""").replace(s, " ").trim()
    }

    enum class Answer { Yes, No }

    /** Yes, No, or null when the whole answer is not plainly one of them. English is understood in every language. */
    fun confirmWord(text: String?, lang: VoiceLang): Answer? {
        val said = plainAnswer(text)
        if (said.isEmpty()) return null
        val lists = if (lang == VoiceLang.En) listOf(YES_NO.getValue(VoiceLang.En)) else listOf(YES_NO.getValue(lang), YES_NO.getValue(VoiceLang.En))
        val nfc = { w: String -> Normalizer.normalize(w, Normalizer.Form.NFC) }
        val yes = lists.any { l -> l.yes.any { nfc(it) == said } }
        val no = lists.any { l -> l.no.any { nfc(it) == said } }
        return if (yes == no) null else if (yes) Answer.Yes else Answer.No
    }

    private val CONFIRM_PROMPT = mapOf(
        VoiceLang.En to "Say yes to go ahead, or no to cancel.",
        VoiceLang.Hi to "आगे बढ़ने के लिए हाँ कहें, या रद्द करने के लिए नहीं कहें।",
        VoiceLang.Mr to "पुढे जाण्यासाठी हो म्हणा, किंवा रद्द करण्यासाठी नाही म्हणा.",
    )

    /** What the assistant says after reading a change card aloud. */
    fun confirmPrompt(lang: VoiceLang): String = CONFIRM_PROMPT.getValue(lang)

    /** A change card's summary as it is read aloud: no ids, hidden markers or long numbers (see [speakable]). */
    fun cardSpoken(summary: String?, lang: VoiceLang, names: Boolean): String = speakable(summary, lang, names)

    /** Web Assistant.tsx heardWords: something other than "[inaudible]"-type notes was heard. */
    fun heardWords(text: String?): Boolean = Regex("""[\p{L}\p{N}]""").containsMatchIn(NOTES.replace(text ?: "", " "))

    /**
     * The language an answer is written in, to pick the reading voice (web assistantLogic.ts answerLang). Devanagari is
     * Hindi unless Marathi words show up (or the person chose Marathi and nothing says Hindi); anything else is English.
     */
    fun answerLang(text: String, chosen: VoiceLang?): VoiceLang {
        val deva = Regex("[ऀ-ॿ]").findAll(text).count()
        val latin = Regex("[A-Za-z]").findAll(text).count()
        if (deva == 0 || deva < latin / 3.0) return VoiceLang.En
        if (Regex("(आहे|आहेत|नाही|आणि|तुम्ही|तुमच्या|मध्ये|झाले|करा)").containsMatchIn(text)) return VoiceLang.Mr
        if (Regex("(है|हैं|नहीं|और|आपके|में|कृपया करें)").containsMatchIn(text)) return VoiceLang.Hi
        return if (chosen == VoiceLang.Mr) VoiceLang.Mr else VoiceLang.Hi
    }
}
