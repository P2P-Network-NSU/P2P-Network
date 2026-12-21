package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.TransferState;

class SequentialDownloaderTest {

    private DownloadAttempt newAttempt() {
        return new DownloadAttempt(ignored -> {});
    }

    @Test
    void downloadsChunksInOrderAndReturnsFinishedFile() {
        var peerTransfer = mock(PeerTransfer.class);
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession("asdas", mock(FileManifest.class), assembler);
        var downloader = new SequentialDownloader(peerTransfer);

        var peer = new PeerInfo(
            "peer-a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH
        );
        String fileId = "file-1";
        byte[] first = {10, 20};
        byte[] second = {30};
        Path savedFile = Path.of("downloads", "book.txt");

        var lastChunkStored = new AtomicBoolean(false);
        when(assembler.isComplete()).thenAnswer(invocation -> lastChunkStored.get());
        when(peerTransfer.requestChunk(peer, fileId, 0))
            .thenReturn(CompletableFuture.completedFuture(first));
        when(peerTransfer.requestChunk(peer, fileId, 1))
            .thenReturn(CompletableFuture.completedFuture(second));
        when(assembler.acceptChunk(0, first)).thenReturn(true);
        when(assembler.acceptChunk(1, second)).thenAnswer(invocation -> {
            lastChunkStored.set(true);
            return true;
        });
        when(assembler.finish()).thenReturn(savedFile);

        assertEquals(savedFile, downloader.download(session, List.of(peer), fileId, newAttempt()));

        var order = inOrder(peerTransfer, assembler);
        order.verify(peerTransfer).requestChunk(peer, fileId, 0);
        order.verify(assembler).acceptChunk(0, first);
        order.verify(peerTransfer).requestChunk(peer, fileId, 1);
        order.verify(assembler).acceptChunk(1, second);
        order.verify(assembler).finish();
    }

    @Test
    void continuesFromMissingChunkWhenFirstPeerDisconnects() {
        var transfer = mock(PeerTransfer.class);
        var assembler = mock(ChunkAssembler.class);
        var downloader = new SequentialDownloader(transfer);
        var session = new DownloadSession("asdas", mock(FileManifest.class), assembler);

        var a = new PeerInfo("a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH);
        var b = new PeerInfo("b", new PeerAddress("127.0.0.1", 6882), Instant.EPOCH);
        String fileId = "file-1";
        byte[] first = {10, 20};
        byte[] second = {30};
        Path savedFile = Path.of("downloads", "book.txt");

        var disconnected = new ClientOperationException(
            new OperationError(ErrorCode.CONNECTION_TIMEOUT, "Пир А отключился", true)
        );
        when(transfer.requestChunk(a, fileId, 0))
            .thenReturn(CompletableFuture.completedFuture(first));
        when(transfer.requestChunk(a, fileId, 1))
            .thenReturn(CompletableFuture.failedFuture(disconnected));
        when(transfer.requestChunk(b, fileId, 1))
            .thenReturn(CompletableFuture.completedFuture(second));

        var complete = new AtomicBoolean(false);
        when(assembler.isComplete()).thenAnswer(call -> complete.get());
        when(assembler.acceptChunk(0, first)).thenReturn(true);
        when(assembler.acceptChunk(1, second)).thenAnswer(call -> {
            complete.set(true);
            return true;
        });
        when(assembler.finish()).thenReturn(savedFile);

        assertEquals(savedFile, downloader.download(session, List.of(a, b), fileId, newAttempt()));

        var order = inOrder(transfer, assembler);
        order.verify(transfer).requestChunk(a, fileId, 0);
        order.verify(assembler).acceptChunk(0, first);
        order.verify(transfer).requestChunk(a, fileId, 1);
        order.verify(transfer).requestChunk(b, fileId, 1);
        order.verify(assembler).acceptChunk(1, second);
        order.verify(assembler).finish();
        verify(transfer, never()).requestChunk(b, fileId, 0);
    }

    @Test
    void waitsForPeersAndKeepsProgressWhenLastSourceDisconnects() {
        int chunkSize = Math.toIntExact(ProtocolRules.CHUNK_SIZE_BYTES);
        var manifest = new FileManifest(
            "file-1", "book.bin", (long) chunkSize + 1, chunkSize,
            List.of("hash-0", "hash-1"), "application/octet-stream"
        );
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession("transfer-1", manifest, assembler);
        var transfer = mock(PeerTransfer.class);
        var downloader = new SequentialDownloader(transfer);
        var peer = new PeerInfo(
            "peer-a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH
        );

        byte[] firstChunk = new byte[chunkSize];
        var disconnect = new ClientOperationException(
            new OperationError(ErrorCode.CONNECTION_TIMEOUT, "Пир отключился", true)
        );

        when(assembler.isComplete()).thenReturn(false);
        when(transfer.requestChunk(peer, manifest.fileId(), 0))
            .thenReturn(CompletableFuture.completedFuture(firstChunk));
        when(assembler.acceptChunk(0, firstChunk)).thenReturn(true);
        when(transfer.requestChunk(peer, manifest.fileId(), 1))
            .thenReturn(CompletableFuture.failedFuture(disconnect));

        var failure = assertThrows(ClientOperationException.class,
            () -> downloader.download(session, List.of(peer), manifest.fileId(), newAttempt()));

        assertEquals(ErrorCode.SOURCE_UNAVAILABLE, failure.getError().code());
        assertSame(disconnect, failure.getCause());

        var snapshot = session.snapshot();
        assertEquals(TransferState.WAITING_FOR_PEERS, snapshot.state());
        assertNull(snapshot.activePeer());
        assertNull(snapshot.lastError());
        assertEquals((long) chunkSize, snapshot.verifiedBytes());
        assertEquals(1, session.nextChunkIndex());
        verify(assembler, never()).finish();
    }

    @Test
    void interruptStopsPendingChunkWithoutWritingOrSwitchingPeer() throws Exception {
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);
        var downloader = new SequentialDownloader(transfer);

        var manifest = new FileManifest(
            "file-1", "book.bin", 3, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"), "application/octet-stream"
        );
        var session = new DownloadSession("transfer-1", manifest, assembler);
        var first = new PeerInfo(
            "peer-a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH
        );
        var second = new PeerInfo(
            "peer-b", new PeerAddress("127.0.0.1", 6882), Instant.EPOCH
        );

        var requestSent = new CountDownLatch(1);
        var pendingResponse = new CompletableFuture<byte[]>();
        when(transfer.requestChunk(first, manifest.fileId(), 0)).thenAnswer(call -> {
            requestSent.countDown();
            return pendingResponse;
        });

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = workers.submit(
                () -> downloader.download(session, List.of(first, second), manifest.fileId(), newAttempt())
            );

            try {
                assertTrue(requestSent.await(2, TimeUnit.SECONDS),
                    "Загрузчик не запросил первый чанк");

                workers.shutdownNow();

                var failure = assertThrows(
                    ExecutionException.class,
                    () -> task.get(2, TimeUnit.SECONDS)
                );
                var canceled = assertInstanceOf(
                    ClientOperationException.class, failure.getCause()
                );
                assertEquals(ErrorCode.CANCELED, canceled.getError().code());

                assertTrue(pendingResponse.isCancelled());
                assertEquals(0, session.nextChunkIndex());
                verify(assembler, never()).acceptChunk(anyInt(), any(byte[].class));
                verify(assembler, never()).finish();
                verify(transfer, never()).requestChunk(eq(second), anyString(), anyInt());
            } finally {
                // Даёт завершиться и старой реализации с join(), если тест упал.
                pendingResponse.cancel(true);
            }
        }
    }

    @Test
    void stoppedAttemptDoesNotRequestChunk() {
        var transfer = mock(PeerTransfer.class);
        var assembler = mock(ChunkAssembler.class);
        var downloader = new SequentialDownloader(transfer);

        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"),
            "application/octet-stream"
        );

        var session = new DownloadSession(
            "transfer-1",
            manifest,
            assembler
        );

        var peer = new PeerInfo(
            "peer-a",
            new PeerAddress("127.0.0.1", 6881),
            Instant.EPOCH
        );

        var attempt = newAttempt();
        attempt.requestStop();

        var failure = assertThrows(
            ClientOperationException.class,
            () -> downloader.download(
                session,
                List.of(peer),
                manifest.fileId(),
                attempt
            )
        );

        assertEquals(ErrorCode.CANCELED, failure.getError().code());
        assertEquals(0, session.nextChunkIndex());
        assertEquals(0L, session.verifiedBytes());

        verifyNoInteractions(transfer);
        verify(assembler, never()).acceptChunk(
            anyInt(),
            any(byte[].class)
        );
        verify(assembler, never()).finish();
    }
}
