package ru.nsu.p2p.client.download;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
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

    Path download(DownloadSession session, List<PeerInfo> peers, String fileId) {
        var sources = List.copyOf(peers).iterator();
        ClientOperationException lastSourceFailure = null;

        while (!session.isComplete() && sources.hasNext()) {
            PeerInfo peer = sources.next();
            session.downloadingFrom(peer);

            while (!session.isComplete()) {
                int index = session.nextChunkIndex();
                byte[] data;

                try {
                    data = requestChunk(peer, fileId, index);
                } catch (ClientOperationException e) {
                    if (!canSwitchPeer(e)) {
                        throw e;
                    }
                    lastSourceFailure = e;
                    break;
                }

                session.acceptChunk(index, data);
            }
        }

        if (session.isComplete()) {
            return session.finish();
        }

        session.waitingForPeers();

        var error = new OperationError(
            ErrorCode.SOURCE_UNAVAILABLE,
            "Закончились источники для чанка " + session.nextChunkIndex(),
            true
        );
        throw new ClientOperationException(error, lastSourceFailure);
    }

    private byte[] requestChunk(PeerInfo peer, String fileId, int index) {
        var response = peerTransfer.requestChunk(peer, fileId, index)
            .toCompletableFuture();

        try {
            return response.get();
        } catch (InterruptedException e) {
            response.cancel(true);
            Thread.currentThread().interrupt();

            throw new ClientOperationException(
                new OperationError(ErrorCode.CANCELED, "Ожидание чанка прервано", false),
                e
            );
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ClientOperationException failure) {
                throw failure;
            }
            throw new CompletionException(e.getCause());
        }
    }

    private boolean canSwitchPeer(ClientOperationException failure) {
        return switch (failure.getError().code()) {
            case CONNECTION_TIMEOUT, SOURCE_UNAVAILABLE, NOT_FOUND -> true;
            default -> false;
        };
    }
}