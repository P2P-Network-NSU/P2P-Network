package ru.nsu.p2p.client.download;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;

public final class DownloadManager implements DownloadService{

    private final ConcurrentMap<String, DownloadSession> sessions =
        new ConcurrentHashMap<>();

    @Override
    public CompletionStage<TransferSnapshot> start(DownloadRequest request) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("start ещё не реализован")
        );
    }

    @Override
    public CompletionStage<TransferSnapshot> pause(String transferId) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("pause ещё не реализован")
        );
    }

    @Override
    public CompletionStage<TransferSnapshot> resume(String transferId) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("resume ещё не реализован")
        );
    }

    @Override
    public CompletionStage<TransferSnapshot> cancel(String transferId) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("cancel ещё не реализован")
        );
    }


    @Override
    public CompletionStage<TransferSnapshot> get(String transferId) {
        if (transferId == null || transferId.isBlank()) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Не указан идентификатор загрузки"
                )
            );
        }

        var session = sessions.get(transferId);
        if (session == null) {
            var error = new OperationError(
                ErrorCode.NOT_FOUND,
                "Загрузка не найдена: " + transferId,
                false
            );
            return CompletableFuture.failedFuture(new ClientOperationException(error));
        }

        return CompletableFuture.completedFuture(session.snapshot());
    }


    @Override
    public CompletionStage<List<TransferSnapshot>> list() {
        var snapshots = sessions.values().stream()
            .map(DownloadSession::snapshot)
            .toList();

        return CompletableFuture.completedFuture(snapshots);
    }

    @Override
    public CompletionStage<String> saveCopy(String transferId, Path targetPath) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("saveCopy ещё не реализован")
        );
    }

    @Override
    public void prioritizeOffset(String transferId, long byteOffset) {
        throw new UnsupportedOperationException("prioritizeOffset ещё не реализован");
    }

    void register(DownloadSession session) {
        var previous = sessions.putIfAbsent(session.transferId(), session);
        if (previous != null) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Загрузка уже зарегистрирована: " + session.transferId()
            );
        }
    }
}
