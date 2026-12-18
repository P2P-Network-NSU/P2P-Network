package ru.nsu.p2p.client.download;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

final class DownloadAttempt implements Runnable {

    private final Runnable action;
    private final CompletableFuture<Void> finished = new CompletableFuture<>();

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
}