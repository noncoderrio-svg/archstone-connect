package com.archstone.connect

import com.archstone.connect.data.AiRepository
import com.archstone.connect.data.ApiError
import com.archstone.connect.data.CardView
import com.archstone.connect.data.CrmJson
import com.archstone.connect.data.Sse
import com.archstone.connect.data.SseEvent
import com.archstone.connect.data.VoiceConfig
import com.archstone.connect.ui.assistant.CardRules
import com.archstone.connect.voice.VoiceLang
import com.archstone.connect.voice.VoiceText
import com.archstone.connect.voice.WakeDecider
import com.archstone.connect.voice.WakePolicy
import com.archstone.connect.voice.WakeWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The assistant's voice rules, ported from the web tests (tests/wake-word.test.ts, tests/voice-text.test.ts). */
class VoiceTest {
    private val en = VoiceLang.En
    private val hi = VoiceLang.Hi
    private val mr = VoiceLang.Mr

    // ---------- "Hey CRM" (shared/wakeWord.ts) ----------

    @Test fun wakeHearsTheManySpellings() {
        assertEquals("Hey CRM", WakeWord.LABEL)
        val yes = listOf(
            "hey crm", "Hey CRM", "HEY CRM!", "hey c r m", "hey c.r.m.", "hey see are em", "hey sea are am", "hey cr m",
            "hi crm", "ok crm", "okay crm", "a crm", "hey, crm", "well hey crm",
            "हे सीआरएम", "हाय सीआरएम", "ओके सीआरएम", "हे सी आर एम",
        )
        for (s in yes) assertTrue(s, WakeWord.match(s).heard)
    }

    @Test fun wakeIgnoresCrmInANormalSentence() {
        val no = listOf(
            "", "crm", "open the crm report", "hey there", "hey", "the crm is slow", "create a crm report", "सीआरएम", "hey see",
            "hey cream", "okay then crm", "a crm update went out", "A CRM lead came in", "eh crm report",
        )
        for (s in no) assertEquals(s, WakeWord.Match(false, ""), WakeWord.match(s))
        assertEquals(WakeWord.Match(false, ""), WakeWord.match(null))
    }

    @Test fun wakeKeepsWhatWasSaidAfter() {
        assertEquals("how many leads today", WakeWord.match("hey crm how many leads today").rest)
        assertEquals("show hot leads", WakeWord.match("Hey CRM, show hot leads?").rest)
        assertEquals("follow-ups due today", WakeWord.match("hey c r m. follow-ups due today!").rest)
        assertEquals("", WakeWord.match("hey crm").rest)
        assertEquals("leads over ₹5.5 lakh", WakeWord.match("hey crm leads over ₹5.5 lakh").rest)
        assertEquals(WakeWord.Match(true, ""), WakeWord.match("a crm."))
        assertEquals("आज कितने लीड्स", WakeWord.match("हे सीआरएम आज कितने लीड्स").rest)
    }

    @Test fun wakeAllowedOnlyWhenTheAdminAllows() {
        assertTrue(WakeWord.allowedByConfig(true, true))
        assertTrue("allowed by default", WakeWord.allowedByConfig(true, null))
        assertFalse(WakeWord.allowedByConfig(true, false))
        assertFalse(WakeWord.allowedByConfig(false, true))
        assertFalse(WakeWord.allowedByConfig(null, null))
        val c = CrmJson.decodeFromString(VoiceConfig.serializer(), """{"enabled":true,"mode":"push","extra":1}""")
        assertNull(c.wakeWord)
        assertTrue(WakeWord.allowedByConfig(c.enabled, c.wakeWord))
        val off = CrmJson.decodeFromString(VoiceConfig.serializer(), """{"enabled":1,"wake_word":false,"silence_seconds":1}""")
        assertFalse(WakeWord.allowedByConfig(off.enabled, off.wakeWord))
        assertEquals("never less than 2 s of silence", 2000L, off.silenceMs)
    }

    @Test fun deciderActsAtOnceWithAQuestion() {
        val woke = mutableListOf<String>()
        val d = WakeDecider { woke.add(it) }
        assertNull(d.heard("open the crm report", false, 0))
        assertNull(d.heard("hey crm show hot leads", false, 10))
        assertEquals(listOf("show hot leads"), woke)
        // The same phrase again (the final result) within 3 s is not acted on twice.
        d.heard("hey crm show hot leads", true, 20)
        assertEquals(listOf("show hot leads"), woke)
        d.heard("hey crm my follow-ups", true, 20 + WakeDecider.DEBOUNCE_MS)
        assertEquals(listOf("show hot leads", "my follow-ups"), woke)
    }

    @Test fun deciderWaitsForTheQuestionSaidInOneBreath() {
        val woke = mutableListOf<String>()
        val d = WakeDecider { woke.add(it) }
        assertEquals(WakeDecider.SETTLE_MS, d.heard("hey crm", false, 1000))
        d.tick(1500)
        assertEquals(emptyList<String>(), woke)
        assertEquals(WakeDecider.SETTLE_MS, d.heard("hey crm how", false, 1500))
        d.tick(2000)
        assertEquals("not yet: more words may come", emptyList<String>(), woke)
        assertNull(d.heard("hey crm how many leads today", false, 2100))
        assertEquals(listOf("how many leads today"), woke)
        assertFalse(d.waiting)
    }

    @Test fun deciderWakesAfterAQuietSpellOrWhenTheTurnEnds() {
        val woke = mutableListOf<String>()
        val d = WakeDecider { woke.add(it) }
        d.heard("hey crm", false, 10_000)
        d.tick(10_000 + WakeDecider.SETTLE_MS - 1)
        assertEquals(emptyList<String>(), woke)
        d.tick(10_000 + WakeDecider.SETTLE_MS)
        assertEquals(listOf(""), woke)

        val woke2 = mutableListOf<String>()
        val d2 = WakeDecider { woke2.add(it) }
        d2.heard("hey crm", false, 0)
        d2.flush(100)
        assertEquals("the recogniser ended", listOf(""), woke2)

        // "hey crm" said as the final result acts at once.
        val woke3 = mutableListOf<String>()
        WakeDecider { woke3.add(it) }.heard("hey crm", true, 0)
        assertEquals(listOf(""), woke3)

        // "a crm" then an everyday sentence never wakes it; a non-match cancels a waiting phrase.
        val woke4 = mutableListOf<String>()
        val d4 = WakeDecider { woke4.add(it) }
        d4.heard("a crm", false, 0)
        d4.heard("a crm update went out", false, 300)
        d4.tick(10_000)
        d4.flush(10_000)
        assertEquals(emptyList<String>(), woke4)
    }

    @Test fun wakeLoopTimingAndErrors() {
        assertEquals(250L, WakePolicy.quietDelay(0))
        assertEquals(250L, WakePolicy.quietDelay(2))
        assertEquals(2000L, WakePolicy.quietDelay(3))
        assertEquals(listOf(1000L, 2000L, 5000L, 10000L, 10000L), (1..5).map { WakePolicy.failDelay(it) })
        assertEquals(WakePolicy.OnError.Denied, WakePolicy.onError(WakePolicy.ERROR_INSUFFICIENT_PERMISSIONS, true))
        assertEquals(WakePolicy.OnError.Quiet, WakePolicy.onError(WakePolicy.ERROR_NO_MATCH, false))
        assertEquals(WakePolicy.OnError.Quiet, WakePolicy.onError(WakePolicy.ERROR_SPEECH_TIMEOUT, false))
        assertEquals(WakePolicy.OnError.Busy, WakePolicy.onError(WakePolicy.ERROR_RECOGNIZER_BUSY, false))
        assertEquals(WakePolicy.OnError.UseNormalRecognizer, WakePolicy.onError(WakePolicy.ERROR_LANGUAGE_NOT_SUPPORTED, true))
        assertEquals(WakePolicy.OnError.Unsupported, WakePolicy.onError(WakePolicy.ERROR_LANGUAGE_UNAVAILABLE, false))
        assertEquals(WakePolicy.OnError.Retry, WakePolicy.onError(WakePolicy.ERROR_NETWORK, false))
        assertEquals("", WakePolicy.topResult(null))
        assertEquals("", WakePolicy.topResult(listOf(null)))
        assertEquals("hey crm", WakePolicy.topResult(listOf("  hey crm ", "hey cream")))
        assertEquals(500, WakePolicy.topResult(listOf("x".repeat(900))).length)
    }

    // ---------- The read-aloud rule (shared/voiceText.ts speakable) ----------

    private fun say(t: String?, l: VoiceLang = en, names: Boolean = true, max: Int = VoiceText.DEFAULT_MAX_CHARS) = VoiceText.speakable(t, l, names, max)
    private val details get() = VoiceText.DETAILS_ON_SCREEN.getValue(en)

    @Test fun speakablePlainAndMarkdown() {
        assertEquals("", say(""))
        assertEquals("", say(null))
        assertEquals("", say("[number hidden]"))
        assertEquals("You have 3 follow-ups today.", say("You have 3 follow-ups today."))
        assertEquals("You have 3 follow-ups today.", say("You have   3\tfollow-ups   today"))
        assertEquals("Rahul has a site visit at 11:00, today. Old.", say("**Rahul** has a __site visit__ at `11:00`, *today*. ~~Old~~"))
        assertEquals("Today. You have 2 visits.", say("## Today\nYou have 2 visits."))
        assertEquals("See the brochure or visit now.", say("See [the brochure](https://example.com/b.pdf) or visit https://archstone.in/x?y=1 now."))
        assertEquals("Your top projects. $details", say("Your top projects:\n\n| Project | Leads |\n|---|---|\n| Skyline | 12 |"))
        assertEquals("You have 3 hot leads. $details", say("You have 3 hot leads.\n- Rahul Sharma (#12)\n- Priya (#13)\n- Amit (#14)"))
        assertEquals("Great work today!", say("Great work 🎉🔥 today!"))
    }

    @Test fun speakableHidesLeadIdsAndNamesWhenTold() {
        assertEquals("Call Rahul Sharma today.", say("Call Rahul Sharma (#123) today."))
        assertEquals("lead 123 wants a visit.", say("Rahul Sharma (#123) wants a visit.", names = false))
        assertEquals("Call lead 123 today.", say("Call Rahul Sharma (#123) today.", names = false))
        assertEquals("लीड 45 को आज कॉल करें।", say("राहुल शर्मा (#45) को आज कॉल करें।", hi, names = false))
        assertEquals("लीड 9 ची भेट उद्या आहे.", say("प्रिया पाटील (#9) ची भेट उद्या आहे.", mr, names = false))
        assertEquals("Open lead 88 next.", say("Open #88 next."))
        assertEquals("Flat 304 is free.", say("Flat #304 is free."))
        assertEquals("Duplicates were found.", say("Duplicates (#1, #2) were found."))
    }

    @Test fun speakableNeverSaysHiddenMarkersOrLongNumbers() {
        assertFalse(Regex("""(?i)hidden|\[|\]""").containsMatchIn(say("Phone [number hidden], email [email hidden], PAN [ID hidden].")))
        for (n in listOf("9876543210", "+91 98765 43210", "98765-43210", "1234 5678 9012", "123456789012345")) {
            val out = say("Number $n is on file.")
            assertFalse("$n -> $out", Regex("""\d{4,}|\d[\d\s-]{9,}""").containsMatchIn(out))
        }
        assertFalse(Regex("[०-९]{5,}").containsMatchIn(say("नंबर ९८७६५४३२१० है।", hi)))
        val dotted = say("Phone 98-76-54-32-10 and 98.76.54.32.10 and 98/76/54/32/10.")
        assertFalse(dotted, Regex("""\d""").containsMatchIn(dotted))
        // Dates and short numbers stay.
        assertEquals("Visit on 5 December 2026 at 11:30.", say("Visit on 2026-12-05 at 11:30 IST."))
        assertEquals("Visit on 05/12/2026.", say("Visit on 05/12/2026."))
        assertEquals("You have 42 leads.", say("You have 42 leads."))
    }

    @Test fun speakableMoneyWords() {
        assertEquals("Budget 85 lakh.", say("Budget ₹ 85 L."))
        assertEquals("Total 1.2 crore booked.", say("Total ₹ 1.2 Cr booked."))
        assertEquals("Range 80 to 90 lakh.", say("Range ₹ 80–90 L."))
        assertEquals("Token 50,000 rupees paid.", say("Token ₹ 50,000 paid."))
        assertEquals("बजट 85 लाख है।", say("बजट ₹ 85 L है।", hi))
        assertEquals("बजेट 2 कोटी आहे.", say("बजेट ₹ 2 Cr आहे.", mr))
    }

    @Test fun speakableLengthAndRealisticReply() {
        assertEquals("Should I check visits? Yes! $details", say("Should I check visits? Yes! Then call Rahul about the price and the parking and the floor.", max = 40))
        assertFalse(say("Short answer.").contains("screen"))
        val reply = "You have **3 hot leads** today; Rahul Sharma (#123) has the biggest budget at ₹ 1.2 Cr.\n\n" +
            "| Lead | Budget |\n|---|---|\n| Rahul Sharma (#123) | ₹ 1.2 Cr |\n| Priya (#5) | ₹ 90 L |"
        val withNames = say(reply)
        assertTrue(withNames, withNames.startsWith("You have 3 hot leads today; Rahul Sharma has the biggest budget at 1.2 crore."))
        val noNames = say(reply, names = false)
        assertFalse(noNames, noNames.contains("Rahul"))
        assertTrue(noNames, noNames.contains("lead 123"))
    }

    @Test fun cardIsSpokenWithoutIdsOrNumbers() {
        val said = VoiceText.cardSpoken("Reassign Rahul Sharma (#123) [number hidden] to Priya Shah", en, true)
        assertFalse(said, Regex("#|123|hidden").containsMatchIn(said))
        assertTrue(said.contains("Rahul Sharma") && said.contains("Priya Shah"))
        assertFalse(VoiceText.cardSpoken("Mark Ravi 9876543210 (#5) Hot", en, true).contains("9876543210"))
        assertFalse(VoiceText.cardSpoken("Reassign Rahul Sharma (#123) to Priya", en, false).contains("Rahul"))
    }

    // ---------- A spoken yes or no (confirmWord) ----------

    @Test fun confirmWordPlainYesAndNo() {
        for (t in listOf("yes", "Yes.", "  YES!  ", "yes please", "Yes, confirm", "confirm", "confirm it", "go ahead", "Yes, go ahead.", "do it", "yes do it"))
            assertEquals(t, VoiceText.Answer.Yes, VoiceText.confirmWord(t, en))
        for (t in listOf("no", "No.", "no thanks", "No, thanks!", "cancel", "cancel it", "don't", "Don’t", "do not", "stop"))
            assertEquals(t, VoiceText.Answer.No, VoiceText.confirmWord(t, en))
        for (t in listOf("हाँ", "हां", "हाँ जी", "जी हाँ", "हाँ, कर दो।", "कर दो", "haan", "Haan ji", "kar do", "yes"))
            assertEquals(t, VoiceText.Answer.Yes, VoiceText.confirmWord(t, hi))
        for (t in listOf("नहीं", "नहीं।", "ना", "मत करो", "रहने दो", "कैंसल", "रद्द करो", "nahi", "mat karo", "no"))
            assertEquals(t, VoiceText.Answer.No, VoiceText.confirmWord(t, hi))
        for (t in listOf("हो", "होय", "हो करा", "करा", "ho", "Hoy", "yes")) assertEquals(t, VoiceText.Answer.Yes, VoiceText.confirmWord(t, mr))
        for (t in listOf("नाही", "नको", "नको करू", "रद्द करा", "nahi", "nako", "cancel")) assertEquals(t, VoiceText.Answer.No, VoiceText.confirmWord(t, mr))
        assertEquals(VoiceText.Answer.Yes, VoiceText.confirmWord("[inaudible] yes", en))
        assertEquals(VoiceText.Answer.No, VoiceText.confirmWord("(noise) नहीं", hi))
    }

    @Test fun unclearSpeechIsNeverYes() {
        val unclear = listOf("ok", "okay", "OK.", "hmm", "theek hai", "ठीक है", "yes but tomorrow", "yes no", "no yes",
            "say yes to go ahead, or no to cancel.", "yeah", "sure", "", "   ", "[inaudible]")
        for (t in unclear) for (l in VoiceLang.entries) assertNull("$t/$l", VoiceText.confirmWord(t, l))
        assertNull(VoiceText.confirmWord("कर दो ना", hi))
        assertNull(VoiceText.confirmWord("हा", mr))
        assertNull(VoiceText.confirmWord("हा", hi))
        assertNull(VoiceText.confirmWord(null, en))
        assertNull("Marathi हो is not a Hindi yes", VoiceText.confirmWord("हो", hi))
        assertNull(VoiceText.confirmWord("हाँ", mr))
        // The prompt itself, heard back by the microphone, is never an answer.
        for (l in VoiceLang.entries) assertNull(l.name, VoiceText.confirmWord(VoiceText.confirmPrompt(l), l))
    }

    // ---------- Change cards: only an explicit Yes changes anything ----------

    private fun card(status: String = "pending", voiceOk: Boolean = true, risk: String = "normal", needsReason: Boolean = false) =
        CardView(id = 7, key = "k", tool = "assign_leads", summary = "Assign 2 leads", count = 2, status = status, voiceOk = voiceOk, risk = risk, needsReason = needsReason)

    @Test fun spokenAnswersToCards() {
        val c = card()
        assertEquals(CardRules.VoiceStep.Confirm, CardRules.voiceAnswer(c, "yes", en, 0))
        assertEquals(CardRules.VoiceStep.Cancel, CardRules.voiceAnswer(c, "no thanks", en, 0))
        assertEquals(CardRules.VoiceStep.Confirm, CardRules.voiceAnswer(c, "हाँ जी", hi, 0))
        // Unclear: ask once more, then leave it for a tap. Never a Yes.
        for (t in listOf("ok", "hmm", "yeah", "yes but tomorrow", "sure", "[inaudible]", "theek hai")) {
            val first = CardRules.voiceAnswer(c, t, en, 0)
            val second = CardRules.voiceAnswer(c, t, en, 1)
            assertTrue("$t -> $first", first == CardRules.VoiceStep.AskAgain || first == CardRules.VoiceStep.LeaveForTap)
            assertEquals(t, CardRules.VoiceStep.LeaveForTap, second)
        }
        assertEquals(CardRules.VoiceStep.LeaveForTap, CardRules.voiceAnswer(c, "", en, 0))
        // Cards the server did not clear for voice, high-risk or needing a reason: tap only, even for a clear "yes".
        assertEquals(CardRules.VoiceStep.LeaveForTap, CardRules.voiceAnswer(card(voiceOk = false), "yes", en, 0))
        assertEquals(CardRules.VoiceStep.LeaveForTap, CardRules.voiceAnswer(card(risk = "high"), "yes", en, 0))
        assertEquals(CardRules.VoiceStep.LeaveForTap, CardRules.voiceAnswer(card(needsReason = true), "yes", en, 0))
        assertEquals(CardRules.VoiceStep.NotOpen, CardRules.voiceAnswer(card(status = "done"), "yes", en, 0))
        assertEquals(CardRules.VoiceStep.NotOpen, CardRules.voiceAnswer(null, "yes", en, 0))
        assertFalse(CardRules.voiceAnswerable(card(risk = "high")))
        assertTrue(CardRules.voiceAnswerable(c))
    }

    @Test fun tappedYesNeedsReasonAndTypedCount() {
        val reason = card(needsReason = true)
        assertTrue(CardRules.tapConfirm(reason, "abc", "") is CardRules.Tap.Invalid)
        val ok = CardRules.tapConfirm(reason, "  moving to Priya ", "") as CardRules.Tap.Send
        assertEquals("moving to Priya", ok.body.reason)
        assertEquals("tap", ok.body.via)
        val high = card(risk = "high")
        assertTrue(CardRules.tapConfirm(high, "", "") is CardRules.Tap.Invalid)
        assertTrue(CardRules.tapConfirm(high, "", "two") is CardRules.Tap.Invalid)
        assertEquals(2, (CardRules.tapConfirm(high, "", " 2 ") as CardRules.Tap.Send).body.typedCount)
        val plain = CardRules.tapConfirm(card(), "", "") as CardRules.Tap.Send
        assertNull(plain.body.reason)
        assertNull(plain.body.typedCount)
        assertEquals("2 leads", CardRules.countWords(card()))
        assertEquals("Expires in 30 s", CardRules.timeLeft(30_000))
        assertEquals("Expires in 5 min", CardRules.timeLeft(300_000))
    }

    // ---------- The answer stream (POST /api/ai/converse/stream) ----------

    @Test fun sseParsesStepsAndKeepsUnfinishedEvents() {
        val (events, rest) = Sse.parse("retry: 5000\n\n: ping\n\nevent: step\ndata: {\"label\":\"Checking follow-ups\"}\n\nevent: done\ndata: {\"conv")
        assertEquals(listOf(SseEvent("step", "{\"label\":\"Checking follow-ups\"}")), events)
        assertEquals("event: done\ndata: {\"conv", rest)
        val (more, rest2) = Sse.parse("event: x\r\ndata: a\r\ndata: b\r\n\r\n")
        assertEquals(listOf(SseEvent("x", "a\nb")), more)
        assertEquals("", rest2)
    }

    @Test fun streamEventsGiveStepsTheAnswerOrTheServersError() {
        val steps = mutableListOf<String>()
        assertNull(AiRepository.handle(SseEvent("step", """{"label":" Checking follow-ups "}"""), steps::add))
        assertNull(AiRepository.handle(SseEvent("step", """{"label":""}"""), steps::add))
        assertEquals(listOf("Checking follow-ups"), steps)
        val done = AiRepository.handle(SseEvent("done", """{"conversation_id":9,"text":"You have **3** follow-ups.","tools":[{"name":"followups","label":"Follow-ups","ok":1}],"provider":"x","model":"y","cost_usd":0.01,
            "action":{"id":4,"key":"abc","tool":"assign_leads","label":"Assign","summary":"Assign 2 leads to Priya","question":"Go ahead?","records":[{"lead_id":1,"name":"Rahul"}],"count":2,"risk":"normal","needs_reason":0,"warnings":[],"status":"pending","expires_at":"2026-12-14 10:00:00","outcome":"","voice_ok":true,"needs_approval":false}}"""), steps::add)!!
        assertEquals(9L, done.conversationId)
        assertEquals(4L, done.action?.id)
        assertTrue(done.action!!.voiceOk)
        assertTrue(done.tools.single().ok)
        try {
            AiRepository.handle(SseEvent("error", """{"status":429,"error":"Too many requests. Please wait a minute."}"""), steps::add)
            fail("an error event throws")
        } catch (e: ApiError) {
            assertEquals(429, e.status)
            assertEquals("Too many requests. Please wait a minute.", e.message)
        }
        try {
            AiRepository.handle(SseEvent("done", "not json"), steps::add)
            fail("an unreadable answer throws")
        } catch (e: ApiError) {
            assertEquals(500, e.status)
        }
        assertTrue(404 in AiRepository.NO_STREAM && 503 in AiRepository.NO_STREAM && 429 !in AiRepository.NO_STREAM)
    }
}
