package ru.nsu.p2p.client.download;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.common.transfer.TransferState;

/**
 * Представляет состояние одной загрузки на протяжении
 * всего её жизненного цикла.
 *
 * <p>Хранит манифест, подтверждённый прогресс, сборщик файла
 * и текущую попытку скачивания. Одна сессия может последовательно
 * выполнять несколько попыток скачивания.
 *
 * <p>Управляет переходами между состояниями загрузки и исключает
 * одновременное назначение нескольких активных попыток.
 *
 * <p>Доступ к изменяемому состоянию защищён монитором сессии.
 * Длительная финализация файла выполняется вне монитора.
 */
final class DownloadSession implements AutoCloseable {

    private final ChunkAssembler assembler;
    private final String transferId;
    private final FileManifest manifest;
    private int nextChunkIndex;
    private long verifiedBytes;
    private TransferState state = TransferState.QUEUED;
    private int revision;
    private PeerInfo activePeer;
    private Path localPath;
    private OperationError lastError;
    private DownloadAttempt currentAttempt;
    private CompletableFuture<TransferSnapshot> pendingPause;

    DownloadSession(String transferId, FileManifest manifest, ChunkAssembler assembler) {
        if (assembler == null || transferId == null || transferId.isBlank() || manifest == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Невалидные параметры в конструкторе сессии загрузки"
            );
        }

        this.assembler = assembler;
        this.transferId = transferId;
        this.manifest = manifest;

        long size = manifest.chunkSizeBytes();
        for (int i = 0; i < manifest.chunkHashes().size(); i++) {
            if (assembler.hasChunk(i)) {
                verifiedBytes += Math.min(size, manifest.sizeBytes() - i * size);
            }
        }
        skipVerifiedChunks();
    }

    private void skipVerifiedChunks() {
        while (nextChunkIndex < manifest.chunkHashes().size()
                && assembler.hasChunk(nextChunkIndex)) {
            nextChunkIndex++;
        }
    }

    String fileId() {
        return manifest.fileId();
    }

    @Override
    public synchronized void close() {
        assembler.close();
    }

    synchronized int nextChunkIndex() {
        return nextChunkIndex;
    }

    synchronized void acceptChunk(int index, byte[] data) {
        if (index != nextChunkIndex) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Ожидался чанк " + nextChunkIndex + ", получен " + index
            );
        }

        if (!assembler.acceptChunk(index, data)) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Чанк " + index + " уже сохранён сборщиком"
            );
        }

        nextChunkIndex++;
        skipVerifiedChunks();
        verifiedBytes += data.length;
        revision++;
    }

    synchronized boolean isComplete() {
        return assembler.isComplete();
    }

    Path finish() {
        synchronized (this) {
            if (state == TransferState.COMPLETED) {
                return localPath;
            }

            if (state != TransferState.DOWNLOADING
                    && state != TransferState.QUEUED) {
                throw ClientOperationExceptions.createInvalidStateException(
                        "Нельзя завершить загрузку в состоянии " + state
                );
            }

            activePeer = null;
            state = TransferState.VERIFYING;
            revision++;
        }

        Path savedFile = assembler.finish();

        synchronized (this) {
            if (state != TransferState.VERIFYING) {
                throw ClientOperationExceptions.createInvalidStateException(
                        "Состояние изменилось во время проверки: " + state
                );
            }

            localPath = savedFile;
            state = TransferState.COMPLETED;
            revision++;

            return localPath;
        }
    }

    synchronized long verifiedBytes() {
        return verifiedBytes;
    }

    synchronized TransferSnapshot snapshot() {
        return new TransferSnapshot(
            transferId,
            revision,
            manifest.fileId(),
            manifest.originalName(),
            state,
            manifest.sizeBytes(),
            verifiedBytes,
            0,
            activePeer,
            localPath,
            lastError
        );
    }

    synchronized void downloadingFrom(PeerInfo peer) {
        if (peer == null) {
            throw ClientOperationExceptions.createInvalidArgumentException("Не указан пир");
        }
        if (state == TransferState.COMPLETED) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Загрузка уже завершена"
            );
        }
        if (state == TransferState.DOWNLOADING && peer.equals(activePeer)) {
            return;
        }

        activePeer = peer;
        state = TransferState.DOWNLOADING;
        revision++;
    }

    synchronized void waitingForPeers() {
        if (state == TransferState.WAITING_FOR_PEERS) {
            return;
        }
        if (state != TransferState.QUEUED && state != TransferState.DOWNLOADING) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Нельзя перейти в ожидание пиров из состояния " + state
            );
        }

        activePeer = null;
        state = TransferState.WAITING_FOR_PEERS;
        revision++;
    }

    synchronized void fail(OperationError error) {
        if (state == TransferState.COMPLETED || state == TransferState.FAILED) {
            return;
        }

        activePeer = null;
        lastError = error;
        state = TransferState.FAILED;
        revision++;
    }

    synchronized void rejectAttempt(
        DownloadAttempt attempt,
        OperationError error
    ) {
        if (currentAttempt != attempt || pendingPause != null) {
            return;
        }

        fail(error);
    }

    synchronized TransferSnapshot pause() {
        if (state == TransferState.PAUSED) {
            return snapshot();
        }

        switch (state) {
            case QUEUED, DOWNLOADING, WAITING_FOR_PEERS, SWITCHING_PEER -> {
                activePeer = null;
                state = TransferState.PAUSED;
                revision++;
                return snapshot();
            }
            default -> throw ClientOperationExceptions.createInvalidStateException(
                "Нельзя приостановить загрузку в состоянии " + state
            );
        }
    }

    synchronized boolean queueForResume(DownloadAttempt attempt) {
        if (attempt == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Не указана попытка загрузки"
            );
        }

        if (pendingPause != null) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Приостановка загрузки ещё не завершена"
            );
        }

        if (state == TransferState.QUEUED
            || state == TransferState.DOWNLOADING) {
            return false;
        }

        if (state != TransferState.PAUSED || currentAttempt != null) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Нельзя возобновить загрузку в состоянии " + state
            );
        }

        queueAttempt(attempt);
        return true;
    }

    synchronized boolean tryQueueRetry(DownloadAttempt attempt) {
        if (attempt == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Не указана попытка загрузки"
            );
        }

        if (state != TransferState.WAITING_FOR_PEERS
            || currentAttempt != null
            || pendingPause != null) {
            return false;
        }

        queueAttempt(attempt);
        return true;
    }

    private void queueAttempt(DownloadAttempt attempt) {
        currentAttempt = attempt;
        state = TransferState.QUEUED;
        revision++;
    }

    synchronized void attachAttempt(DownloadAttempt attempt) {
        if (attempt == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Не указана попытка загрузки"
            );
        }

        if (currentAttempt != null) {
            throw ClientOperationExceptions.createInvalidStateException(
                "У загрузки уже есть активная попытка"
            );
        }

        if (state != TransferState.QUEUED) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Нельзя запустить попытку в состоянии " + state
            );
        }

        currentAttempt = attempt;
    }

    void detachAttempt(DownloadAttempt attempt) {
        CompletableFuture<TransferSnapshot> pauseResult;
        TransferSnapshot pausedSnapshot = null;
        RuntimeException pauseFailure = null;

        synchronized (this) {
            if (currentAttempt != attempt) {
                return;
            }

            currentAttempt = null;

            pauseResult = pendingPause;
            pendingPause = null;

            if (pauseResult == null) {
                return;
            }

            try {
                pausedSnapshot = resolvePendingPause();
            } catch (RuntimeException e) {
                pauseFailure = e;
            }
        }

        if (pauseFailure != null) {
            pauseResult.completeExceptionally(pauseFailure);
        } else {
            pauseResult.complete(pausedSnapshot);
        }
    }

    private TransferSnapshot resolvePendingPause() {
        if (state == TransferState.COMPLETED) {
            return snapshot();
        }

        return pause();
    }

    CompletionStage<TransferSnapshot> requestPause() {
        DownloadAttempt attempt;
        CompletableFuture<TransferSnapshot> result;

        synchronized (this) {
            if (pendingPause != null) {
                return pendingPause.minimalCompletionStage();
            }

            if (currentAttempt == null) {
                return CompletableFuture.completedFuture(pause());
            }

            if (state == TransferState.VERIFYING
                || state == TransferState.COMPLETED
                || state == TransferState.FAILED
                || state == TransferState.CANCELLED) {
                throw ClientOperationExceptions.createInvalidStateException(
                    "Нельзя приостановить загрузку в состоянии " + state
                );
            }

            attempt = currentAttempt;
            result = new CompletableFuture<>();
            pendingPause = result;
        }

        attempt.requestStop();

        return result.minimalCompletionStage();
    }

    /**
     * Удаляет временные данные остановленной загрузки
     * и переводит сессию в состояние отмены.
     */
    synchronized TransferSnapshot discard() {
        if (state == TransferState.CANCELLED) {
            return snapshot();
        }

        if (currentAttempt != null || pendingPause != null
                || (state != TransferState.PAUSED
                && state != TransferState.FAILED)) {
            throw ClientOperationExceptions.createInvalidStateException(
                    "Нельзя удалить загрузку в состоянии " + state
            );
        }

        assembler.cancel();

        state = TransferState.CANCELLED;
        activePeer = null;
        lastError = null;
        verifiedBytes = 0;
        revision++;

        return snapshot();
    }

    /**
     * Определяет необходимость автоматического продолжения
     * загрузки после перезапуска клиента.
     */
    synchronized boolean shouldResumeAfterRestart() {
        if (pendingPause != null) {
            return false;
        }

        return switch (state) {
            case QUEUED, DOWNLOADING,
                 WAITING_FOR_PEERS, SWITCHING_PEER -> true;

            default -> false;
        };
    }

    String transferId() {
        return transferId;
    }
}
