package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;

class SequentialDownloaderTest {

    @Test
    void downloadsChunksInOrderAndReturnsFinishedFile() {
        var peerTransfer = mock(PeerTransfer.class);
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession(assembler);
        var downloader = new SequentialDownloader(peerTransfer);

        var peer = new PeerInfo(
            "peer-a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH
        );
        String fileId = "file-1";
        byte[] first = {10, 20};
        byte[] second = {30};
        Path savedFile = Path.of("downloads", "book.txt");

        when(assembler.isComplete()).thenReturn(false, false, true);
        when(peerTransfer.requestChunk(peer, fileId, 0))
            .thenReturn(CompletableFuture.completedFuture(first));
        when(peerTransfer.requestChunk(peer, fileId, 1))
            .thenReturn(CompletableFuture.completedFuture(second));
        when(assembler.acceptChunk(0, first)).thenReturn(true);
        when(assembler.acceptChunk(1, second)).thenReturn(true);
        when(assembler.finish()).thenReturn(savedFile);

        assertEquals(savedFile, downloader.download(session, peer, fileId));

        var order = inOrder(peerTransfer, assembler);
        order.verify(peerTransfer).requestChunk(peer, fileId, 0);
        order.verify(assembler).acceptChunk(0, first);
        order.verify(peerTransfer).requestChunk(peer, fileId, 1);
        order.verify(assembler).acceptChunk(1, second);
        order.verify(assembler).finish();
    }
}
