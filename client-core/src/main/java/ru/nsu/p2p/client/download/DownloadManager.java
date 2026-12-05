package ru.nsu.p2p.client.download;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;

public final class DownloadManager implements DownloadService{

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
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("get ещё не реализован")
        );
    }

    @Override
    public CompletionStage<List<TransferSnapshot>> list() {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("list ещё не реализован")
        );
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
}
