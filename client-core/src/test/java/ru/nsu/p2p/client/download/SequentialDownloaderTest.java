package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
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

        assertEquals(savedFile, downloader.download(session, List.of(peer), fileId));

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

        assertEquals(savedFile, downloader.download(session, List.of(a, b), fileId));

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
            () -> downloader.download(session, List.of(peer), manifest.fileId()));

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
}
