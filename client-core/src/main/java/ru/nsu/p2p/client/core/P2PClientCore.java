package ru.nsu.p2p.client.core;

import static ru.nsu.p2p.client.error.ClientOperationExceptions.createInvalidArgumentException;
import static ru.nsu.p2p.client.error.ClientOperationExceptions.createInvalidStateException;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import ru.nsu.p2p.client.download.DownloadManager;
import ru.nsu.p2p.client.download.DownloadRetryScheduler;
import ru.nsu.p2p.client.download.DownloadService;
import ru.nsu.p2p.client.event.ClientEventDispatcher;
import ru.nsu.p2p.client.file.assembler.FileAssemblerFactory;
import ru.nsu.p2p.client.peer.PeerServerControl;
import ru.nsu.p2p.client.peer.http.client.Http3PeerTransfer;
import ru.nsu.p2p.client.peer.http.server.Http3PeerServer;
import ru.nsu.p2p.client.sharing.LocalShareService;
import ru.nsu.p2p.client.sharing.SharedFileProvider;
import ru.nsu.p2p.client.tracker.TrackerGateway;
import ru.nsu.p2p.client.tracker.hearbeat.HeartbeatManager;
import ru.nsu.p2p.client.tracker.http.Http3TrackerGateway;
import ru.nsu.p2p.common.api.CatalogApi;
import ru.nsu.p2p.common.api.ClientEvents;
import ru.nsu.p2p.common.api.ClientLifecycle;
import ru.nsu.p2p.common.api.ShareApi;
import ru.nsu.p2p.common.api.StreamingApi;
import ru.nsu.p2p.common.api.TransferApi;
import ru.nsu.p2p.common.client.ClientSettings;
import ru.nsu.p2p.common.client.ClientStatusSnapshot;
import ru.nsu.p2p.common.client.ConnectionState;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.event.ClientEventListener;
import ru.nsu.p2p.common.event.Subscription;
import ru.nsu.p2p.common.model.CatalogPage;
import ru.nsu.p2p.common.model.CatalogQuery;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerList;
import ru.nsu.p2p.common.stream.ReadableMedia;
import ru.nsu.p2p.common.stream.StreamSnapshot;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.PublishRequest;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.TransferSnapshot;

public final class P2PClientCore implements
    ClientLifecycle,
    CatalogApi,
    TransferApi,
    ShareApi,
    StreamingApi,
    ClientEvents
{

    private final ClientEventDispatcher eventDispatcher;
    private final Function<ClientSettings, TrackerGateway> gatewayFactory;
    private final BiFunction<PeerAddress, SharedFileProvider, PeerServerControl> peerServerFactory;

    private final Object lifecycleLock = new Object();
    private final AtomicInteger statusRevision = new AtomicInteger(0);
    private final AtomicReference<ClientStatusSnapshot> currentStatus = new AtomicReference<>(
        new ClientStatusSnapshot(0, ConnectionState.STOPPED, false, null)
    );

    private LifecycleState lifecycleState = LifecycleState.NEW;
    // Поля попытки запуска заполняются под lifecycleLock. При STOPPING ими владеет cleanup.
    private ClientRun currentRun;

    private static final class ClientRun {
        final CompletableFuture<Void> started = new CompletableFuture<>();
        final CompletableFuture<Void> stopped = new CompletableFuture<>();
        boolean registered;
        TrackerGateway gateway;
        HeartbeatManager heartbeat;
        LocalShareService sharing;
        ExecutorService files;
        PeerServerControl server;
        CompletionStage<OperationError> peerReady = CompletableFuture.completedFuture(null);
        Http3PeerTransfer peerTransfer;
        DownloadService downloads;
        ExecutorService downloadExecutor;
        DownloadRetryScheduler downloadRetryScheduler;
    }

    public P2PClientCore() {
        this(
            new ClientEventDispatcher(),
            settings -> new Http3TrackerGateway(
                settings.trackerAddress(),
                settings.trackerReadTimeOutMs()
            ),
            Http3PeerServer::new
        );
    }

    P2PClientCore(
        ClientEventDispatcher eventDispatcher,
        Function<ClientSettings, TrackerGateway> gatewayFactory,
        BiFunction<PeerAddress, SharedFileProvider, PeerServerControl> peerServerFactory
    ) {
        if (eventDispatcher == null || gatewayFactory == null || peerServerFactory == null) {
            throw createInvalidArgumentException(
                "Переданы null-зависимости в конструктор P2PClientCore"
            );
        }
        this.eventDispatcher = eventDispatcher;
        this.gatewayFactory = gatewayFactory;
        this.peerServerFactory = peerServerFactory;
    }

    // --- ClientLifecycle ---

    private static OperationError extractOperationError(Throwable cause) {
        if (cause instanceof ClientOperationException clientException) {
            return clientException.getError();
        }
        return new OperationError(
            ErrorCode.TRACKER_UNAVAILABLE,
            "Не удалось подключиться к трекеру: " + cause.getMessage(),
            true
        );
    }

    private static void validateSettings(ClientSettings settings) {
        if (settings == null) {
            throw createInvalidArgumentException("ClientSettings не может быть null");
        }
        if (settings.trackerAddress() == null) {
            throw createInvalidArgumentException("trackerAddress не может быть null");
        }
        if (settings.advertisedPeerAddress() == null) {
            throw createInvalidArgumentException("advertisedPeerAddress не может быть null");
        }
        if (settings.peerId() == null || settings.peerId().isBlank()) {
            throw createInvalidArgumentException("peerId не может быть пустым");
        }
        if (settings.trackerReadTimeOutMs() <= 0) {
            throw createInvalidArgumentException("trackerReadTimeOutMs должен быть больше 0");
        }
        if (settings.peerRefreshIntervalSec() <= 0) {
            throw createInvalidArgumentException(
                "peerRefreshIntervalSec должен быть положительным"
            );
        }
    }

    private static RuntimeException attemptCleanup(
        RuntimeException firstFailure,
        Runnable cleanup
    ) {
        try {
            cleanup.run();
        } catch (RuntimeException cleanupFailure) {
            if (firstFailure == null) {
                return cleanupFailure;
            }
            if (cleanupFailure != firstFailure) {
                firstFailure.addSuppressed(cleanupFailure);
            }
        }
        return firstFailure;
    }

    private static OperationError peerStartError(Throwable failure) {
        if (failure == null) {
            return null;
        }

        Throwable cause = failure instanceof CompletionException && failure.getCause() != null
            ? failure.getCause()
            : failure;

        if (cause instanceof ClientOperationException clientFailure) {
            return clientFailure.getError();
        }

        return new OperationError(
            ErrorCode.IO_ERROR,
            "Не удалось запустить пир-сервер: " + cause.getMessage(),
            false
        );
    }

    @Override
    public CompletionStage<Void> start(ClientSettings settings) {
        validateSettings(settings);
        ClientRun run = new ClientRun();
        CompletionStage<OperationError> ready;

        synchronized (lifecycleLock) {
            if (currentRun != null) {
                throw createInvalidStateException("Клиент запускается, работает или останавливается");
            }
            currentRun = run;
            lifecycleState = LifecycleState.STARTING;
            try {
                run.gateway = gatewayFactory.apply(settings);
                run.files = Executors.newSingleThreadExecutor();
                run.peerTransfer = new Http3PeerTransfer(settings.chunkTimeoutMs());
                run.downloadExecutor = Executors.newVirtualThreadPerTaskExecutor();

                var downloadManager = new DownloadManager(
                    run.gateway,
                    new FileAssemblerFactory(settings.cacheDirectory()),
                    run.files,
                    run.peerTransfer,
                    run.downloadExecutor
                );

                run.downloads = downloadManager;

                run.started.thenRun(() -> {
                    Path downloads = settings.cacheDirectory().resolveSibling("downloads");
                    downloadManager.restoreDownloads(
                            downloads,
                            settings.autoResumeDownloads()
                    ).exceptionally(error -> {
                        System.getLogger(P2PClientCore.class.getName()).log(
                                System.Logger.Level.WARNING, "Ошибка чтения сохранённых загрузок", error);
                        return null;
                    });
                });

                run.downloadRetryScheduler = new DownloadRetryScheduler(
                    downloadManager::retryWaitingDownloads
                );
                run.sharing = LocalShareService.create(
                    settings.sharedDirectory(),
                    run.files,
                    (manifest, title, description) ->
                        run.gateway.publish(settings.peerId(), manifest, title, description)
                );
                run.server = peerServerFactory.apply(settings.advertisedPeerAddress(), run.sharing.fileProvider());
                run.peerReady = startPeer(run.server);
                ready = run.peerReady;
            } catch (RuntimeException failure) {
                ready = CompletableFuture.failedFuture(failure);
            }
            updateStatus(ConnectionState.CONNECTING, false, null);
        }

        ready.thenCompose(peerError -> register(run, settings, peerError))
            .whenComplete((ignored, failure) -> {
                if (failure != null) {
                    rollback(run, failure);
                }
            });
        return run.started.minimalCompletionStage();
    }

    private static CompletionStage<OperationError> startPeer(PeerServerControl server) {
        try {
            return server.start().handle((ignored, failure) -> peerStartError(failure));
        } catch (RuntimeException failure) {
            return CompletableFuture.completedFuture(peerStartError(failure));
        }
    }

    private CompletionStage<Void> register(ClientRun run, ClientSettings settings, OperationError peerError) {
        CompletionStage<Duration> registration;
        synchronized (lifecycleLock) {
            requireStarting(run);
            registration = run.gateway.register(settings.peerId(), settings.advertisedPeerAddress());
        }
        return registration.thenAccept(interval -> {
            synchronized (lifecycleLock) {
                requireStarting(run);

                run.registered = true;

                run.heartbeat = new HeartbeatManager(
                    settings.peerId(),
                    run.gateway,
                    peerError == null
                        ? run.sharing::getActiveFileIds
                        : Collections::emptyList
                );

                run.heartbeat.start(
                        interval,
                        settings,
                        error -> onHeartbeat(run, peerError, error)
                );

                run.downloadRetryScheduler.start(
                    Duration.ofSeconds(settings.peerRefreshIntervalSec())
                );

                lifecycleState = LifecycleState.RUNNING;

                updateStatus(
                    ConnectionState.ONLINE,
                    peerError == null,
                    peerError
                );
            }

            run.started.complete(null);
        });
    }

    /**
     * Обрабатывает результат проверки подключения к трекеру.
     * Уведомляет подписчиков только при изменении состояния.
     */
    private void onHeartbeat(
            ClientRun run,
            OperationError peerError,
            Throwable error
    ) {
        synchronized (lifecycleLock) {
            if (currentRun != run
                    || lifecycleState != LifecycleState.RUNNING) {
                return;
            }

            ConnectionState state = error == null
                    ? ConnectionState.ONLINE
                    : ConnectionState.OFFLINE;

            if (currentStatus.get().trackerConnectionState() == state) {
                return;
            }

            updateStatus(
                    state,
                    peerError == null,
                    error == null
                            ? peerError
                            : extractOperationError(unwrap(error))
            );

            if (state == ConnectionState.ONLINE && peerError == null) {
                run.sharing.republishActiveShares()
                        .exceptionally(failure -> {
                            System.getLogger(getClass().getName()).log(
                                    System.Logger.Level.WARNING,
                                    "Ошибка повторной публикации",
                                    failure
                            );
                            return null;
                        });
            }
        }
    }

    private void requireStarting(ClientRun run) {
        if (currentRun != run || lifecycleState != LifecycleState.STARTING) {
            throw canceledStart();
        }
    }

    private static ClientOperationException canceledStart() {
        return new ClientOperationException(new OperationError(ErrorCode.CANCELED,
            "Запуск клиента был прерван вызовом shutdown()", false));
    }

    private void rollback(ClientRun run, Throwable failure) {
        Throwable cause = unwrap(failure);
        OperationError error = extractOperationError(cause);
        RuntimeException startFailure = cause instanceof ClientOperationException clientFailure
            ? clientFailure : new ClientOperationException(error, cause);
        synchronized (lifecycleLock) {
            if (currentRun != run || lifecycleState != LifecycleState.STARTING) {
                return; // shutdown() уже принял ответственность за эту попытку.
            }
            lifecycleState = LifecycleState.STOPPING;
            updateStatus(ConnectionState.OFFLINE, false, error);
        }
        closeRun(run, startFailure);
    }

    @Override
    public CompletionStage<ClientStatusSnapshot> getStatus() {
        return CompletableFuture.completedFuture(currentStatus.get());
    }

    @Override
    public CompletionStage<Void> shutdown() {
        ClientRun run;
        synchronized (lifecycleLock) {
            run = currentRun;
            if (run == null) {
                lifecycleState = LifecycleState.STOPPED;
                if (currentStatus.get().trackerConnectionState() != ConnectionState.STOPPED) {
                    updateStatus(ConnectionState.STOPPED, false, null);
                }
                return CompletableFuture.completedFuture(null);
            }
            if (lifecycleState == LifecycleState.STOPPING) {
                return run.stopped.minimalCompletionStage();
            }
            lifecycleState = LifecycleState.STOPPING;
            updateStatus(ConnectionState.STOPPED, false, null);
        }
        closeRun(run, null);
        return run.stopped.minimalCompletionStage();
    }

    private void closeRun(ClientRun run, RuntimeException startFailure) {
        RuntimeException failure = startFailure;
        if (run.downloads != null) {
            failure = attemptCleanup(
                failure,
                run.downloads::stopAcceptingDownloads
            );
        }
        if (run.downloadRetryScheduler != null) {
            failure = attemptCleanup(
                failure,
                run.downloadRetryScheduler::stop
            );
        }
        if (run.heartbeat != null) {
            failure = attemptCleanup(
                failure,
                run.heartbeat::stop
            );
        }
        if (run.downloadExecutor != null) {
            failure = attemptCleanup(failure, run.downloadExecutor::shutdownNow);
        }
        if (run.peerTransfer != null) {
            failure = attemptCleanup(failure, run.peerTransfer::close);
        }
        if (run.gateway != null) {
            failure = attemptCleanup(failure, run.gateway::close);
        }
        if (run.files != null) {
            failure = attemptCleanup(failure, run.files::shutdown);
        }
        RuntimeException firstFailure = failure;
        // Позднее открытие порта должно завершиться до единственного вызова stop().
        run.peerReady.thenCompose(ignored -> finishCleanupWithPeerServer(run.server, firstFailure))
            .handleAsync((ignored, previousFailure) -> {
                Throwable primary = previousFailure == null ? null : unwrap(previousFailure);

                try {
                    finishDownloadCleanup(run);
                } catch (RuntimeException downloadFailure) {
                    if (primary == null) {
                        throw downloadFailure;
                    }
                    if (primary != downloadFailure) {
                        primary.addSuppressed(downloadFailure);
                    }
                }

                if (primary != null) {
                    throw new CompletionException(primary);
                }
                return (Void) null;
            }, task -> Thread.ofVirtual().name("p2p-client-cleanup").start(task))
            .whenComplete((ignored, cleanupFailure) -> {
                synchronized (lifecycleLock) {
                    currentRun = null;
                    lifecycleState = LifecycleState.STOPPED;
                }
                if (cleanupFailure == null) {
                    run.stopped.complete(null);
                } else {
                    run.stopped.completeExceptionally(unwrap(cleanupFailure));
                }
                if (!run.registered) {
                    run.started.completeExceptionally(startFailure == null ? canceledStart() : startFailure);
                }
            });
    }

    private static void finishDownloadCleanup(ClientRun run) {
        RuntimeException failure = null;

        if (run.downloadRetryScheduler != null) {
            failure = attemptCleanup(
                failure,
                run.downloadRetryScheduler::close
            );
        }

        if (run.files != null) {
            failure = attemptCleanup(
                failure,
                run.files::close
            );
        }

        if (run.downloadExecutor != null) {
            failure = attemptCleanup(
                failure,
                run.downloadExecutor::close
            );
        }

        if (run.downloads != null) {
            failure = attemptCleanup(
                failure,
                run.downloads::closeSessions
            );
        }

        if (failure != null) {
            throw failure;
        }
    }

    private static Throwable unwrap(Throwable failure) {
        return failure instanceof CompletionException && failure.getCause() != null
            ? failure.getCause() : failure;
    }

    private static CompletionStage<Void> finishCleanupWithPeerServer(
        PeerServerControl server,
        RuntimeException previousFailure
    ) {
        CompletionStage<Void> stopped;

        try {
            stopped = server == null
                ? CompletableFuture.completedFuture(null)
                : server.stop();
        } catch (RuntimeException stopFailure) {
            stopped = CompletableFuture.failedFuture(stopFailure);
        }

        return stopped.<Void>handle((ignored, stopFailure) -> {
            Throwable cause = stopFailure;
            if (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }

            if (previousFailure != null) {
                if (cause != null && cause != previousFailure) {
                    previousFailure.addSuppressed(cause);
                }
                throw previousFailure;
            }

            if (cause != null) {
                throw new CompletionException(cause);
            }

            return null;
        });
    }

    @Override
    public CompletionStage<CatalogPage> search(CatalogQuery query) {
        return requireRunningGateway().search(query);
    }

    @Override
    public CompletionStage<FileManifest> getManifest(String fileId) {
        return requireRunningGateway().getManifest(fileId);
    }

    @Override
    public CompletionStage<PeerList> getPeers(String fileId) {
        return requireRunningGateway().getPeers(fileId);
    }

    @Override
    public Subscription subscribe(ClientEventListener listener) {
        return eventDispatcher.subscribe(listener);
    }

    @Override
    public CompletionStage<ShareSnapshot> publish(PublishRequest request) {
        synchronized (lifecycleLock) {
            if (lifecycleState != LifecycleState.RUNNING) {
                return CompletableFuture.failedFuture(
                    createInvalidStateException("Ядро не запущено")
                );
            }

            return currentRun.sharing.publish(request);
        }
    }

    @Override
    public CompletionStage<ShareSnapshot> shareDownloaded(String transferId) {
        throw new UnsupportedOperationException("ShareApi.shareDownloaded ещё не реализован");
    }

    @Override
    public CompletionStage<ShareSnapshot> stopShare(String shareId) {
        synchronized (lifecycleLock) {
            if (lifecycleState != LifecycleState.RUNNING) {
                return CompletableFuture.failedFuture(
                    createInvalidStateException("Ядро не запущено")
                );
            }
            return currentRun.sharing.stopShare(shareId);
        }
    }

    @Override
    public CompletionStage<ShareSnapshot> resumeShare(String shareId) {
        synchronized (lifecycleLock) {
            if (lifecycleState != LifecycleState.RUNNING) {
                return CompletableFuture.failedFuture(
                    createInvalidStateException("Ядро не запущено")
                );
            }
            return currentRun.sharing.resumeShare(shareId);
        }
    }

    @Override
    public CompletionStage<List<ShareSnapshot>> listShares() {
        synchronized (lifecycleLock) {
            if (lifecycleState != LifecycleState.RUNNING) {
                return CompletableFuture.failedFuture(
                    createInvalidStateException("Ядро не запущено")
                );
            }
            return currentRun.sharing.listShares();
        }
    }

    @Override
    public CompletionStage<List<ShareSnapshot>> refreshShares() {
        synchronized (lifecycleLock) {
            if (lifecycleState != LifecycleState.RUNNING) {
                return CompletableFuture.failedFuture(
                    createInvalidStateException("Ядро не запущено")
                );
            }
            return currentRun.sharing.refreshShares();
        }
    }

    @Override
    public CompletionStage<ReadableMedia> open(String transferId) {
        throw new UnsupportedOperationException("StreamingApi.open ещё не реализован");
    }

    @Override
    public CompletionStage<StreamSnapshot> getStatus(String transferId) {
        throw new UnsupportedOperationException("StreamingApi.getStatus ещё не реализован");
    }

    @Override
    public CompletionStage<TransferSnapshot> start(DownloadRequest request) {
        return withDownloads(downloads -> downloads.start(request));
    }

    @Override
    public CompletionStage<TransferSnapshot> pause(String transferId) {
        return withDownloads(downloads -> downloads.pause(transferId));
    }

    @Override
    public CompletionStage<TransferSnapshot> resume(String transferId) {
        return withDownloads(downloads -> downloads.resume(transferId));
    }

    @Override
    public CompletionStage<TransferSnapshot> cancel(String transferId) {
        return withDownloads(
                downloads -> downloads.cancel(transferId)
        );
    }

    @Override
    public CompletionStage<Void> removeFromList(String transferId) {
        return withDownloads(
                downloads -> downloads.removeFromList(transferId)
        );
    }

    @Override
    public CompletionStage<TransferSnapshot> get(String transferId) {
        return withDownloads(downloads -> downloads.get(transferId));
    }

    @Override
    public CompletionStage<List<TransferSnapshot>> list() {
        return withDownloads(DownloadService::list);
    }

    @Override
    public CompletionStage<String> saveCopy(String transferId, Path targetPath) {
        throw new UnsupportedOperationException("TransferApi.saveCopy ещё не реализован");
    }

    private TrackerGateway requireRunningGateway() {
        synchronized (lifecycleLock) {
            if (lifecycleState != LifecycleState.RUNNING) {
                throw createInvalidStateException("Клиент не подключен к трекеру");
            }
            return currentRun.gateway;
        }
    }

    private void updateStatus(
        ConnectionState connectionState,
        boolean peerServerRunning,
        OperationError lastError
    ) {
        ClientStatusSnapshot snapshot = new ClientStatusSnapshot(
            statusRevision.incrementAndGet(),
            connectionState,
            peerServerRunning,
            lastError
        );
        currentStatus.set(snapshot);
        eventDispatcher.publishClientStatusUpdated(snapshot);
    }

    private <T> CompletionStage<T> withDownloads(
        Function<DownloadService, CompletionStage<T>> operation
    ) {
        synchronized (lifecycleLock) {
            if (lifecycleState != LifecycleState.RUNNING) {
                return CompletableFuture.failedFuture(
                    createInvalidStateException("Ядро не запущено")
                );
            }
            return operation.apply(currentRun.downloads);
        }
    }

    private enum LifecycleState {
        NEW,
        STARTING,
        RUNNING,
        STOPPING,
        STOPPED
    }
}
