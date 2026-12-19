package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.file.assembler.FileAssembler;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.TransferState;
import ru.nsu.p2p.common.utils.HashUtils;

class DownloadSessionTest {

    @Test
    void advancesOnlyAfterExpectedChunkIsStored() {
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession("asdas", mock(FileManifest.class), assembler);
        byte[] chunk = {10, 20, 30};

        var writeFailure = new ClientOperationException(
            new OperationError(ErrorCode.IO_ERROR, "Не удалось записать чанк 0", false),
            new IOException("Нет места на диске")
        );

        when(assembler.acceptChunk(0, chunk))
            .thenThrow(writeFailure)
            .thenReturn(true);

        var thrown = assertThrows(
            ClientOperationException.class,
            () -> session.acceptChunk(0, chunk)
        );
        assertSame(writeFailure, thrown);
        assertEquals(0, session.nextChunkIndex());

        session.acceptChunk(0, chunk);
        assertEquals(1, session.nextChunkIndex());
    }

    @Test
    void reportsCompletionAfterLastChunkIsStored() {
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession("asdas", mock(FileManifest.class), assembler);
        byte[] chunk = {10, 20, 30};

        when(assembler.acceptChunk(0, chunk)).thenReturn(true);
        when(assembler.isComplete()).thenReturn(false, true);

        assertFalse(session.isComplete());

        session.acceptChunk(0, chunk);

        assertTrue(session.isComplete());
        assertEquals(1, session.nextChunkIndex());
    }

    @Test
    void finishReturnsPathChosenByAssembler() {
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession("asdas", mock(FileManifest.class), assembler);
        Path savedFile = Path.of("downloads", "book (1).pdf");

        when(assembler.finish()).thenReturn(savedFile);

        assertEquals(savedFile, session.finish());
        verify(assembler).finish();
    }

    @Test
    void countsOnlyBytesAcceptedByAssembler() {
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession("asdas", mock(FileManifest.class), assembler);

        byte[] first = new byte[Math.toIntExact(ProtocolRules.CHUNK_SIZE_BYTES)];
        byte[] tail = {10, 20, 30};
        var writeFailure = new ClientOperationException(
            new OperationError(ErrorCode.IO_ERROR, "Не удалось записать чанк", false)
        );

        when(assembler.acceptChunk(0, first)).thenReturn(true);
        when(assembler.acceptChunk(1, tail))
            .thenThrow(writeFailure)
            .thenReturn(true);

        assertEquals(0L, session.verifiedBytes());

        session.acceptChunk(0, first);
        assertEquals((long) first.length, session.verifiedBytes());

        assertThrows(ClientOperationException.class, () -> session.acceptChunk(1, tail));
        assertEquals((long) first.length, session.verifiedBytes());

        session.acceptChunk(1, tail);
        assertEquals((long) first.length + 3, session.verifiedBytes());
    }

    @Test
    void snapshotShowsActivePeerAndVerifiedProgress() {
        var assembler = mock(ChunkAssembler.class);
        var manifest = new FileManifest(
            "file-1", "book.txt", 3, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"), "text/plain"
        );
        var session = new DownloadSession("transfer-1", manifest, assembler);
        var peer = new PeerInfo(
            "peer-a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH
        );
        byte[] chunk = {10, 20, 30};
        when(assembler.acceptChunk(0, chunk)).thenReturn(true);

        var queued = session.snapshot();
        assertEquals("transfer-1", queued.transferId());
        assertEquals("file-1", queued.fileId());
        assertEquals("book.txt", queued.fileName());
        assertEquals(3L, queued.totalBytes());
        assertEquals(0L, queued.verifiedBytes());
        assertEquals(TransferState.QUEUED, queued.state());
        assertNull(queued.activePeer());
        assertEquals(queued, session.snapshot());

        session.downloadingFrom(peer);
        var downloading = session.snapshot();
        assertEquals(TransferState.DOWNLOADING, downloading.state());
        assertEquals(peer, downloading.activePeer());
        assertEquals(queued.revision() + 1, downloading.revision());

        session.acceptChunk(0, chunk);
        var received = session.snapshot();
        assertEquals(3L, received.verifiedBytes());
        assertEquals(downloading.revision() + 1, received.revision());
        assertEquals(TransferState.DOWNLOADING, received.state());
    }

    @Test
    void closeReleasesFileAndPreservesVerifiedChunk(@TempDir Path root)
        throws IOException {
        Path temp = Files.createDirectory(root.resolve("temp"));
        Path downloads = Files.createDirectory(root.resolve("downloads"));

        byte[] first = new byte[ProtocolRules.CHUNK_SIZE_BYTES];
        first[0] = 42;
        byte[] tail = {10, 20, 30};

        byte[] content = Arrays.copyOf(first, first.length + tail.length);
        System.arraycopy(tail, 0, content, first.length, tail.length);

        var manifest = new FileManifest(
            HashUtils.computeSha256(content),
            "book.bin",
            content.length,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of(HashUtils.computeSha256(first), HashUtils.computeSha256(tail)),
            "application/octet-stream"
        );

        try (var session = new DownloadSession(
            "transfer-1", manifest, new FileAssembler(manifest, temp, downloads)
        )) {
            session.acceptChunk(0, first);
        } // Здесь вызывается DownloadSession.close().

        try (var restored = FileAssembler.resume(manifest, temp, downloads)) {
            assertTrue(restored.hasChunk(0));
            assertFalse(restored.hasChunk(1));

            restored.acceptChunk(1, tail);
            Path saved = restored.finish();

            assertArrayEquals(content, Files.readAllBytes(saved));
        }
    }

    @Test
    void pausingWhileWaitingPreservesProgressAndIsIdempotent() {
        var assembler = mock(ChunkAssembler.class);
        byte[] firstChunk = new byte[ProtocolRules.CHUNK_SIZE_BYTES];

        var manifest = new FileManifest(
            "file-1", "book.bin", (long) firstChunk.length + 3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0", "hash-1"), "application/octet-stream"
        );
        var session = new DownloadSession("transfer-1", manifest, assembler);
        var peer = new PeerInfo(
            "peer-a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH
        );
        when(assembler.acceptChunk(0, firstChunk)).thenReturn(true);

        session.downloadingFrom(peer);
        session.acceptChunk(0, firstChunk);
        session.waitingForPeers();
        var waiting = session.snapshot();

        var paused = session.pause();

        assertEquals(TransferState.PAUSED, paused.state());
        assertEquals(waiting.transferId(), paused.transferId());
        assertEquals(waiting.verifiedBytes(), paused.verifiedBytes());
        assertEquals(1, session.nextChunkIndex());
        assertEquals(waiting.revision() + 1, paused.revision());
        assertNull(paused.activePeer());
        assertNull(paused.lastError());

        assertEquals(paused, session.pause());
        verify(assembler, never()).cancel();
        verify(assembler, never()).close();
    }

    @Test
    void resumeQueuesPausedSessionOnceAndPreservesNextChunk() {
        var assembler = mock(ChunkAssembler.class);
        byte[] firstChunk = new byte[ProtocolRules.CHUNK_SIZE_BYTES];
        var manifest = new FileManifest(
            "file-1", "book.bin", (long) firstChunk.length + 3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0", "hash-1"), "application/octet-stream"
        );
        var session = new DownloadSession("transfer-1", manifest, assembler);
        var peer = new PeerInfo(
            "peer-a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH
        );
        when(assembler.acceptChunk(0, firstChunk)).thenReturn(true);

        session.downloadingFrom(peer);
        session.acceptChunk(0, firstChunk);
        var paused = session.pause();

        assertTrue(session.queueForResume(
            new DownloadAttempt(ignored -> {})
        ));

        var queued = session.snapshot();
        assertEquals(TransferState.QUEUED, queued.state());
        assertEquals(paused.revision() + 1, queued.revision());
        assertEquals(paused.transferId(), queued.transferId());
        assertEquals((long) firstChunk.length, queued.verifiedBytes());
        assertEquals(1, session.nextChunkIndex());
        assertNull(queued.activePeer());

        assertFalse(session.queueForResume(
            new DownloadAttempt(ignored -> {})
        ));
        assertEquals(queued, session.snapshot());
    }

    private DownloadSession createSession() {
        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0"),
            "application/octet-stream"
        );

        return new DownloadSession(
            "transfer-1",
            manifest,
            mock(ChunkAssembler.class)
        );
    }

    @Test
    void rejectsSecondActiveAttempt() {
        var session = createSession();

        var first = new DownloadAttempt(ignored -> {});
        var second = new DownloadAttempt(ignored -> {});

        session.attachAttempt(first);

        var failure = assertThrows(
            ClientOperationException.class,
            () -> session.attachAttempt(second)
        );

        assertEquals(
            ErrorCode.INVALID_STATE,
            failure.getError().code()
        );
    }

    @Test
    void allowsNewAttemptAfterPreviousIsDetached() {
        var session = createSession();

        var first = new DownloadAttempt(ignored -> {});
        var second = new DownloadAttempt(ignored -> {});

        session.attachAttempt(first);
        session.detachAttempt(first);

        assertDoesNotThrow(() ->
            session.attachAttempt(second)
        );
    }

    @Test
    void lateDetachDoesNotRemoveCurrentAttempt() {
        var session = createSession();

        var first = new DownloadAttempt(ignored -> {});
        var second = new DownloadAttempt(ignored -> {});
        var third = new DownloadAttempt(ignored -> {});

        session.attachAttempt(first);
        session.detachAttempt(first);

        session.attachAttempt(second);

        // Запоздалое завершение первой попытки.
        session.detachAttempt(first);

        assertThrows(
            ClientOperationException.class,
            () -> session.attachAttempt(third)
        );
    }

    @Test
    void retryQueuesWaitingSessionOnlyOnce() {
        var session = createSession();

        session.waitingForPeers();

        var waiting = session.snapshot();
        var attempt = new DownloadAttempt(ignored -> {});

        assertTrue(session.tryQueueRetry(attempt));

        var queued = session.snapshot();

        assertEquals(TransferState.QUEUED, queued.state());
        assertEquals(waiting.revision() + 1, queued.revision());
        assertEquals(waiting.transferId(), queued.transferId());
        assertEquals(waiting.verifiedBytes(), queued.verifiedBytes());

        assertFalse(session.tryQueueRetry(
            new DownloadAttempt(ignored -> {})
        ));

        assertEquals(queued, session.snapshot());
    }

    @Test
    void retryDoesNotResumePausedSession() {
        var session = createSession();

        session.waitingForPeers();

        var paused = session.pause();

        assertFalse(session.tryQueueRetry(
            new DownloadAttempt(ignored -> {})
        ));

        assertEquals(paused, session.snapshot());
    }

    @Test
    void retryWaitsUntilPreviousAttemptIsDetached() {
        var session = createSession();

        var first = new DownloadAttempt(ignored -> {});
        var second = new DownloadAttempt(ignored -> {});

        session.attachAttempt(first);
        session.waitingForPeers();

        var waiting = session.snapshot();

        assertFalse(session.tryQueueRetry(second));
        assertEquals(waiting, session.snapshot());

        session.detachAttempt(first);

        assertTrue(session.tryQueueRetry(second));

        assertEquals(
            TransferState.QUEUED,
            session.snapshot().state()
        );
    }

    @Test
    void rejectedAttemptDoesNotOverwritePausedState() {
        var session = createSession();
        var attempt = new DownloadAttempt(ignored -> {});

        session.attachAttempt(attempt);
        session.detachAttempt(attempt);

        var paused = session.pause();

        var error = new OperationError(
            ErrorCode.INVALID_STATE,
            "Исполнитель отклонил задачу",
            false
        );

        session.rejectAttempt(attempt, error);

        assertEquals(paused, session.snapshot());
    }

    @Test
    void rejectedOldAttemptDoesNotFailNewAttempt() {
        var session = createSession();

        var first = new DownloadAttempt(ignored -> {});
        var second = new DownloadAttempt(ignored -> {});

        session.attachAttempt(first);
        session.detachAttempt(first);

        session.pause();
        session.queueForResume(second);

        var queued = session.snapshot();

        var error = new OperationError(
            ErrorCode.INVALID_STATE,
            "Исполнитель отклонил старую задачу",
            false
        );

        session.rejectAttempt(first, error);

        assertEquals(queued, session.snapshot());
    }

    @Test
    void rejectedCurrentAttemptFailsSession() {
        var session = createSession();
        var attempt = new DownloadAttempt(ignored -> {});

        session.attachAttempt(attempt);

        var error = new OperationError(
            ErrorCode.INVALID_STATE,
            "Исполнитель отклонил задачу",
            false
        );

        session.rejectAttempt(attempt, error);

        var snapshot = session.snapshot();

        assertEquals(TransferState.FAILED, snapshot.state());
        assertEquals(error, snapshot.lastError());
    }

    @Test
    void completionWinsWhenPauseIsRequestedAfterLastChunk()
        throws Exception {

        var assembler = mock(ChunkAssembler.class);

        byte[] content = {10, 20, 30};

        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            content.length,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0"),
            "application/octet-stream"
        );

        var session = new DownloadSession(
            "transfer-1",
            manifest,
            assembler
        );

        var attempt = new DownloadAttempt(ignored -> {});

        var peer = new PeerInfo(
            "peer-a",
            new PeerAddress("127.0.0.1", 6881),
            Instant.EPOCH
        );

        Path savedFile = Path.of("downloads", "book.bin");

        when(assembler.acceptChunk(0, content))
            .thenReturn(true);

        when(assembler.finish())
            .thenReturn(savedFile);

        session.attachAttempt(attempt);
        session.downloadingFrom(peer);
        session.acceptChunk(0, content);

        // Пользователь запросил паузу после записи последнего чанка.
        var pauseResult = session.requestPause()
            .toCompletableFuture();

        // Рабочий поток успел завершить сборку.
        session.finish();

        // Имитируем завершение попытки менеджером.
        session.detachAttempt(attempt);

        var result = pauseResult.get(2, TimeUnit.SECONDS);

        assertEquals(TransferState.COMPLETED, result.state());
        assertEquals(savedFile, result.localPath());
        assertEquals(content.length, result.verifiedBytes());
        assertEquals(session.snapshot(), result);
    }
}
