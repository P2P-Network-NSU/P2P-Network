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
import ru.nsu.p2p.client.event.ClientEventDispatcher;
import ru.nsu.p2p.client.peer.PeerServerControl;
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

public class P2PClientCore implements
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
    private volatile TrackerGateway trackerGateway;
    private volatile HeartbeatManager heartbeatManager;
    private LocalShareService shareService;
    private ExecutorService fileExecutor;
    private PeerServerControl peerServer;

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

    private static CompletionStage<Void> stopAfterCanceledStart(PeerServerControl server) {
        var canceled = new ClientOperationException(new OperationError(
            ErrorCode.CANCELED,
            "Запуск клиента был прерван",
            false
        ));

        return server.stop().<Void>handle((ignored, stopFailure) -> {
            if (stopFailure != null) {
                canceled.addSuppressed(stopFailure);
            }
            throw canceled;
        });
    }

    @Override
    public CompletionStage<Void> start(ClientSettings settings) {
        validateSettings(settings);

        final TrackerGateway gateway;
        final PeerServerControl server;

        synchronized (lifecycleLock) {
            if (lifecycleState == LifecycleState.STARTING
                || lifecycleState == LifecycleState.RUNNING) {
                throw createInvalidStateException("Клиент уже запущен или подключается к трекеру");
            }

            prepareLocalServices(settings);
            server = this.peerServer;
            gateway = gatewayFactory.apply(settings);
            this.trackerGateway = gateway;
            this.lifecycleState = LifecycleState.STARTING;
            updateStatus(ConnectionState.CONNECTING, false, null);
        }

        return server.start()
            .handle((ignored, failure) -> peerStartError(failure))
            .thenCompose(peerError -> {
                    CompletionStage<Duration> registration;

                    synchronized (lifecycleLock) {
                        if (lifecycleState != LifecycleState.STARTING
                            || this.peerServer != server
                            || this.trackerGateway != gateway) {
                            return stopAfterCanceledStart(server);
                        }

                        registration = gateway.register(
                            settings.peerId(),
                            settings.advertisedPeerAddress()
                        );
                    }

                    return registration.<Void>handle((heartbeatInterval, failure) -> {
                        if (failure != null) {
                            handleStartFailure(gateway, failure);
                        }

                        completeRegistration(gateway, settings, heartbeatInterval, peerError);
                        return null;
                    });
                });
    }

    private void prepareLocalServices(ClientSettings settings) {
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try {
            LocalShareService sharing =
                LocalShareService.create(settings.sharedDirectory(), executor);

            PeerServerControl server = peerServerFactory.apply(
                settings.advertisedPeerAddress(),
                sharing.fileProvider()
            );

            this.fileExecutor = executor;
            this.shareService = sharing;
            this.peerServer = server;
        } catch (RuntimeException failure) {
            attemptCleanup(failure, executor::shutdown);
            throw failure;
        }
    }


    // --- CatalogApi ---

    @Override
    public CompletionStage<ClientStatusSnapshot> getStatus() {
        return CompletableFuture.completedFuture(currentStatus.get());
    }

    @Override
    public CompletionStage<Void> shutdown() {
        HeartbeatManager hbToStop;
        TrackerGateway gatewayToClose;
        ExecutorService fileExecutorToStop;
        PeerServerControl serverToStop;

        synchronized (lifecycleLock) {
            if (lifecycleState == LifecycleState.STOPPED) {
                return CompletableFuture.completedFuture(null);
            }

            lifecycleState = LifecycleState.STOPPED;
            hbToStop = this.heartbeatManager;
            this.heartbeatManager = null;
            gatewayToClose = this.trackerGateway;
            this.trackerGateway = null;
            fileExecutorToStop = this.fileExecutor;
            serverToStop = this.peerServer;
            this.fileExecutor = null;
            this.shareService = null;
            this.peerServer = null;
            updateStatus(ConnectionState.STOPPED, false, null);
        }

        RuntimeException failure = null;

        if (hbToStop != null) {
            failure = attemptCleanup(failure, hbToStop::stop);
        }
        if (gatewayToClose != null) {
            failure = attemptCleanup(failure, gatewayToClose::close);
        }
        if (fileExecutorToStop != null) {
            failure = attemptCleanup(failure, fileExecutorToStop::shutdown);
        }

        return finishCleanupWithPeerServer(serverToStop, failure);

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

    // --- ClientEvents ---

    @Override
    public CompletionStage<FileManifest> getManifest(String fileId) {
        return requireRunningGateway().getManifest(fileId);
    }

    // --- Не реализованные пока API ---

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
        throw new UnsupportedOperationException("ShareApi.publish ещё не реализован");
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
            return shareService.stopShare(shareId);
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
            return shareService.resumeShare(shareId);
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
            return shareService.listShares();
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
            return shareService.refreshShares();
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
        throw new UnsupportedOperationException("TransferApi.start ещё не реализован");
    }

    @Override
    public CompletionStage<TransferSnapshot> pause(String transferId) {
        throw new UnsupportedOperationException("TransferApi.pause ещё не реализован");
    }

    @Override
    public CompletionStage<TransferSnapshot> resume(String transferId) {
        throw new UnsupportedOperationException("TransferApi.resume ещё не реализован");
    }

    @Override
    public CompletionStage<TransferSnapshot> cancel(String transferId) {
        throw new UnsupportedOperationException("TransferApi.cancel ещё не реализован");
    }

    @Override
    public CompletionStage<TransferSnapshot> get(String transferId) {
        throw new UnsupportedOperationException("TransferApi.get ещё не реализован");
    }

    // --- Внутренняя логика жизненного цикла ---

    @Override
    public CompletionStage<List<TransferSnapshot>> list() {
        throw new UnsupportedOperationException("TransferApi.list ещё не реализован");
    }

    @Override
    public CompletionStage<String> saveCopy(String transferId, Path targetPath) {
        throw new UnsupportedOperationException("TransferApi.saveCopy ещё не реализован");
    }

    private void completeRegistration(
        TrackerGateway gateway,
        ClientSettings settings,
        Duration heartbeatInterval,
        OperationError peerError
    ) {
        synchronized (lifecycleLock) {
            if (lifecycleState != LifecycleState.STARTING || this.trackerGateway != gateway) {
                gateway.close();
                throw new ClientOperationException(new OperationError(
                    ErrorCode.CANCELED,
                    "Запуск клиента был прерван вызовом shutdown()",
                    false
                ));
            }

            // Пока ShareService не подключен, отправляем пустой список раздаваемых файлов
            HeartbeatManager manager = new HeartbeatManager(
                settings.peerId(),
                gateway,
                shareService::getActiveFileIds
            );

            try {
                manager.start(heartbeatInterval);
            } catch (RuntimeException startFailure) {
                this.trackerGateway = null;
                this.lifecycleState = LifecycleState.STOPPED;

                attemptCleanup(startFailure, manager::stop);
                attemptCleanup(startFailure, gateway::close);

                updateStatus(
                        ConnectionState.OFFLINE,
                        false,
                        extractOperationError(startFailure)
                );

                throw startFailure;
            }

            this.heartbeatManager = manager;
            this.lifecycleState = LifecycleState.RUNNING;
            updateStatus(ConnectionState.ONLINE, peerError == null, peerError);
        }
    }

    private void handleStartFailure(TrackerGateway gateway, Throwable throwable) {
        Throwable cause = (throwable instanceof CompletionException && throwable.getCause() != null)
            ? throwable.getCause()
            : throwable;

        OperationError error = extractOperationError(cause);

        synchronized (lifecycleLock) {
            if (this.trackerGateway == gateway) {
                this.trackerGateway = null;
                if (lifecycleState == LifecycleState.STARTING) {
                    lifecycleState = LifecycleState.STOPPED;
                    updateStatus(ConnectionState.OFFLINE, false, error);
                }
            }
        }

        ClientOperationException failure =
                cause instanceof ClientOperationException clientFailure
                        ? clientFailure
                        : new ClientOperationException(error, cause);

        attemptCleanup(failure, gateway::close);
        throw failure;
    }

    private TrackerGateway requireRunningGateway() {
        synchronized (lifecycleLock) {
            TrackerGateway gateway = this.trackerGateway;
            if (lifecycleState != LifecycleState.RUNNING || gateway == null) {
                throw createInvalidStateException("Клиент не подключен к трекеру");
            }
            return gateway;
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

    private enum LifecycleState {
        NEW,
        STARTING,
        RUNNING,
        STOPPED
    }
}