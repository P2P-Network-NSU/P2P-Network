package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.p2p.client.core.P2PClientCore;
import ru.nsu.p2p.client.file.assembler.FileAssemblerFactory;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.client.peer.http.client.Http3PeerTransfer;
import ru.nsu.p2p.client.tracker.http.Http3TrackerGateway;
import ru.nsu.p2p.common.client.ClientSettings;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferState;
import ru.nsu.p2p.common.utils.HashUtils;

class DownloadFailoverManualTest {

    private static final PeerAddress TRACKER = new PeerAddress("localhost", 45500);
    private static final int TIMEOUT_MS = 5_000;

    private static final class TestTrace {
        private final long startedAt = System.nanoTime();

        void log(String format, Object... args) {
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(
                System.nanoTime() - startedAt
            );
            System.out.printf("[%6d ms] %s%n", elapsedMs, format.formatted(args));
        }
    }

    @TempDir
    Path root;

    @Test
    //@Disabled("Ручной тест: перед запуском поднимите TrackerMain на UDP-порту 45500")
    @Timeout(150)
    void continuesFromSecondChunkWhenFirstSourceDisconnects() throws Exception {
        var trace = new TestTrace();

        var settingsA = sourceSettings(root.resolve("source-a"), 46883);
        var settingsC = sourceSettings(root.resolve("source-c"), 46884);
        var sourceA = new P2PClientCore();
        var sourceC = new P2PClientCore();

        byte[] original = new byte[ProtocolRules.CHUNK_SIZE_BYTES + 3];
        new Random(UUID.randomUUID().getLeastSignificantBits()).nextBytes(original);
        String fileId = HashUtils.computeSha256(original);

        try (var tracker = new Http3TrackerGateway(TRACKER, TIMEOUT_MS);
            var transport = new Http3PeerTransfer(TIMEOUT_MS)) {

            trace.log("Запускаем источник А");
            startSharing(sourceA, settingsA, original, fileId);
            trace.log("А опубликовал файл");

            trace.log("Запускаем источник С");
            startSharing(sourceC, settingsC, original, fileId);
            trace.log("С опубликовал файл. Ждём оба источника на трекере");

            var sources = Map.of(
                settingsA.peerId(), sourceA,
                settingsC.peerId(), sourceC
            );
            awaitBothSources(tracker, fileId, sources.keySet());
            trace.log("Трекер вернул оба источника");

            var requests = new ArrayList<ChunkRequest>();
            var transfer = disconnectBeforeSecondChunk(
                transport, fileId, sources, requests, trace
            );

            Path temp = Files.createDirectory(root.resolve("temp-b"));
            Path downloads = Files.createDirectory(root.resolve("downloads-b"));

            // Менеджер положит сюда фоновую задачу. Тест сам выполнит её ниже.
            var tasks = new LinkedBlockingQueue<Runnable>();
            var manager = new DownloadManager(
                tracker,
                new FileAssemblerFactory(temp),
                Runnable::run,
                transfer,
                tasks::add
            );

            var request = new DownloadRequest(fileId, downloads.toString());
            var queued = manager.start(request).toCompletableFuture()
                .get(10, TimeUnit.SECONDS);
            assertEquals(TransferState.QUEUED, queued.state());

            Runnable download = tasks.poll(5, TimeUnit.SECONDS);
            assertNotNull(download, "Менеджер не поставил скачивание в очередь");
            download.run();
            trace.log("Скачивание завершилось");

            var result = manager.get(queued.transferId()).toCompletableFuture().join();
            assertEquals(TransferState.COMPLETED, result.state(),
                () -> "Последний снимок загрузки: " + result);
            assertEquals((long) original.length, result.verifiedBytes());
            assertEquals(downloads, result.localPath().getParent());
            assertArrayEquals(original, Files.readAllBytes(result.localPath()));

            assertEquals(3, requests.size(),
                () -> "Неожиданная последовательность запросов: " + requests);

            String first = requests.get(0).peerId();
            String second = requests.get(2).peerId();
            assertNotEquals(first, second, "Загрузка должна сменить источник");
            assertEquals(List.of(
                new ChunkRequest(first, 0),
                new ChunkRequest(first, 1),
                new ChunkRequest(second, 1)
            ), requests);
        } finally {
            // Один источник уже остановлен тестом. Повторный shutdown допустим.
            try {
                sourceA.shutdown().toCompletableFuture().join();
                trace.log("Закрытие источника А");
            } finally {
                sourceC.shutdown().toCompletableFuture().join();
                trace.log("Закрытие источника С");
            }
        }
    }

    private static ClientSettings sourceSettings(Path directory, int port)
        throws IOException {
        return new ClientSettings(
            TRACKER,
            new PeerAddress("127.0.0.1", port),
            "source-" + UUID.randomUUID(),
            Files.createDirectories(directory.resolve("cache")),
            Files.createDirectories(directory.resolve("shared")),
            TIMEOUT_MS,
            TIMEOUT_MS,
            TIMEOUT_MS,
            10
        );
    }

    private static void startSharing(
        P2PClientCore source,
        ClientSettings settings,
        byte[] content,
        String expectedFileId
    ) throws Exception {
        source.start(settings).toCompletableFuture().get(10, TimeUnit.SECONDS);

        var status = source.getStatus().toCompletableFuture().join();
        assertTrue(status.peerServerRunning(),
            () -> "Пир-сервер не запустился: " + status.lastError());

        Files.write(settings.sharedDirectory().resolve("book.bin"), content);
        var shares = source.refreshShares().toCompletableFuture()
            .get(10, TimeUnit.SECONDS);

        assertEquals(1, shares.size());
        assertEquals(expectedFileId, shares.getFirst().fileId());
    }

    private static void awaitBothSources(
        Http3TrackerGateway tracker,
        String fileId,
        Set<String> expectedPeerIds
    ) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(75);
        Set<String> visible;

        do {
            visible = tracker.getPeers(fileId).toCompletableFuture()
                .get(10, TimeUnit.SECONDS)
                .peers().stream()
                .map(PeerInfo::peerId)
                .collect(Collectors.toSet());

            if (visible.containsAll(expectedPeerIds)) {
                return;
            }

            Thread.sleep(500);
        } while (System.nanoTime() < deadline);

        fail("Трекер не увидел оба источника. Ожидались " + expectedPeerIds
            + ", последний ответ: " + visible);
    }

    private static PeerTransfer disconnectBeforeSecondChunk(
        Http3PeerTransfer transport,
        String fileId,
        Map<String, P2PClientCore> sources,
        List<ChunkRequest> requests,
        TestTrace trace
    ) {
        var transfer = mock(PeerTransfer.class);

        when(transfer.requestChunk(any(PeerInfo.class), eq(fileId), anyInt()))
            .thenAnswer(call -> {
                PeerInfo peer = call.getArgument(0);
                int index = call.getArgument(2);

                // Первый запрос чанка 1 означает, что чанк 0 уже принят сборщиком.
                boolean shouldDisconnect = index == 1
                    && requests.size() == 1
                    && requests.getFirst().equals(new ChunkRequest(peer.peerId(), 0));

                requests.add(new ChunkRequest(peer.peerId(), index));

                if (shouldDisconnect) {
                    trace.log("Останавливаем пир %s", peer.peerId());
                    sources.get(peer.peerId()).shutdown().toCompletableFuture().join();
                    trace.log("Пир %s остановлен", peer.peerId());
                }

                trace.log("Запрос чанка %d у %s", index, peer.peerId());

                return transport.requestChunk(peer, fileId, index)
                    .whenComplete((bytes, error) -> {
                        if (error == null) {
                            trace.log("Получен чанк %d от %s: %d байт",
                                index, peer.peerId(), bytes.length);
                        } else {
                            trace.log("Ошибка запроса чанка %d у %s: %s",
                                index, peer.peerId(), error);
                        }
                    });
            });

        return transfer;
    }

    private record ChunkRequest(String peerId, int index) {}
}