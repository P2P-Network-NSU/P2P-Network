package ru.nsu.p2p.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.p2p.client.peer.http.client.Http3PeerTransfer;
import ru.nsu.p2p.common.client.ClientSettings;
import ru.nsu.p2p.common.client.ClientStatusSnapshot;
import ru.nsu.p2p.common.client.ConnectionState;
import ru.nsu.p2p.common.model.CatalogPage;
import ru.nsu.p2p.common.model.CatalogQuery;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.common.transfer.TransferState;

class P2PClientCoreManualServerTest {

    @Test
    @Disabled("Ручной тест: перед запуском поднимите TrackerMain на UDP-порту 45500")
    void shouldRegisterOnRealTrackerServerAndSearchCatalog() throws Exception {
        ClientSettings settings = new ClientSettings(
            new PeerAddress("localhost", 45500),
            new PeerAddress("127.0.0.1", 6881),
            "client-" + UUID.randomUUID(),
            Path.of(System.getProperty("java.io.tmpdir")),
            Path.of("/tmp"),
            5_000,
            5_000,
            5_000,
            10
        );

        P2PClientCore core = new P2PClientCore();

        try {
            // 1. Подключаемся и регистрируемся на трекере (+ стартует HeartbeatManager)
            core.start(settings).toCompletableFuture().join();

            ClientStatusSnapshot onlineStatus = core.getStatus().toCompletableFuture().join();
            System.out.println("Статус после регистрации: " + onlineStatus);
            assertEquals(ConnectionState.ONLINE, onlineStatus.trackerConnectionState());
            assertNull(onlineStatus.lastError());

            // 2. Даём первому heartbeat дойти до сервера
            Thread.sleep(500);

            // 3. Проверяем ещё один эндпоинт трекера (поиск по пустому каталогу)
            CatalogPage page = core.search(new CatalogQuery("", 0, 10))
                .toCompletableFuture()
                .join();
            System.out.println("Ответ каталога: entries=" + page.entries().size()
                + ", nextOffset=" + page.nextOffset());
            assertNotNull(page);
        } finally {
            core.shutdown().toCompletableFuture().join();
            ClientStatusSnapshot stoppedStatus = core.getStatus().toCompletableFuture().join();
            System.out.println("Статус после shutdown: " + stoppedStatus);
            assertEquals(ConnectionState.STOPPED, stoppedStatus.trackerConnectionState());
        }
    }

    @Test
    //@Disabled("Ручной тест: перед запуском поднимите TrackerMain на UDP-порту 45500")
    @Timeout(120)
    void secondClientFindsPublishedFileAndItsSource(@TempDir Path root) throws Exception {
        var tracker = new PeerAddress("localhost", 45500);
        var settingsA = peerSettings(root.resolve("a"), tracker, 46881);
        var settingsB = peerSettings(root.resolve("b"), tracker, 46882);

        var clientA = new P2PClientCore();
        var clientB = new P2PClientCore();

        try {
            clientA.start(settingsA).toCompletableFuture().join();
            clientB.start(settingsB).toCompletableFuture().join();

            var statusA = clientA.getStatus().toCompletableFuture().join();
            assertTrue(statusA.peerServerRunning(),
                () -> "Пир-сервер А не запустился: " + statusA.lastError());

            String marker = UUID.randomUUID().toString();
            String fileName = "book-" + marker + ".txt";
            Path file = Files.writeString(settingsA.sharedDirectory().resolve(fileName), marker);

            var shares = clientA.refreshShares().toCompletableFuture().join();
            assertEquals(1, shares.size());
            String fileId = shares.getFirst().fileId();

            var page = clientB.search(new CatalogQuery(fileName, 0, 10))
                .toCompletableFuture().join();
            assertTrue(page.entries().stream().anyMatch(entry ->
                entry.fileId().equals(fileId) && entry.title().equals(fileName)
            ), "Клиент Б не нашёл опубликованный файл в каталоге");

            var manifest = clientB.getManifest(fileId).toCompletableFuture().join();
            assertEquals(fileId, manifest.fileId());
            assertEquals(fileName, manifest.originalName());
            assertEquals(Files.size(file), manifest.sizeBytes());

            awaitSource(clientB, fileId, settingsA);

            Path downloads = Files.createDirectory(root.resolve("downloads-b"));
            var request = new DownloadRequest(fileId, downloads.toString());
            var queued = clientB.start(request).toCompletableFuture().join();

            assertEquals(TransferState.QUEUED, queued.state());

            var completed = awaitCompleted(clientB, queued.transferId());
            assertEquals(downloads, completed.localPath().getParent());
            assertEquals(Files.size(file), completed.verifiedBytes());
            assertArrayEquals(
                Files.readAllBytes(file),
                Files.readAllBytes(completed.localPath())
            );
        } finally {
            try {
                clientB.shutdown().toCompletableFuture().join();
            } finally {
                clientA.shutdown().toCompletableFuture().join();
            }
        }
    }

    private static TransferSnapshot awaitCompleted(P2PClientCore core, String transferId)
        throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        TransferSnapshot snapshot;

        do {
            snapshot = core.get(transferId).toCompletableFuture().join();
            switch (snapshot.state()) {
                case COMPLETED -> {
                    return snapshot;
                }
                case FAILED, CANCELLED, WAITING_FOR_PEERS -> {
                    return fail("Загрузка не завершилась: " + snapshot);
                }
                default -> Thread.sleep(50);
            }
        } while (System.nanoTime() < deadline);

        return fail("Истекло время ожидания. Последний снимок: " + snapshot);
    }

    private static ClientSettings peerSettings(Path root, PeerAddress tracker, int port)
        throws IOException {
        return new ClientSettings(
            tracker,
            new PeerAddress("127.0.0.1", port),
            "peer-" + UUID.randomUUID(),
            Files.createDirectories(root.resolve("cache")),
            Files.createDirectories(root.resolve("shared")),
            5_000, 5_000, 5_000, 10
        );
    }

    private static PeerInfo awaitSource(P2PClientCore client, String fileId, ClientSettings source)
        throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(75);

        do {
            var peers = client.getPeers(fileId).toCompletableFuture().join().peers();
            var sourcePeer = peers.stream()
                .filter(peer -> peer.peerId().equals(source.peerId())
                    && peer.address().equals(source.advertisedPeerAddress()))
                .findFirst();

            if (sourcePeer.isPresent()) {
                return sourcePeer.get();
            }
            Thread.sleep(500);
        } while (System.nanoTime() < deadline);

        return fail("Трекер не вернул клиента А как источник файла " + fileId);
    }
}