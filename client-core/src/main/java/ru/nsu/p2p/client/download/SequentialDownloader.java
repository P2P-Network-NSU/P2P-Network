package ru.nsu.p2p.client.download;

import java.nio.file.Path;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.common.model.PeerInfo;

final class SequentialDownloader {

    private final PeerTransfer peerTransfer;

    SequentialDownloader(PeerTransfer peerTransfer) {
        if (peerTransfer == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Не задан клиент для запроса чанков"
            );
        }
        this.peerTransfer = peerTransfer;
    }

    Path download(DownloadSession session, PeerInfo peer, String fileId) {
        while (!session.isComplete()) {
            int index = session.nextChunkIndex();
            byte[] data = peerTransfer.requestChunk(peer, fileId, index)
                .toCompletableFuture()
                .join();

            session.acceptChunk(index, data);
        }

        return session.finish();
    }
}