package ru.nsu.p2p.client.download;



import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.file.ChunkAssemblerFactory;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.client.tracker.TrackerGateway;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerList;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferState;

class DownloadManagerTest {

    @Test
    void getAndListReflectSessionChangesAfterRegistration() {
        var manager = new DownloadManager(
            mock(TrackerGateway.class),
            mock(ChunkAssemblerFactory.class),
            Runnable::run,
            mock(PeerTransfer.class),
            Runnable::run
        );
        var manifest = new FileManifest(
            "file-1", "book.txt", 3, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"), "text/plain"
        );
        var session = new DownloadSession(
            "transfer-1", manifest, mock(ChunkAssembler.class)
        );

        manager.register(session);

        var initial = manager.get("transfer-1").toCompletableFuture().join();
        assertEquals(TransferState.QUEUED, initial.state());

        session.waitingForPeers();

        var current = manager.get("transfer-1").toCompletableFuture().join();
        assertEquals(TransferState.WAITING_FOR_PEERS, current.state());
        assertEquals(initial.revision() + 1, current.revision());
        assertEquals(List.of(current), manager.list().toCompletableFuture().join());
    }

    @Test
    void startRegistersQueuedSessionAfterManifestArrives(@TempDir Path downloads)
        throws IOException {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var tasks = new ArrayDeque<Runnable>();
        var peerTransfer = mock(PeerTransfer.class);
        var manager = new DownloadManager(
            tracker, factory, Runnable::run, peerTransfer, tasks::addLast
        );

        var manifest = new FileManifest(
            "file-1", "book.txt", 3, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"), "text/plain"
        );
        var manifestReply = new CompletableFuture<FileManifest>();
        when(tracker.getManifest("file-1")).thenReturn(manifestReply);
        when(factory.create(manifest, downloads)).thenReturn(assembler);

        var request = new DownloadRequest("file-1", downloads.toString());
        var started = manager.start(request).toCompletableFuture();

        assertFalse(started.isDone());
        assertTrue(manager.list().toCompletableFuture().join().isEmpty());
        verifyNoInteractions(factory);

        manifestReply.complete(manifest);

        var queued = started.join();
        assertEquals(TransferState.QUEUED, queued.state());
        assertEquals("file-1", queued.fileId());
        assertEquals("book.txt", queued.fileName());
        assertFalse(queued.transferId().isBlank());
        assertEquals(queued, manager.get(queued.transferId()).toCompletableFuture().join());
        assertEquals(List.of(queued), manager.list().toCompletableFuture().join());

        verify(tracker, never()).getPeers(anyString());
        assertEquals(1, tasks.size());

        when(tracker.getPeers("file-1"))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList("file-1", List.of())
            ));

        tasks.removeFirst().run();

        var current = manager.get(queued.transferId()).toCompletableFuture().join();
        assertEquals(TransferState.WAITING_FOR_PEERS, current.state());
        assertEquals(TransferState.QUEUED, queued.state());
        assertNull(current.lastError());
        verifyNoInteractions(peerTransfer);
    }
}
