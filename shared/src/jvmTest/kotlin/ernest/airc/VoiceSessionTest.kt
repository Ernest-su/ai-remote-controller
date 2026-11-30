package ernest.airc

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.*

class VoiceSessionTest {
    @Test
    fun blockAggregationPreservesTailAndNeverExceedsDurationBudget() {
        val buffer = VoicePcmBuffer()
        val source = ByteArray(VoicePcm.FRAME_BYTES + 42) { (it % 251).toByte() }
        buffer.append(source.copyOfRange(0, 14))
        assertNull(buffer.peek())
        buffer.append(source.copyOfRange(14, source.size))
        assertContentEquals(source.copyOf(VoicePcm.FRAME_BYTES), buffer.take())
        buffer.finish()
        assertContentEquals(source.copyOfRange(VoicePcm.FRAME_BYTES, source.size), buffer.take())

        val bounded = VoicePcmBuffer()
        val frame = ByteArray(VoicePcm.FRAME_BYTES)
        repeat(VoicePcm.MAX_BYTES / frame.size) {
            bounded.append(frame)
            assertEquals(frame.size, bounded.take().size)
        }
        bounded.append(frame)
        bounded.finish()
        assertEquals(1_920_000, bounded.captured)
        assertNull(bounded.peek())
    }

    @Test
    fun overflowFailsWithoutOverwritingBeginning() {
        val buffer = VoicePcmBuffer()
        val first = ByteArray(VoicePcm.FRAME_BYTES) { 127 }
        buffer.append(first)
        repeat(399) { buffer.append(ByteArray(VoicePcm.FRAME_BYTES)) }
        val failure = assertFailsWith<VoiceSessionException> { buffer.append(first) }
        assertEquals(VoiceFailure.BUFFER_FULL, failure.failure)
        assertContentEquals(first, buffer.take())
    }

    @Test
    fun preparationCreditAndDrainRequireValidPhaseAndCounters() {
        val peer = VoicePeer()
        assertFalse(peer.canSend(640))
        assertEquals(VoiceReply.PREPARED, peer.reply("""{"prepared":true,"windowBytes":128000}"""))
        assertFalse(peer.canSend(640))
        assertEquals(VoiceReply.READY, peer.reply("""{"ready":true,"sampleRate":16000,"channels":1}"""))
        repeat(200) { peer.sent(640) }
        assertFalse(peer.canSend(640))
        peer.reply("""{"consumedBytes":640}""")
        assertTrue(peer.canSend(640))
        peer.sent(640)
        assertEquals(VoiceFailure.PROTOCOL,
            assertFailsWith<VoiceSessionException> { peer.reply("""{"consumedBytes":999999}""") }.failure)
        peer.ending = true
        assertEquals(VoiceFailure.INCOMPLETE,
            assertFailsWith<VoiceSessionException> {
                peer.reply("""{"stopped":true,"cancelled":false,"receivedBytes":128640,"injectedBytes":128000}""")
            }.failure)
        assertEquals(VoiceReply.STOPPED,
            peer.reply("""{"stopped":true,"cancelled":false,"receivedBytes":128640,"injectedBytes":128640}"""))
    }

    @Test
    fun targetErrorsUseStableLocalMappingAndCancelRequiresMatchingResponse() {
        val peer = VoicePeer()
        assertEquals(VoiceFailure.TARGET_REJECTED,
            assertFailsWith<VoiceSessionException> { peer.reply("""{"error":"any target message"}""") }.failure)
        peer.cancelling = true
        assertFailsWith<VoiceSessionException> { peer.reply("""{"stopped":true,"cancelled":false}""") }
        assertEquals(VoiceReply.STOPPED, peer.reply("""{"stopped":true,"cancelled":true}"""))
    }

    @Test
    fun permissionDenialNeverOpensCaptureSocketAndFallsBackToText() = runBlocking {
        val platform = Fixture()
        val controller = VoiceSessionController(this, platform) { true }.also { platform.controller = it }
        platform.permission = VoiceEvent.Permission(false, VoiceFailure.PERMISSION_SETTINGS)
        assertNotNull(controller.start(destination))
        val state = withTimeout(1000) { controller.state.first { it.fallbackToText } }
        assertEquals(VoiceFailure.PERMISSION_SETTINGS.message, state.notice)
        assertEquals(listOf("permission"), platform.commands)
    }

    @Test
    fun firstGrantRequiresAnotherGestureBeforeCapturing() = runBlocking {
        val platform = Fixture()
        val controller = VoiceSessionController(this, platform) { true }.also { platform.controller = it }
        platform.permission = VoiceEvent.Permission(true, prompted = true)
        assertNotNull(controller.start(destination))
        val prompted = withTimeout(1000) { controller.state.first { it.notice != null } }
        assertEquals("麦克风已授权，请重新按住说话", prompted.notice)
        assertEquals(listOf("permission"), platform.commands)

        platform.permission = VoiceEvent.Permission(true)
        val token = assertNotNull(controller.start(destination))
        platform.receive(VoiceEvent.Pcm(ByteArray(640)))
        controller.release(token)
        withTimeout(1000) { controller.state.first { it.phase == VoicePhase.IDLE } }
        assertEquals(640, platform.delivered)
    }

    @Test
    fun shortPressDoesNotOpenSocketAndReleaseDrainsTheCompleteUtterance() = runBlocking {
        val platform = Fixture()
        val controller = VoiceSessionController(this, platform) { true }.also { platform.controller = it }
        val short = assertNotNull(controller.start(destination))
        platform.receive(VoiceEvent.Pcm(ByteArray(24)))
        controller.release(short)
        withTimeout(1000) { controller.state.first { it.phase == VoicePhase.IDLE } }
        assertFalse("open" in platform.commands)

        val token = assertNotNull(controller.start(destination))
        platform.receive(VoiceEvent.Pcm(ByteArray(640 + 28)))
        controller.release(token)
        withTimeout(1000) { controller.state.first { it.phase == VoicePhase.IDLE } }
        assertEquals(listOf(640, 28), platform.frames)
        assertEquals(668, platform.delivered)
        assertTrue(platform.commands.indexOf("end") < platform.commands.indexOf("close"))
    }

    @Test
    fun reopenWaitsForCancelledRunAndIgnoresItsGestureAndEvents() = runBlocking {
        val platform = Fixture()
        val controller = VoiceSessionController(this, platform) { true }.also { platform.controller = it }
        val old = assertNotNull(controller.start(destination))
        platform.receive(VoiceEvent.Pcm(ByteArray(640)))
        withTimeout(1000) { controller.state.first { it.phase == VoicePhase.RECORDING } }
        withTimeout(1000) { while ("start" !in platform.commands) yield() }
        platform.holdCancel = true
        controller.cancel(old)
        withTimeout(1000) { controller.state.first { it.phase == VoicePhase.CLEANING } }
        assertNull(controller.start(destination))
        platform.receive(VoiceEvent.Reply("""{"stopped":true,"cancelled":true}"""))
        withTimeout(1000) { controller.state.first { it.phase == VoicePhase.IDLE } }
        val fresh = assertNotNull(controller.start(destination))
        assertNotEquals(old, fresh)
        controller.release(old)
        controller.receive("voice-$old", VoiceEvent.Pcm(ByteArray(640)))
        platform.receive(VoiceEvent.Pcm(ByteArray(1280)))
        controller.release(fresh)
        withTimeout(1000) { controller.state.first { it.phase == VoicePhase.IDLE } }
        assertEquals(listOf(640, 640), platform.frames.takeLast(2))
        assertEquals(1280, platform.delivered)
    }

    private class Fixture : VoicePlatform {
        lateinit var controller: VoiceSessionController
        var permission = VoiceEvent.Permission(true)
        var holdCancel = false
        val commands = mutableListOf<String>()
        val frames = mutableListOf<Int>()
        var delivered = 0
        private var sent = 0
        private var id = ""
        fun receive(event: VoiceEvent) = controller.receive(id, event)
        private fun command(name: String, action: () -> Unit = {}): Boolean {
            commands += name
            action()
            return true
        }

        override fun requestPermission(id: String) = command("permission") {
            this.id = id
            sent = 0
            receive(permission)
        }

        override fun startCapture(id: String) = command("capture")
        override fun stopCapture(id: String) = command("stop-capture") { receive(VoiceEvent.CaptureStopped) }
        override fun open(id: String, destination: VoiceDestination) = command("open") { receive(VoiceEvent.Opened) }
        override fun sendText(id: String, text: String) = command(text) {
            when (text) {
                "start" -> receive(VoiceEvent.Reply("""{"ready":true,"sampleRate":16000,"channels":1}"""))
                "end" -> receive(VoiceEvent.Reply("""{"stopped":true,"cancelled":false,"receivedBytes":$sent,"injectedBytes":$sent}"""))
                "cancel" -> if (!holdCancel) receive(VoiceEvent.Reply("""{"stopped":true,"cancelled":true}"""))
                else -> receive(VoiceEvent.Reply("""{"prepared":true,"windowBytes":128000}"""))
            }
        }

        override fun sendPcm(id: String, bytes: ByteArray) = command("pcm") {
            frames += bytes.size
            sent += bytes.size
        }

        override fun close(id: String) = command("close") { receive(VoiceEvent.Closed) }
        override fun delivered(bytes: Int) { delivered = bytes }
        override fun failed(failure: VoiceFailure) = Unit
    }

    private val destination = VoiceDestination("test-session", "127.0.0.1:9876")
}
