package com.sifat.pingpong

import com.sifat.pingpong.data.chat.Attachment
import com.sifat.pingpong.data.chat.ChatMessage
import com.sifat.pingpong.data.local.mergeMessagesChronologically
import com.sifat.pingpong.ui.model.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ChatFixesUnitTest {

    @Test
    fun attachment_equalityUsesByteArrayContents() {
        val a1 = Attachment(
            id = 1L,
            position = 0,
            mediaType = "image",
            mimeType = "image/jpeg",
            fileName = "photo.jpg",
            sizeBytes = 1024L,
            remoteId = "uuid-1",
            key = byteArrayOf(1, 2, 3, 4),
            header = byteArrayOf(5, 6, 7, 8),
            localPath = "/data/user/0/photo.jpg",
            state = "downloaded",
        )
        val a2 = a1.copy(
            key = byteArrayOf(1, 2, 3, 4),
            header = byteArrayOf(5, 6, 7, 8),
        )
        val a3 = a1.copy(
            key = byteArrayOf(1, 2, 3, 9),
        )

        assertEquals(a1, a2)
        assertEquals(a1.hashCode(), a2.hashCode())
        assertNotEquals(a1, a3)
    }

    @Test
    fun mergeMessagesChronologically_placesOlderFailedMessageAtItsTimestamp() {
        val m1 = msg(localId = 1, seq = 1L, sentAt = 1_000L)
        val m2 = msg(localId = 3, seq = 2L, sentAt = 3_000L)
        val m3 = msg(localId = 4, seq = 3L, sentAt = 5_000L)
        val oldFailed = msg(localId = 2, seq = null, sentAt = 2_000L, sendState = "failed")
        val latestFailed = msg(localId = 5, seq = null, sentAt = 6_000L, sendState = "failed")

        // Simulated SQLite output with NULL seqs at the end
        val raw = listOf(m1, m2, m3, oldFailed, latestFailed)
        val sorted = mergeMessagesChronologically(raw)

        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), sorted.map { it.localId })
    }

    @Test
    fun mergeMessagesChronologically_preservesConfirmedSeqOrderDespiteClockSkew() {
        val m1 = msg(localId = 1, seq = 1L, sentAt = 1_000L)
        val m2 = msg(localId = 2, seq = 2L, sentAt = 5_000L) // peer clock ahead
        val m3 = msg(localId = 3, seq = 3L, sentAt = 2_500L) // my clock behind peer
        val failed = msg(localId = 4, seq = null, sentAt = 6_000L, sendState = "failed")

        val sorted = mergeMessagesChronologically(listOf(m1, m2, m3, failed))

        assertEquals(listOf(1L, 2L, 3L, 4L), sorted.map { it.localId })
    }

    @Test
    fun mergeMessagesChronologically_tieBreaksSameTimestampByLocalId() {
        val m1 = msg(localId = 10, seq = 1L, sentAt = 2_000L)
        val failedBefore = msg(localId = 9, seq = null, sentAt = 2_000L, sendState = "failed")
        val failedAfter = msg(localId = 11, seq = null, sentAt = 2_000L, sendState = "failed")

        val sorted = mergeMessagesChronologically(listOf(m1, failedBefore, failedAfter))

        assertEquals(listOf(9L, 10L, 11L), sorted.map { it.localId })
    }

    private fun msg(
        localId: Long,
        seq: Long?,
        sentAt: Long,
        sendState: String = "sent",
    ) = ChatMessage(
        localId = localId,
        eventId = "event-$localId",
        conversationId = 1,
        seq = seq,
        senderId = 1,
        senderName = "User",
        senderPic = null,
        isMine = true,
        body = "msg $localId",
        replyToEventId = null,
        replyPreview = null,
        replySenderName = null,
        isForwarded = false,
        sendState = sendState,
        status = MessageStatus.SENT,
        sentAt = sentAt,
        editedAt = null,
        deletedAt = null,
    )
}
