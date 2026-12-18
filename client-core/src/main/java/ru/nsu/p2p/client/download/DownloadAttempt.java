package ru.nsu.p2p.client.download;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;

final class DownloadAttempt implements Runnable {

    private final Runnable action;
    private final CompletableFuture<Void> finished = new CompletableFuture<>();
    private boolean stopRequested;
    private CompletableFuture<?> pendingWait;

    DownloadAttempt(Runnable action) {
        this.action = action;
    }

    @Override
    public void run() {
        try {
            action.run();
            finished.complete(null);
        } catch (RuntimeException | Error failure) {
            finished.completeExceptionally(failure);
            throw failure;
        }
    }

    CompletionStage<Void> finished() {
        return finished.minimalCompletionStage();
    }

    void requestStop() {
        CompletableFuture<?> waitToStop;

        synchronized (this) {
            stopRequested = true;
            waitToStop = pendingWait;
        }

        if (waitToStop != null) {
            waitToStop.completeExceptionally(stopped());
        }
    }

    <T> T awaitNetwork(CompletionStage<T> operation, String interruptedMessage) {
        var wait = operation.toCompletableFuture().copy();

        synchronized (this) {
            if (stopRequested) {
                throw stopped();
            }
            pendingWait = wait;
        }

        try {
            return DownloadAwait.await(wait, interruptedMessage);
        } finally {
            synchronized (this) {
                pendingWait = null;
            }
        }
    }

    private static ClientOperationException stopped() {
        return new ClientOperationException(
            new OperationError(ErrorCode.CANCELED, "Попытка загрузки остановлена", false)
        );
    }
}