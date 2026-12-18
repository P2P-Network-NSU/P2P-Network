package ru.nsu.p2p.client.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import ru.nsu.p2p.client.event.ClientEventDispatcher;
import ru.nsu.p2p.client.file.assembler.FileAssembler;
import ru.nsu.p2p.client.peer.PeerServerControl;
import ru.nsu.p2p.client.tracker.TrackerGateway;
import ru.nsu.p2p.common.client.ClientSettings;
import ru.nsu.p2p.common.client.ClientStatusSnapshot;
import ru.nsu.p2p.common.client.ConnectionState;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.model.CatalogPage;
import ru.nsu.p2p.common.model.CatalogQuery;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerList;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.PublishRequest;
import ru.nsu.p2p.common.transfer.ShareState;
import ru.nsu.p2p.common.transfer.TransferState;
import ru.nsu.p2p.common.utils.HashUtils;

@Timeout(10)
@ExtendWith(MockitoExtension.class)
class P2PClientCoreTest {

    @TempDir
    Path directories;

    private ClientSettings settings;

    @Mock
    private PeerServerControl peerServer;

    @Mock
    private TrackerGateway gateway;

    @Mock
    private ClientEventDispatcher eventDispatcher;

    private P2PClientCore core;

    @BeforeEach
    void setUp() throws IOException {
        settings = new ClientSettings(
            new PeerAddress("localhost", 45500), new PeerAddress("127.0.0.1", 6881), "peer-1",
            Files.createDirectory(directories.resolve("cache")),
            Files.createDirectory(directories.resolve("shared")), 5_000, 5_000, 5_000, 10
        );
        lenient().when(peerServer.start()).thenReturn(CompletableFuture.completedFuture(null));
        lenient().when(peerServer.stop()).thenReturn(CompletableFuture.completedFuture(null));
        core = new P2PClientCore(eventDispatcher, ignored -> gateway, (address, provider) -> peerServer);
    }

    @AfterEach
    void tearDown() {
        // Обязательно гасим планировщик HeartbeatManager после каждого теста
        core.shutdown().toCompletableFuture().join();
    }

    @Test
    void startShouldRegisterPublishStatusesAndAllowCatalogCalls() {
        when(gateway.register("peer-1", settings.advertisedPeerAddress()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(eq("peer-1"), any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        CatalogQuery query = new CatalogQuery("matrix", 0, 10);
        CatalogPage expectedPage = new CatalogPage(List.of(), 0, 0);
        when(gateway.search(query)).thenReturn(CompletableFuture.completedFuture(expectedPage));

        FileManifest expectedManifest = new FileManifest(
            "file-1", "a.mp4", 100L, 50L, List.of("h1", "h2"), "video/mp4"
        );
        when(gateway.getManifest("file-1"))
            .thenReturn(CompletableFuture.completedFuture(expectedManifest));

        PeerList expectedPeers = new PeerList("file-1", List.of());
        when(gateway.getPeers("file-1"))
            .thenReturn(CompletableFuture.completedFuture(expectedPeers));

        core.start(settings).toCompletableFuture().join();

        ClientStatusSnapshot status = core.getStatus().toCompletableFuture().join();
        assertEquals(ConnectionState.ONLINE, status.trackerConnectionState());
        assertEquals(2, status.revision());
        assertNull(status.lastError());

        assertSame(expectedPage, core.search(query).toCompletableFuture().join());
        assertSame(expectedManifest, core.getManifest("file-1").toCompletableFuture().join());
        assertSame(expectedPeers, core.getPeers("file-1").toCompletableFuture().join());

        ArgumentCaptor<ClientStatusSnapshot> captor =
            ArgumentCaptor.forClass(ClientStatusSnapshot.class);
        verify(eventDispatcher, atLeastOnce()).publishClientStatusUpdated(captor.capture());

        List<ClientStatusSnapshot> snapshots = captor.getAllValues();
        assertEquals(ConnectionState.CONNECTING, snapshots.get(0).trackerConnectionState());
        assertEquals(1, snapshots.get(0).revision());
        assertEquals(ConnectionState.ONLINE, snapshots.get(1).trackerConnectionState());
        assertEquals(2, snapshots.get(1).revision());
    }

    @Test
    void startFailureShouldSetOfflineStatusWithErrorAndCloseGateway() {
        OperationError error = new OperationError(
            ErrorCode.TRACKER_UNAVAILABLE,
            "Трекер недоступен",
            true
        );
        when(gateway.register(any(), any()))
            .thenReturn(CompletableFuture.failedFuture(new ClientOperationException(error)));

        CompletionException wrapper = assertThrows(
            CompletionException.class,
            () -> core.start(settings).toCompletableFuture().join()
        );
        ClientOperationException cause = assertInstanceOf(
            ClientOperationException.class,
            wrapper.getCause()
        );
        assertEquals(ErrorCode.TRACKER_UNAVAILABLE, cause.getError().code());

        ClientStatusSnapshot status = core.getStatus().toCompletableFuture().join();
        assertEquals(ConnectionState.OFFLINE, status.trackerConnectionState());
        assertEquals(error, status.lastError());
        verify(gateway).close();
    }

    @Test
    void shutdownDuringPendingRegistrationShouldCancelStartAndStayStopped() {
        CompletableFuture<Duration> pendingRegister = new CompletableFuture<>();
        when(gateway.register(any(), any())).thenReturn(pendingRegister);

        var startFuture = core.start(settings).toCompletableFuture();
        core.shutdown().toCompletableFuture().join();

        // Ответ от трекера пришёл уже после вызова shutdown()
        pendingRegister.complete(Duration.ofSeconds(10));

        CompletionException wrapper = assertThrows(CompletionException.class, startFuture::join);
        ClientOperationException cause = assertInstanceOf(
            ClientOperationException.class,
            wrapper.getCause()
        );
        assertEquals(ErrorCode.CANCELED, cause.getError().code());

        ClientStatusSnapshot status = core.getStatus().toCompletableFuture().join();
        assertEquals(ConnectionState.STOPPED, status.trackerConnectionState());
        verify(gateway, atLeastOnce()).close();
    }

    @Test
    void catalogMethodsShouldThrowInvalidStateBeforeStartAndAfterShutdown() {
        ClientOperationException beforeStart = assertThrows(
            ClientOperationException.class,
            () -> core.search(new CatalogQuery("", 0, 10))
        );
        assertEquals(ErrorCode.INVALID_STATE, beforeStart.getError().code());

        when(gateway.register(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(any(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        core.start(settings).toCompletableFuture().join();
        core.shutdown().toCompletableFuture().join();

        ClientOperationException afterShutdown = assertThrows(
            ClientOperationException.class,
            () -> core.getManifest("file-1")
        );
        assertEquals(ErrorCode.INVALID_STATE, afterShutdown.getError().code());
        verify(gateway).close();
    }

    @Test
    void startShouldRejectDoubleStartAndInvalidSettings() {
        ClientOperationException invalid = assertThrows(
            ClientOperationException.class,
            () -> core.start((ClientSettings) null)
        );
        assertEquals(ErrorCode.INVALID_ARGUMENT, invalid.getError().code());
        verifyNoInteractions(gateway);

        when(gateway.register(any(), any())).thenReturn(new CompletableFuture<>());
        core.start(settings);

        ClientOperationException secondStart = assertThrows(
            ClientOperationException.class,
            () -> core.start(settings)
        );
        assertEquals(ErrorCode.INVALID_STATE, secondStart.getError().code());
    }

    @Test
    void refreshUsesConfiguredSharedDirectoryAndPreservesPausedShare(
        @TempDir Path root
    ) throws IOException {
        Path cache = Files.createDirectory(root.resolve("cache"));
        Path shared = Files.createDirectory(root.resolve("my-shared-files"));

        ClientSettings settings = new ClientSettings(
            new PeerAddress("localhost", 45500),
            new PeerAddress("127.0.0.1", 6881),
            "peer-1", cache, shared, 5_000, 5_000, 5_000, 10
        );

        when(gateway.register("peer-1", settings.advertisedPeerAddress()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));

        core.start(settings).toCompletableFuture().join();

        Files.writeString(cache.resolve("temporary.txt"), "cache");
        Files.writeString(shared.resolve("published.txt"), "shared");

        var shares = core.refreshShares().toCompletableFuture().join();
        assertEquals(1, shares.size());
        var active = shares.get(0);
        assertEquals("published.txt", active.fileName());
        assertEquals(ShareState.SHARING, active.state());

        var stopped = core.stopShare(active.shareId()).toCompletableFuture().join();
        assertEquals(ShareState.STOPPED, stopped.state());
        assertEquals(List.of(stopped), core.listShares().toCompletableFuture().join());
        assertEquals(List.of(stopped), core.refreshShares().toCompletableFuture().join());

        var resumed = core.resumeShare(stopped.shareId()).toCompletableFuture().join();

        assertEquals(stopped.shareId(), resumed.shareId());
        assertEquals(ShareState.SHARING, resumed.state());
        assertEquals(stopped.revision() + 1, resumed.revision());
        assertEquals(List.of(resumed), core.listShares().toCompletableFuture().join());
    }

    @Test
    void heartbeatAdvertisesFileDiscoveredAfterStartup() throws IOException {
        when(gateway.register(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofMillis(25)));
        when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));

        core.start(settings).toCompletableFuture().join();
        Files.writeString(settings.sharedDirectory().resolve("book.txt"), "shared");
        var share = core.refreshShares().toCompletableFuture().join().getFirst();

        verify(gateway, timeout(3000).atLeastOnce()).heartbeat(eq("peer-1"),
            argThat(ids -> ids.size() == 1 && ids.contains(share.fileId())));
    }

    @Test
    void failedCleanupPreservesStartErrorAndAllowsRetry(@TempDir Path root)
            throws IOException {
        Path cache = Files.createDirectory(root.resolve("cache"));
        Path shared = root.resolve("shared"); // При первой попытке папки ещё нет.

        ClientSettings settings = new ClientSettings(
                new PeerAddress("localhost", 45500),
                new PeerAddress("127.0.0.1", 6881),
                "peer-1", cache, shared, 5_000, 5_000, 5_000, 10
        );

        TrackerGateway retryGateway = mock(TrackerGateway.class);
        var gateways = new ArrayDeque<>(List.of(gateway, retryGateway));
        core = new P2PClientCore(eventDispatcher, ignored -> gateways.removeFirst(),
            (address, provider) -> peerServer);

        var closeFailure = new IllegalStateException("Ошибка закрытия шлюза");
        doThrow(closeFailure).when(gateway).close();

        CompletionException wrapper = assertThrows(
                CompletionException.class,
                () -> core.start(settings).toCompletableFuture().join()
        );

        ClientOperationException startFailure =
                assertInstanceOf(ClientOperationException.class, wrapper.getCause());
        assertEquals(ErrorCode.INVALID_ARGUMENT, startFailure.getError().code());
        assertTrue(Arrays.asList(startFailure.getSuppressed()).contains(closeFailure));

        Files.createDirectory(shared);
        when(retryGateway.register(any(), any()))
                .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(retryGateway.heartbeat(any(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        core.start(settings).toCompletableFuture().join();

        assertEquals(
                ConnectionState.ONLINE,
                core.getStatus().toCompletableFuture().join().trackerConnectionState()
        );
    }

    @Test
    void reportsPeerServerRunningOnlyAfterItHasStarted() {
        PeerServerControl server = mock(PeerServerControl.class);
        CompletableFuture<Void> serverStarted = new CompletableFuture<>();

        when(server.start()).thenReturn(serverStarted);
        when(server.stop()).thenReturn(CompletableFuture.completedFuture(null));
        when(gateway.register(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));

        core = new P2PClientCore(
            eventDispatcher,
            settings -> gateway,
            (address, provider) -> server
        );

        var started = core.start(settings).toCompletableFuture();

        assertFalse(started.isDone());
        assertFalse(core.getStatus().toCompletableFuture().join().peerServerRunning());

        serverStarted.complete(null);
        started.join();

        assertTrue(core.getStatus().toCompletableFuture().join().peerServerRunning());

        core.shutdown().toCompletableFuture().join();

        verify(server).stop();
        assertFalse(core.getStatus().toCompletableFuture().join().peerServerRunning());
    }

    @Test
    void shutdownStillWaitsForPeerServerWhenGatewayCloseFails() {
        PeerServerControl server = mock(PeerServerControl.class);
        CompletableFuture<Void> serverStopped = new CompletableFuture<>();

        when(server.start()).thenReturn(CompletableFuture.completedFuture(null));
        when(server.stop()).thenReturn(serverStopped);
        when(gateway.register(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));

        core = new P2PClientCore(eventDispatcher, settings -> gateway,
            (address, provider) -> server);

        var gatewayFailure = new IllegalStateException("Ошибка закрытия шлюза");
        doThrow(gatewayFailure).when(gateway).close();

        core.start(settings).toCompletableFuture().join();
        var shutdown = core.shutdown().toCompletableFuture();

        verify(server).stop();
        assertFalse(shutdown.isDone());

        var serverFailure = new IllegalStateException("Ошибка остановки сервера");
        serverStopped.completeExceptionally(serverFailure);

        var thrown = assertThrows(CompletionException.class, shutdown::join);
        assertSame(gatewayFailure, thrown.getCause());
        assertTrue(Arrays.asList(gatewayFailure.getSuppressed()).contains(serverFailure));
    }

    @Test
    void shutdownDuringPeerStartWaitsAndClosesTheLateServerOnce() {
        var peerReady = new CompletableFuture<Void>();
        when(peerServer.start()).thenReturn(peerReady);
        var start = core.start(settings).toCompletableFuture();
        var firstStop = core.shutdown().toCompletableFuture();
        var secondStop = core.shutdown().toCompletableFuture();

        assertFalse(firstStop.isDone());
        assertFalse(secondStop.isDone());
        assertThrows(ClientOperationException.class, () -> core.start(settings));

        peerReady.complete(null);
        firstStop.join();
        secondStop.join();

        var failure = assertThrows(CompletionException.class, start::join);
        var canceled = assertInstanceOf(ClientOperationException.class, failure.getCause());
        assertEquals(ErrorCode.CANCELED, canceled.getError().code());
        verify(peerServer).stop();
        verify(gateway, never()).register(any(), any());
    }

    @Test
    void synchronousRegistrationFailureWaitsForPeerCleanup() {
        var peerStopped = new CompletableFuture<Void>();
        when(peerServer.stop()).thenReturn(peerStopped);
        var error = new IllegalStateException("Ошибка отправки запроса");
        when(gateway.register(any(), any())).thenThrow(error);

        var start = core.start(settings).toCompletableFuture();
        verify(peerServer).stop();
        assertFalse(start.isDone());
        peerStopped.complete(null);

        var failure = assertThrows(CompletionException.class, start::join);
        assertSame(error, failure.getCause().getCause());
        assertEquals(ConnectionState.OFFLINE, core.getStatus().toCompletableFuture().join().trackerConnectionState());
    }

    @Test
    void unavailablePeerPortStillAllowsTrackerConnection() {
        var error = new OperationError(ErrorCode.IO_ERROR, "Порт занят", false);
        when(peerServer.start()).thenThrow(new ClientOperationException(error));
        when(gateway.register(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(any(), any())).thenReturn(CompletableFuture.completedFuture(null));

        core.start(settings).toCompletableFuture().join();
        var status = core.getStatus().toCompletableFuture().join();
        assertEquals(ConnectionState.ONLINE, status.trackerConnectionState());
        assertFalse(status.peerServerRunning());
        assertEquals(error, status.lastError());
    }

    @Test
    void publishSendsLocalFileManifestToTracker() throws IOException {
        when(gateway.register(eq(settings.peerId()), eq(settings.advertisedPeerAddress())))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));

        String title = "Учебник по ОС";
        String description = "Материалы курса";
        when(gateway.publish(eq(settings.peerId()), any(FileManifest.class),
            eq(title), eq(description)))
            .thenReturn(CompletableFuture.completedFuture(null));

        core.start(settings).toCompletableFuture().join();
        Path file = Files.writeString(settings.sharedDirectory().resolve("book.txt"), "chapter one");

        var request = new PublishRequest(file, title, description);
        var share = core.publish(request).toCompletableFuture().join();

        var manifest = ArgumentCaptor.forClass(FileManifest.class);
        verify(gateway).publish(eq(settings.peerId()), manifest.capture(),
            eq(title), eq(description));

        assertEquals("book.txt", manifest.getValue().originalName());
        assertEquals(share.fileId(), manifest.getValue().fileId());
        assertEquals(List.of(share), core.listShares().toCompletableFuture().join());
    }

    @Test
    void shutdownReleasesAssemblerWhileDownloadIsWaitingForPeers() throws Exception {
        byte[] content = {10, 20, 30};
        String fileId = HashUtils.computeSha256(content);
        var manifest = new FileManifest(
            fileId, "book.bin", content.length, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of(fileId), "application/octet-stream"
        );
        Path destination = Files.createDirectory(directories.resolve("downloads"));

        var lookupStarted = new CountDownLatch(1);
        var pendingPeers = new CompletableFuture<PeerList>();

        when(gateway.register(settings.peerId(), settings.advertisedPeerAddress()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));
        when(gateway.getManifest(fileId))
            .thenReturn(CompletableFuture.completedFuture(manifest));
        when(gateway.getPeers(fileId)).thenAnswer(call -> {
            lookupStarted.countDown();
            return pendingPeers;
        });

        try {
            core.start(settings).toCompletableFuture().get(3, TimeUnit.SECONDS);
            core.start(new DownloadRequest(fileId, destination.toString()))
                .toCompletableFuture().get(3, TimeUnit.SECONDS);

            assertTrue(lookupStarted.await(3, TimeUnit.SECONDS),
                "Загрузка не дошла до запроса списка пиров");

            core.shutdown().toCompletableFuture().get(3, TimeUnit.SECONDS);

            assertTrue(pendingPeers.isCancelled());
            try (var restored = FileAssembler.resume(
                manifest, settings.cacheDirectory(), destination)) {
                assertFalse(restored.hasChunk(0));
            }
        } finally {
            pendingPeers.cancel(true);
        }
    }

    @Test
    void shutdownCancelsDownloadStartWhileManifestIsPending() throws Exception {
        byte[] content = {10, 20, 30};
        String fileId = HashUtils.computeSha256(content);
        var manifest = new FileManifest(
            fileId, "book.bin", content.length, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of(fileId), "application/octet-stream"
        );
        Path destination = Files.createDirectory(directories.resolve("downloads"));
        var pendingManifest = new CompletableFuture<FileManifest>();

        when(gateway.register(settings.peerId(), settings.advertisedPeerAddress()))
            .thenReturn(CompletableFuture.completedFuture(Duration.ofSeconds(30)));
        lenient().when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));
        when(gateway.getManifest(fileId)).thenReturn(pendingManifest);

        try {
            core.start(settings).toCompletableFuture().get(3, TimeUnit.SECONDS);

            var starting = core.start(new DownloadRequest(fileId, destination.toString()))
                .toCompletableFuture();
            verify(gateway).getManifest(fileId);
            assertFalse(starting.isDone());

            core.shutdown().toCompletableFuture().get(3, TimeUnit.SECONDS);

            assertTrue(starting.isDone(),
                "Ядро остановилось, но вызывающий код всё ещё ждёт start(request)");
            var failure = assertThrows(CompletionException.class, starting::join);
            var canceled = assertInstanceOf(ClientOperationException.class, failure.getCause());
            assertEquals(ErrorCode.CANCELED, canceled.getError().code());

            pendingManifest.complete(manifest);
            verify(gateway, never()).getPeers(anyString());
        } finally {
            pendingManifest.cancel(true);
        }
    }

    @Test
    void pauseAndResumeRestartPeerLookupForSameDownload() throws Exception {
        byte[] content = {10, 20, 30};
        String fileId = HashUtils.computeSha256(content);

        var manifest = new FileManifest(
            fileId,
            "book.bin",
            content.length,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of(fileId),
            "application/octet-stream"
        );

        Path destination = Files.createDirectory(
            directories.resolve("downloads")
        );

        var firstLookupStarted = new CountDownLatch(1);
        var secondLookupStarted = new CountDownLatch(1);

        var firstLookup = new CompletableFuture<PeerList>();
        var secondLookup = new CompletableFuture<PeerList>();

        when(gateway.register(
            settings.peerId(),
            settings.advertisedPeerAddress()
        )).thenReturn(
            CompletableFuture.completedFuture(Duration.ofSeconds(30))
        );

        lenient().when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));

        when(gateway.getManifest(fileId))
            .thenReturn(CompletableFuture.completedFuture(manifest));

        when(gateway.getPeers(fileId))
            .thenAnswer(call -> {
                firstLookupStarted.countDown();
                return firstLookup;
            })
            .thenAnswer(call -> {
                secondLookupStarted.countDown();
                return secondLookup;
            });

        try {
            core.start(settings)
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);

            var started = core.start(
                new DownloadRequest(fileId, destination.toString())
            ).toCompletableFuture().get(3, TimeUnit.SECONDS);

            String transferId = started.transferId();

            assertTrue(
                firstLookupStarted.await(3, TimeUnit.SECONDS),
                "Первая попытка не запросила список пиров"
            );

            var paused = core.pause(transferId)
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);

            assertEquals(TransferState.PAUSED, paused.state());
            assertEquals(transferId, paused.transferId());

            assertEquals(
                paused,
                core.get(transferId)
                    .toCompletableFuture()
                    .get(3, TimeUnit.SECONDS)
            );

            var resumed = core.resume(transferId)
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);

            assertEquals(TransferState.QUEUED, resumed.state());
            assertEquals(transferId, resumed.transferId());
            assertTrue(resumed.revision() > paused.revision());

            assertTrue(
                secondLookupStarted.await(3, TimeUnit.SECONDS),
                "После продолжения не был повторно запрошен список пиров"
            );

            var transfers = core.list()
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);

            assertEquals(1, transfers.size());
            assertEquals(transferId, transfers.getFirst().transferId());

            verify(gateway).getManifest(fileId);
        } finally {
            firstLookup.cancel(true);
            secondLookup.cancel(true);
        }
    }

    @Test
    void automaticallyRetriesPeerLookupWhenNoPeersAreAvailable()
        throws Exception {

        byte[] content = {10, 20, 30};
        String fileId = HashUtils.computeSha256(content);

        var manifest = new FileManifest(
            fileId,
            "book.bin",
            content.length,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of(fileId),
            "application/octet-stream"
        );

        Path destination = Files.createDirectory(
            directories.resolve("downloads")
        );

        var retrySettings = new ClientSettings(
            settings.trackerAddress(),
            settings.advertisedPeerAddress(),
            settings.peerId(),
            settings.cacheDirectory(),
            settings.sharedDirectory(),
            settings.connectTimeoutMs(),
            settings.trackerReadTimeOutMs(),
            settings.chunkTimeoutMs(),
            1
        );

        var secondLookupStarted = new CountDownLatch(1);
        var pendingPeers = new CompletableFuture<PeerList>();

        when(gateway.register(
            retrySettings.peerId(),
            retrySettings.advertisedPeerAddress()
        )).thenReturn(
            CompletableFuture.completedFuture(Duration.ofSeconds(30))
        );

        lenient().when(gateway.heartbeat(any(), any()))
            .thenReturn(CompletableFuture.completedFuture(null));

        when(gateway.getManifest(fileId))
            .thenReturn(CompletableFuture.completedFuture(manifest));

        when(gateway.getPeers(fileId))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList(fileId, List.of())
            ))
            .thenAnswer(call -> {
                secondLookupStarted.countDown();
                return pendingPeers;
            });

        try {
            core.start(retrySettings)
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);

            var started = core.start(
                new DownloadRequest(fileId, destination.toString())
            ).toCompletableFuture().get(3, TimeUnit.SECONDS);

            assertTrue(
                secondLookupStarted.await(5, TimeUnit.SECONDS),
                "Ядро не повторило поиск пиров автоматически"
            );

            var transfers = core.list()
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);

            assertEquals(1, transfers.size());

            assertEquals(
                started.transferId(),
                transfers.getFirst().transferId()
            );

            verify(gateway).getManifest(fileId);
            verify(gateway, times(2)).getPeers(fileId);

            core.shutdown()
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);

        } finally {
            pendingPeers.cancel(true);
        }
    }
}
