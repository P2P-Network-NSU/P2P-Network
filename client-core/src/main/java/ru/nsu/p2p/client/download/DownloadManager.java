package ru.nsu.p2p.client.download;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.file.ChunkAssemblerFactory;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.client.tracker.TrackerGateway;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.common.transfer.TransferState;

/**
 * Управляет сессиями загрузок и организует выполнение
 * попыток скачивания.
 *
 * <p>Получает манифесты и списки источников через трекер,
 * создаёт сессии и передаёт задачи скачивания исполнителю.
 *
 * <p>Поддерживает пользовательскую приостановку, возобновление
 * и повторный запуск загрузок, ожидающих доступных источников.
 *
 * <p>При завершении работы ядра прекращает приём новых загрузок
 * и попыток. Освобождение переданных исполнителей и сетевых
 * зависимостей выполняется владельцем менеджера.
 */
public final class DownloadManager implements DownloadService {

    private final Object preparationLock = new Object();
    private final Set<CompletableFuture<FileManifest>> pendingManifests = new HashSet<>();
    private boolean stopping;
    private final TrackerGateway tracker;
    private final ChunkAssemblerFactory assemblerFactory;
    private final Executor fileExecutor;
    private final SequentialDownloader downloader;
    private final Executor downloadExecutor;
    private final ConcurrentMap<String, DownloadSession> sessions =
        new ConcurrentHashMap<>();

    public DownloadManager(
        TrackerGateway tracker,
        ChunkAssemblerFactory assemblerFactory,
        Executor fileExecutor,
        PeerTransfer peerTransfer,
        Executor downloadExecutor
    ) {
        if (tracker == null
            || assemblerFactory == null
            || fileExecutor == null
            || peerTransfer == null
            || downloadExecutor == null
        ) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Не заданы зависимости менеджера загрузок"
            );
        }

        this.tracker = tracker;
        this.assemblerFactory = assemblerFactory;
        this.fileExecutor = fileExecutor;
        this.downloader = new SequentialDownloader(peerTransfer);
        this.downloadExecutor = downloadExecutor;
    }

    @Override
    public CompletionStage<TransferSnapshot> start(DownloadRequest request) {
        if (request == null || request.fileId() == null || request.fileId().isBlank()) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Не указан идентификатор скачиваемого файла"
                )
            );
        }
        if (request.targetPath() == null || request.targetPath().isBlank()) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Не указан каталог сохранения"
                )
            );
        }

        Path destination;
        try {
            destination = Path.of(request.targetPath());
        } catch (InvalidPathException e) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Некорректный путь к каталогу сохранения"
                )
            );
        }

        return requestManifest(request.fileId())
            .thenApplyAsync(manifest -> {
                for (DownloadSession saved : sessions.values()) {
                    if (saved.fileId().equals(request.fileId())) {
                        var snapshot = saved.snapshot();
                        if (snapshot.state() == TransferState.PAUSED) {
                            return snapshot;
                        }
                    }
                }
                DownloadSession session = prepareSession(
                        request.fileId(), manifest, destination, assemblerFactory
                );
                DownloadAttempt attempt = createAttempt(session);
                session.attachAttempt(attempt);

                TransferSnapshot queued = session.snapshot();

                register(session);
                executeAttempt(session, attempt);

                return queued;
            }, fileExecutor);
    }

    /**
     * Восстанавливает все незавершённые загрузки на паузе.
     */
    public CompletionStage<Void> restorePausedDownloads(Path directory) {
        return restoreDownloads(directory, false);
    }

    /**
     * Восстанавливает сохранённые загрузки с учётом
     * пользовательских настроек.
     */
    public CompletionStage<Void> restoreDownloads(
            Path directory,
            boolean autoResume
    ) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var ids = assemblerFactory.savedFileIds();
                var active = takeActiveIds();

                return ids.stream()
                        .map(id -> restoreOne(
                                id,
                                directory,
                                autoResume && active.contains(id)
                        ).toCompletableFuture())
                        .toArray(CompletableFuture<?>[]::new);

            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, fileExecutor).thenCompose(CompletableFuture::allOf);
    }

    /**
     * Загружает список ранее активных передач.
     */
    private Set<String> takeActiveIds() {
        try {
            return assemblerFactory.takeActiveFileIds();
        } catch (IOException e) {
            System.getLogger(DownloadManager.class.getName()).log(
                    System.Logger.Level.WARNING,
                    "Не удалось прочитать список активных загрузок",
                    e
            );

            return Set.of();
        }
    }

    /**
     * Восстанавливает отдельную загрузку и при необходимости
     * запускает получение недостающих чанков.
     */
    private CompletionStage<Void> restoreOne(
            String id,
            Path directory,
            boolean resume
    ) {
        return requestManifest(id).thenAcceptAsync(manifest -> {
            if (isStopping() || sessions.values().stream()
                    .anyMatch(s -> s.fileId().equals(id))) {
                return;
            }

            DownloadSession session = prepareSession(
                    id,
                    manifest,
                    directory,
                    assemblerFactory::resume
            );

            DownloadAttempt attempt = resume
                    ? createAttempt(session)
                    : null;

            try {
                if (attempt == null) {
                    session.pause();
                } else {
                    session.attachAttempt(attempt);
                }

                synchronized (preparationLock) {
                    if (stopping) {
                        throw startCanceled();
                    }

                    register(session);
                }
            } catch (RuntimeException e) {
                session.close();
                throw e;
            }

            if (attempt != null) {
                executeAttempt(session, attempt);
            }

        }, fileExecutor).exceptionally(error -> {
            if (!isStopping()) {
                System.getLogger(DownloadManager.class.getName()).log(
                        System.Logger.Level.WARNING,
                        "Не удалось восстановить " + id,
                        error
                );
            }

            return null;
        });
    }

    private void runDownload(
        DownloadSession session,
        String fileId,
        DownloadAttempt attempt
    ) {
        try {
            var sources = attempt.awaitNetwork(
                () -> tracker.getPeers(fileId),
                "Ожидание списка пиров прервано"
            );

            downloader.download(
                session,
                sources.peers(),
                fileId,
                attempt
            );
        } catch (CompletionException e) {
            recordFailure(
                session,
                e.getCause() == null ? e : e.getCause()
            );
        } catch (ClientOperationException e) {
            if (attempt.isStopRequested()
                && e.getError().code() == ErrorCode.CANCELED) {
                return;
            }

            recordFailure(session, e);
        } catch (RuntimeException e) {
            recordFailure(session, e);
        }
    }

    /**
     * Обрабатывает ошибку очередной попытки скачивания.
     * При временной недоступности трекера сохраняет прогресс
     * и переводит загрузку в ожидание повторного поиска источников.
     */
    private void recordFailure(DownloadSession session, Throwable cause) {
        TransferState state = session.snapshot().state();

        if (state == TransferState.WAITING_FOR_PEERS) {
            return;
        }

        if (cause instanceof ClientOperationException failure) {
            OperationError error = failure.getError();

            if (state == TransferState.QUEUED
                    && error.code() == ErrorCode.TRACKER_UNAVAILABLE
                    && error.retryable()) {
                session.waitingForPeers();
                return;
            }

            session.fail(error);
        } else {
            session.fail(new OperationError(
                    ErrorCode.INVALID_STATE,
                    "Непредвиденная ошибка загрузки: " + cause,
                    false
            ));
        }
    }

    private DownloadSession prepareSession(
            String requestedFileId,
            FileManifest manifest,
            Path destination,
            ChunkAssemblerFactory opener
    ) {
        if (manifest == null || !requestedFileId.equals(manifest.fileId())) {
            throw new ClientOperationException(new OperationError(
                ErrorCode.INCOMPATIBLE_MANIFEST,
                "Манифест не соответствует запрошенному файлу",
                false
            ));
        }

        String transferId = UUID.randomUUID().toString();
        try {
            ChunkAssembler assembler = opener.create(manifest, destination);
            return new DownloadSession(transferId, manifest, assembler);
        } catch (IOException e) {
            throw new ClientOperationException(new OperationError(
                ErrorCode.IO_ERROR,
                "Не удалось создать сборщик для файла " + requestedFileId,
                false
            ), e);
        }
    }

    @Override
    public void stopAcceptingDownloads() {
        List<CompletableFuture<FileManifest>> pending;

        synchronized (preparationLock) {
            if (stopping) {
                return;
            }

            stopping = true;
            pending = List.copyOf(pendingManifests);
            pendingManifests.clear();
        }

        for (var manifest : pending) {
            manifest.completeExceptionally(startCanceled());
        }

        if (!sessions.isEmpty()) {
            Set<String> active = new HashSet<>();

            for (DownloadSession session : sessions.values()) {
                if (session.shouldResumeAfterRestart()) {
                    active.add(session.fileId());
                }
            }

            try {
                assemblerFactory.saveActiveFileIds(active);
            } catch (IOException e) {
                System.getLogger(DownloadManager.class.getName()).log(
                        System.Logger.Level.WARNING,
                        "Не удалось сохранить список активных загрузок",
                        e
                );
            }
        }
    }

    @Override
    public CompletionStage<TransferSnapshot> pause(String transferId) {
        try {
            return requireSession(transferId).requestPause();
        } catch (ClientOperationException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public CompletionStage<TransferSnapshot> resume(String transferId) {
        try {
            DownloadSession session = requireSession(transferId);
            DownloadAttempt attempt = createAttempt(session);

            boolean queued;

            synchronized (preparationLock) {
                if (stopping) {
                    throw startCanceled();
                }

                queued = session.queueForResume(attempt);
            }

            TransferSnapshot snapshot = session.snapshot();

            if (queued) {
                executeAttempt(session, attempt);
            }

            return CompletableFuture.completedFuture(snapshot);

        } catch (ClientOperationException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public CompletionStage<TransferSnapshot> cancel(String transferId) {
        return CompletableFuture.completedFuture(transferId)
                .thenComposeAsync(id -> {
                    DownloadSession session = requireSession(id);

                    return switch (session.snapshot().state()) {
                        case PAUSED, FAILED, CANCELLED ->
                                CompletableFuture.completedFuture(
                                        session.discard()
                                );

                        case COMPLETED, VERIFYING ->
                                CompletableFuture.failedFuture(
                                        ClientOperationExceptions
                                                .createInvalidStateException(
                                                        "Файл уже загружен или проходит проверку"
                                                )
                                );

                        default -> session.requestPause()
                                .thenApplyAsync(
                                        ignored -> session.discard(),
                                        fileExecutor
                                );
                    };
                }, fileExecutor);
    }

    @Override
    public CompletionStage<Void> removeFromList(String transferId) {
        return CompletableFuture.runAsync(() -> {
            DownloadSession session = requireSession(transferId);
            TransferState state = session.snapshot().state();

            if (state != TransferState.COMPLETED
                    && state != TransferState.CANCELLED) {
                throw ClientOperationExceptions.createInvalidStateException(
                        "Сначала отмените загрузку"
                );
            }

            session.close();
            sessions.remove(transferId, session);
        }, fileExecutor);
    }

    @Override
    public CompletionStage<TransferSnapshot> get(String transferId) {
        try {
            return CompletableFuture.completedFuture(
                requireSession(transferId).snapshot()
            );
        } catch (ClientOperationException e) {
            return CompletableFuture.failedFuture(e);
        }
    }


    @Override
    public CompletionStage<List<TransferSnapshot>> list() {
        return CompletableFuture.supplyAsync(
                () -> sessions.values().stream()
                        .map(DownloadSession::snapshot)
                        .toList(),
                fileExecutor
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

    @Override
    public void closeSessions() {
        RuntimeException firstFailure = null;

        for (DownloadSession session : sessions.values()) {
            try {
                session.close();
            } catch (RuntimeException failure) {
                if (firstFailure == null) {
                    firstFailure = failure;
                } else if (failure != firstFailure) {
                    firstFailure.addSuppressed(failure);
                }
            }
        }

        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    public void retryWaitingDownloads() {
        for (DownloadSession session : sessions.values()) {
            if (session.snapshot().state()
                == TransferState.WAITING_FOR_PEERS) {
                retryWaitingDownload(session);
            }
        }
    }

    private void retryWaitingDownload(DownloadSession session) {
        DownloadAttempt attempt = createAttempt(session);

        synchronized (preparationLock) {
            if (stopping || !session.tryQueueRetry(attempt)) {
                return;
            }
        }

        try {
            executeAttempt(session, attempt);
        } catch (ClientOperationException e) {
            if (e.getError().code() != ErrorCode.CANCELED || !isStopping()) {
                throw e;
            }
        }
    }

    void register(DownloadSession session) {
        var previous = sessions.putIfAbsent(session.transferId(), session);
        if (previous != null) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Загрузка уже зарегистрирована: " + session.transferId()
            );
        }
    }

    private CompletionStage<FileManifest> requestManifest(String fileId) {
        var pending = new CompletableFuture<FileManifest>();

        synchronized (preparationLock) {
            if (stopping) {
                return CompletableFuture.failedFuture(startCanceled());
            }
            pendingManifests.add(pending);
        }

        pending.whenComplete((manifest, failure) -> {
            synchronized (preparationLock) {
                pendingManifests.remove(pending);
            }
        });

        try {
            tracker.getManifest(fileId).whenComplete((manifest, failure) -> {
                if (failure != null) {
                    pending.completeExceptionally(failure);
                } else {
                    pending.complete(manifest);
                }
            });
        } catch (RuntimeException failure) {
            pending.completeExceptionally(failure);
        }

        return pending;
    }

    private DownloadAttempt createAttempt(DownloadSession session) {
        DownloadAttempt attempt = new DownloadAttempt(
            current -> runDownload(
                session,
                session.fileId(),
                current
            )
        );

        attempt.finished().whenComplete((ignored, failure) ->
            session.detachAttempt(attempt)
        );

        return attempt;
    }

    private void executeAttempt(
        DownloadSession session,
        DownloadAttempt attempt
    ) {
        try {
            downloadExecutor.execute(attempt);
        } catch (RejectedExecutionException e) {
            handleRejectedAttempt(session, attempt, e);
        }
    }

    private void handleRejectedAttempt(
        DownloadSession session,
        DownloadAttempt attempt,
        RejectedExecutionException cause
    ) {
        if (isStopping()) {
            attempt.requestStop();
            throw startCanceled();
        }

        var failure = new OperationError(
            ErrorCode.INVALID_STATE,
            "Исполнитель загрузок отклонил задачу",
            false
        );

        session.rejectAttempt(attempt, failure);
        attempt.requestStop();

        throw new ClientOperationException(failure, cause);
    }

    private boolean isStopping() {
        synchronized (preparationLock) {
            return stopping;
        }
    }

    private DownloadSession requireSession(String transferId) {
        if (transferId == null || transferId.isBlank()) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Не указан идентификатор загрузки"
            );
        }

        DownloadSession session = sessions.get(transferId);

        if (session == null) {
            throw new ClientOperationException(
                new OperationError(
                    ErrorCode.NOT_FOUND,
                    "Загрузка не найдена: " + transferId,
                    false
                )
            );
        }

        return session;
    }

    private static ClientOperationException startCanceled() {
        return new ClientOperationException(
            new OperationError(
                ErrorCode.CANCELED,
                "Подготовка загрузки прервана остановкой клиента",
                false
            )
        );
    }
}
