package dev.ghost.nearbyim

import android.content.Intent
import android.net.Uri
import dev.ghost.nearbyim.core.Frame
import dev.ghost.nearbyim.core.ProtocolV4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessageEventTest {
    private fun id() = UUID.randomUUID().toString()

    @Test fun reactionReplayAndUndoNeverCreateTextRows() {
        val peer = id()
        val target = id()
        ChatStore(RuntimeEnvironment.getApplication()).use { store ->
            store.save(peer, "Peer", Frame(Frame.TEXT, target, "hello", 1), true)
            val first = Frame(Frame.REACTION_V1, id(), "p$target👍", 1)
            val decoded = ProtocolV4.decode(ProtocolV4.encode(first))
            assertTrue(store.save(peer, "Peer", decoded, false))
            assertFalse(store.save(peer, "Peer", decoded, false))
            assertEquals("👍", store.messages(peer).single().theirReaction)
            store.toggleReaction(peer, target, true, "❤️", "root")
            assertEquals("❤️", store.messages(peer).single().myReaction)
            assertNull(store.pendingReaction(peer, "wrong-root"))
            val pending = store.pendingReaction(peer, "root")
            store.toggleReaction(peer, target, true, "❤️", "root")
            store.acknowledgeReaction(peer, pending.id)
            assertEquals("s$target", store.pendingReaction(peer, "root").body)
            store.save(peer, "Peer", Frame(Frame.REACTION_V1, id(), "p$target", 2), false)
            assertFalse(store.save(peer, "Peer", first, false))
            assertEquals("", store.messages(peer).single().myReaction)
            assertEquals("", store.messages(peer).single().theirReaction)
            assertTrue(store.pendingReads(peer).isEmpty())
            val reply = Frame(Frame.REPLY_V1, id(), "p$target> hello\n\nHi", 3)
            store.save(peer, "Peer", ProtocolV4.decode(ProtocolV4.encode(reply)), false)
            assertEquals("$target:true", store.messages(peer).last().replyKey)
            assertEquals("> hello\n\nHi", store.messages(peer).last().text)
            store.deleteText(peer, target, true)
            assertFalse(store.save(peer, "Peer", first, false))
        }
    }

    @Test fun pagingIncludesOlderRowsWithIdenticalMessageTime() {
        val peer = id()
        ChatStore(RuntimeEnvironment.getApplication()).use { store ->
            repeat(205) { store.save(peer, "Peer", Frame(Frame.TEXT, id(), it.toString(), 10), true) }
            val oldest = store.messages(peer).first()
            assertEquals("5", oldest.text)
            store.save(peer, "Peer", Frame(Frame.TEXT, id(), "new", 11), false)
            assertEquals(listOf("0","1","2","3","4"), store.messagesBefore(peer, oldest, 100).map { it.text })
            assertEquals("0", store.messages(peer, 300).first().text)
        }
    }

    @Test fun incomingShareDeduplicatesFilesAndRejectsLocalPaths() {
        val uri = Uri.parse("content://provider/file")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).putExtra(Intent.EXTRA_TEXT, "caption")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri, uri))
        assertEquals(IncomingShare("caption", listOf(uri)), incomingShare(intent, "test"))
        val bad = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///private"))
        assertTrue(runCatching { incomingShare(bad, "test") }.isFailure)
    }
}
