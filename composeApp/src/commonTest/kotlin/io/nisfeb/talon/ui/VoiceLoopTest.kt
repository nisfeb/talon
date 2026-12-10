package io.nisfeb.talon.ui

import io.nisfeb.talon.ai.AgentImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceLoopTest {

    @Test
    fun `voiceCommand distinguishes Talk, More, and Confirm stages`() {
        assertEquals(VoiceCommand.Stop, voiceCommand("Stop listening!"))
        assertEquals(VoiceCommand.Again, voiceCommand("please read that again"))
        assertEquals(VoiceCommand.Slower, voiceCommand("slow down"))
        assertEquals(VoiceCommand.Faster, voiceCommand("speed up"))
        assertNull(voiceCommand("more", VoiceStage.Talk))
        assertEquals(VoiceCommand.More, voiceCommand("say more", VoiceStage.More))
        assertEquals(VoiceCommand.Skip, voiceCommand("no thanks", VoiceStage.More))
        assertEquals(VoiceCommand.Send, voiceCommand("yes send it", VoiceStage.Confirm))
        assertEquals(VoiceCommand.Cancel, voiceCommand("cancel that", VoiceStage.Confirm))
        assertEquals(VoiceCommand.StartOver, voiceCommand("start over", VoiceStage.Confirm))
        assertNull(voiceCommand("What's on my calendar tomorrow"))
    }

    @Test
    fun `lookVoiceTurn matches visual prompts and ignores ordinary phrases`() {
        assertEquals(LOOK_DEFAULT, lookVoiceTurn("look"))
        assertEquals(LOOK_DEFAULT, lookVoiceTurn("What am I looking at?"))
        assertEquals(LOOK_DEFAULT, lookVoiceTurn("take a picture"))
        assertEquals("Look, what plant is this?", lookVoiceTurn("Look, what plant is this?"))
        assertEquals("Take a picture and read the sign", lookVoiceTurn("Take a picture and read the sign"))
        assertNull(lookVoiceTurn("Look into the bug"))
        assertNull(lookVoiceTurn("Look at this function in AgentLoop"))
    }

    @Test
    fun `forEar keeps short replies whole and splits long replies at sentence boundaries`() {
        val short = "Short answer."
        assertEquals(short to null, forEar(short))

        val long = (1..12).joinToString(" ") { "Sentence number $it has plenty of words to cross the ear threshold easily." }
        assertTrue(long.length > LONG_REPLY_CHARS)
        val (head, rest) = forEar(long)
        assertTrue(head.length <= REPLY_GIST_CHARS, "head=${head.length}")
        assertTrue(head.endsWith("."), "cut at sentence end: $head")
        assertTrue(!rest.isNullOrBlank())
    }

    private class FakeSpeech : Speech {
        override val available = true
        override val paced = true
        override val speaking = MutableStateFlow(false)
        val spoken = mutableListOf<String>()
        val cues = mutableListOf<Cue>()

        override fun speak(text: String) {
            speaking.value = true
            spoken += text
            speaking.value = false
        }

        override fun enqueue(text: String) {
            speaking.value = true
            spoken += text
            speaking.value = false
        }

        override fun stop() { speaking.value = false }
        override fun cue(cue: Cue) { cues += cue }
    }

    private class FakeDictation(
        private val scope: CoroutineScope,
        private val utterances: ArrayDeque<String?>,
    ) : Dictation {
        override val available = true
        override val state = MutableStateFlow<DictationState>(DictationState.Idle)

        val handsFreeFlags = mutableListOf<Boolean>()

        override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {
            handsFreeFlags += handsFree
            state.value = DictationState.Listening
            scope.launch {
                delay(5)
                val next = utterances.removeFirstOrNull()
                if (!next.isNullOrBlank()) {
                    onPartial(next)
                    onFinal(next)
                }
                state.value = DictationState.Idle
            }
        }

        override fun stop() { state.value = DictationState.Idle }
        override fun cancel() { state.value = DictationState.Idle }
    }

    private class FakeDesk(
        private val reply: suspend (String, List<AgentImage>) -> VoiceTurnOutcome,
    ) : AssistantVoiceDesk {
        val asked = mutableListOf<Pair<String, List<AgentImage>>>()
        val pendingFlow = MutableStateFlow<VoicePendingAction?>(null)
        override val pending: StateFlow<VoicePendingAction?> = pendingFlow
        var answered: Boolean? = null

        override suspend fun ask(text: String, images: List<AgentImage>): VoiceTurnOutcome {
            asked += text to images
            return reply(text, images)
        }

        override fun answerPending(allow: Boolean) {
            answered = allow
            pendingFlow.value = null
        }
    }

    private suspend fun waitIdle(loop: AssistantVoiceLoop) {
        withTimeout(5_000) {
            while (loop.running.value) delay(10)
        }
    }

    @Test
    fun `never speaks unasked, handles questions, long replies with more, pace, and glasses look`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val speech = FakeSpeech()
            val longAnswer = (1..14).joinToString(" ") { "Detail number $it is part of a long explanation for the user." }
            val photoBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02)
            val glasses = object : GlassesCamera {
                override val available = true
                override suspend fun capture(interactive: Boolean): Result<ByteArray> {
                    assertFalse(interactive, "hands-free must never trigger interactive Meta AI setup")
                    return Result.success(photoBytes)
                }
            }
            val prefs = object : VoicePrefs {
                override val confirmBeforeSend = false
                override var voiceSpeed = 1.0f
            }
            val desk = FakeDesk { q, imgs ->
                if (imgs.isNotEmpty()) VoiceTurnOutcome.Answer("That is a monstera plant.")
                else VoiceTurnOutcome.Answer(longAnswer)
            }
            val dictation = FakeDictation(
                scope,
                ArrayDeque(listOf("tell me everything", "more", "faster", "look, what plant is this", "stop")),
            )
            val loop = AssistantVoiceLoop(
                desk = desk,
                speech = speech,
                dictation = dictation,
                prefs = prefs,
                scope = scope,
                glasses = glasses,
                listenDelayMs = 0L,
            )
            // Never speaks unasked!
            assertTrue(speech.spoken.isEmpty())

            loop.tap()
            waitIdle(loop)

            assertEquals(2, desk.asked.size)
            assertEquals("tell me everything", desk.asked[0].first)
            assertTrue(desk.asked[0].second.isEmpty())
            assertEquals("look, what plant is this", desk.asked[1].first)
            assertEquals(1, desk.asked[1].second.size)
            assertEquals("image/jpeg", desk.asked[1].second.single().mimeType)
            assertTrue(desk.asked[1].second.single().bytes.contentEquals(photoBytes))
            assertTrue(speech.spoken.any { "There's more. Say more to hear it." in it }, "${speech.spoken}")
            assertTrue(speech.spoken.any { "That is a monstera plant." in it }, "${speech.spoken}")
            assertTrue(prefs.voiceSpeed > 1.0f, "faster command increased speed: ${prefs.voiceSpeed}")
            assertTrue(Cue.Sent in speech.cues && Cue.Done in speech.cues)
            assertTrue(dictation.handsFreeFlags.isNotEmpty() && dictation.handsFreeFlags.all { it }, "VoiceLoop must start dictation with handsFree=true: ${dictation.handsFreeFlags}")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `night hush silences replies past grace period and keeps them for read that again`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            var now = 1_000L
            val speech = FakeSpeech()
            val desk = FakeDesk { _, _ ->
                now += QUIET_GRACE_MS + 10_000L
                VoiceTurnOutcome.Answer("Quiet reply kept for morning.")
            }
            val dictation = FakeDictation(scope, ArrayDeque(listOf("check overnight alerts")))
            val prefs = object : VoicePrefs {
                override val confirmBeforeSend = false
                override var voiceSpeed = 1.0f
            }
            val loop = AssistantVoiceLoop(
                desk = desk,
                speech = speech,
                dictation = dictation,
                prefs = prefs,
                scope = scope,
                night = { true },
                clock = { now },
                listenDelayMs = 0L,
            )
            loop.tap()
            waitIdle(loop)
            assertTrue(speech.spoken.isEmpty(), "night mode must stay silent: ${speech.spoken}")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `host-scoped VoiceController persists across desk rebinding and routes permissions to latest desk`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val speech = FakeSpeech()
            val prefs = object : VoicePrefs {
                override val confirmBeforeSend = false
                override var voiceSpeed = 1.0f
            }
            lateinit var controller: HostVoiceController
            lateinit var desk2: FakeDesk
            val desk1 = FakeDesk { q, _ ->
                // Simulate leaving AssistantScreen and returning to a recomposed screen while
                // the host-scoped voice loop stays alive between turns.
                controller.bindDesk(desk2)
                VoiceTurnOutcome.Answer("From first desk: $q")
            }
            desk2 = FakeDesk { q, _ ->
                desk2.pendingFlow.value = VoicePendingAction("p1", "Send reply to Alice")
                withTimeout(3_000) {
                    while (desk2.answered == null) delay(5)
                }
                VoiceTurnOutcome.Answer("From second desk after permission: $q")
            }
            val dictation = FakeDictation(
                scope,
                ArrayDeque(listOf("first question", "second question", "allow", "stop")),
            )
            controller = HostVoiceController(
                speech = speech,
                dictation = dictation,
                prefs = prefs,
                scope = scope,
                listenDelayMs = 0L,
            )
            controller.bindDesk(desk1)
            assertTrue(controller.hasDesk)

            controller.start()
            waitIdle(controller.loop)

            assertEquals(listOf("first question"), desk1.asked.map { it.first })
            assertEquals(listOf("second question"), desk2.asked.map { it.first })
            assertEquals(true, desk2.answered, "spoken allow must reach the newly bound desk")
            assertTrue(speech.spoken.any { "From first desk" in it }, "${speech.spoken}")
            assertTrue(speech.spoken.any { "From second desk after permission" in it }, "${speech.spoken}")
            assertTrue(Cue.NeedsYou in speech.cues)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `host-scoped VoiceController started from Home requests and awaits desk before asking`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val speech = FakeSpeech()
            val prefs = object : VoicePrefs {
                override val confirmBeforeSend = false
                override var voiceSpeed = 1.0f
            }
            val desk = FakeDesk { q, _ -> VoiceTurnOutcome.Answer("Answered from lazy desk: $q") }
            var needed = 0
            lateinit var controller: HostVoiceController
            val dictation = FakeDictation(scope, ArrayDeque(listOf("what is next today", "stop")))
            controller = HostVoiceController(
                speech = speech,
                dictation = dictation,
                prefs = prefs,
                scope = scope,
                listenDelayMs = 0L,
                onNeedDesk = {
                    needed++
                    scope.launch {
                        delay(15)
                        controller.bindDesk(desk)
                    }
                },
            )
            assertFalse(controller.hasDesk)

            controller.start()
            waitIdle(controller.loop)

            assertEquals(1, needed, "starting from Home with no desk must invoke onNeedDesk")
            assertTrue(controller.hasDesk)
            assertEquals(listOf("what is next today"), desk.asked.map { it.first })
            assertTrue(speech.spoken.any { "Answered from lazy desk" in it }, "${speech.spoken}")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `host-scoped VoiceController fails cleanly when no desk binds before timeout`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val speech = FakeSpeech()
            val prefs = object : VoicePrefs {
                override val confirmBeforeSend = false
                override var voiceSpeed = 1.0f
            }
            val dictation = FakeDictation(scope, ArrayDeque(listOf("hello")))
            val controller = HostVoiceController(
                speech = speech,
                dictation = dictation,
                prefs = prefs,
                scope = scope,
                listenDelayMs = 0L,
                deskTimeoutMs = 40L,
            )
            controller.start()
            waitIdle(controller.loop)

            assertTrue(Cue.Error in speech.cues, "missing desk should play Error cue")
            assertTrue(speech.spoken.any { "not ready" in it.lowercase() }, "${speech.spoken}")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `AssistantSession owns and disposes attached host voice controller`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val session = io.nisfeb.talon.ui.screens.AssistantSession(scope)
            val speech = FakeSpeech()
            val prefs = object : VoicePrefs {
                override val confirmBeforeSend = false
                override var voiceSpeed = 1.0f
            }
            val dictation = object : Dictation {
                override val available = true
                override val state = MutableStateFlow<DictationState>(DictationState.Idle)
                override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {
                    state.value = DictationState.Listening
                }
                override fun stop() { state.value = DictationState.Idle }
                override fun cancel() { state.value = DictationState.Idle }
            }
            val controller = HostVoiceController(
                speech = speech,
                dictation = dictation,
                prefs = prefs,
                scope = scope,
                listenDelayMs = 0L,
            )
            val desk = FakeDesk { _, _ -> VoiceTurnOutcome.Answer("ok") }
            controller.bindDesk(desk)
            session.attachVoice(controller)

            assertEquals(controller, session.voice)
            controller.start()
            withTimeout(2_000) {
                while (!controller.running.value) delay(5)
            }
            assertTrue(controller.running.value)

            controller.stop()
            assertFalse(controller.running.value)

            controller.tap()
            withTimeout(2_000) {
                while (!controller.running.value) delay(5)
            }
            assertTrue(controller.running.value)

            session.disposeVoice()
            assertFalse(controller.running.value)
            assertFalse(controller.hasDesk)
            assertNull(session.voice)
        } finally {
            scope.cancel()
        }
    }
}
