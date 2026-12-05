package ru.nsu.p2p.client.download;



import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import java.util.List;
import org.junit.jupiter.api.Test;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.TransferState;

class DownloadManagerTest {

    @Test
    void getAndListReflectSessionChangesAfterRegistration() {
        var manager = new DownloadManager();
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
}
