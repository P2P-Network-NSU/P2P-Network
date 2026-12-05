package ru.nsu.p2p.client.sharing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import ru.nsu.p2p.client.file.hashes.Sha256FileHashProvider;
import ru.nsu.p2p.client.file.manifest.ManifestBuilder;
import ru.nsu.p2p.client.peer.http.client.Http3PeerTransfer;
import ru.nsu.p2p.client.peer.http.server.Http3PeerServer;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.ShareState;

class LocalShareRegistrarTest {

    private static final String SHA256_OF_A =
        "ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb";
    private final ShareSessionCatalog catalog = new ShareSessionCatalog();
    private final LocalShareRegistrar registrar = new LocalShareRegistrar(
        new ManifestBuilder(new Sha256FileHashProvider()), catalog
    );
    private final SharedFileProvider provider =
        new CatalogSharedFileProvider(catalog, new SharedFileReader());
    @TempDir
    Path sharedDirectory;

    @Test
    void registeredFileCanBeReadThroughPeerProvider() throws IOException {
        byte[] content = {'a'};
        Path path = Files.write(sharedDirectory.resolve("letter.txt"), content);

        ShareSession session = registrar.getOrRegister(path, "Буква", "Пример", "text/plain");

        assertSame(session, catalog.findByShareId(session.getShareId()).orElseThrow());
        assertEquals(path, session.getFile().localPath());
        assertEquals("Буква", session.getFile().title());
        assertEquals("Пример", session.getFile().description());

        FileManifest manifest = provider.getManifest(SHA256_OF_A).orElseThrow();
        assertEquals("letter.txt", manifest.originalName());
        assertEquals("text/plain", manifest.mediaType());
        assertEquals(List.of(SHA256_OF_A), manifest.chunkHashes());
        assertArrayEquals(content, provider.readChunk(SHA256_OF_A, 0));
    }

    @Test
    void missingFileDoesNotCreateActiveShare() {
        Path missing = sharedDirectory.resolve("missing.txt");

        assertThrows(ClientOperationException.class,
            () -> registrar.getOrRegister(missing, "Буква", "Пример", "text/plain"));

        assertTrue(catalog.getActiveFileIds().isEmpty());
    }

    @Test
    void peerCanReadLastChunkOnlyWhileShareIsActive() throws Exception {
        int chunkSize = Math.toIntExact(ProtocolRules.CHUNK_SIZE_BYTES);
        byte[] content = new byte[chunkSize + 3];
        byte[] tail = {11, 22, 33};
        System.arraycopy(tail, 0, content, chunkSize, tail.length);

        Path path = Files.write(sharedDirectory.resolve("sample.bin"), content);
        ShareSession session = registrar.getOrRegister(
            path, "Пример", "", "application/octet-stream"
        );
        String fileId = session.getFile().manifest().fileId();

        PeerAddress address = new PeerAddress("127.0.0.1", 45511);
        PeerInfo peer = new PeerInfo("1", address, Instant.now());

        Http3PeerServer server = new Http3PeerServer(address, provider);
        server.start().toCompletableFuture().join();
        try {
            Http3PeerTransfer transfer = new Http3PeerTransfer(5_000);
            try {
                assertArrayEquals(tail,
                    transfer.requestChunk(peer, fileId, 1).toCompletableFuture().join());

                session.stop();

                CompletionException failure = assertThrows(CompletionException.class,
                    () -> transfer.requestChunk(peer, fileId, 1).toCompletableFuture().join());
                ClientOperationException error =
                    assertInstanceOf(ClientOperationException.class, failure.getCause());
                assertEquals(ErrorCode.NOT_FOUND, error.getError().code());

                session.resume();

                assertArrayEquals(tail,
                    transfer.requestChunk(peer, fileId, 1).toCompletableFuture().join());
            } finally {
                transfer.close();
            }
        } finally {
            server.stop().toCompletableFuture().join();
        }
    }

    @Test
    void refreshDiscoversFilesAddedBetweenScans() throws IOException {
        SharedDirectoryScanner scanner = new SharedDirectoryScanner(sharedDirectory, registrar);

        scanner.refresh();
        assertTrue(catalog.getActiveFileIds().isEmpty());

        Files.write(sharedDirectory.resolve("a.txt"), new byte[] {'a'});
        scanner.refresh();

        assertArrayEquals(new byte[] {'a'}, provider.readChunk(SHA256_OF_A, 0));
    }

    @Test
    void retriesFileAfterRegistrationFailure() throws IOException {
        Path path = Files.write(sharedDirectory.resolve("a.txt"), new byte[] {'a'});
        LocalShareRegistrar observedRegistrar = spy(registrar);

        doThrow(new IllegalStateException("Сбой первой регистрации"))
            .doCallRealMethod()
            .when(observedRegistrar)
            .getOrRegister(path, "a.txt", "", "application/octet-stream");

        SharedDirectoryScanner scanner =
            new SharedDirectoryScanner(sharedDirectory, observedRegistrar);

        assertThrows(IllegalStateException.class, scanner::refresh);
        assertTrue(catalog.getActiveFileIds().isEmpty());

        scanner.refresh();

        assertArrayEquals(new byte[] {'a'}, provider.readChunk(SHA256_OF_A, 0));
        verify(observedRegistrar, times(2))
            .getOrRegister(path, "a.txt", "", "application/octet-stream");
    }

    @Test
    void refreshScansOnExecutorAndPreservesPausedShare() throws IOException {
        Queue<Runnable> tasks = new ArrayDeque<>();
        SharedDirectoryScanner scanner = new SharedDirectoryScanner(sharedDirectory, registrar);
        ManifestPublisher publisher = mock(ManifestPublisher.class);
        when(publisher.publish(any(), anyString(), anyString()))
            .thenReturn(CompletableFuture.completedFuture(null));

        LocalShareService service =
            new LocalShareService(catalog, scanner, tasks::add, publisher, registrar);

        Files.write(sharedDirectory.resolve("a.txt"), new byte[] {'a'});

        var firstRefresh = service.refreshShares().toCompletableFuture();

        assertFalse(firstRefresh.isDone());
        assertTrue(catalog.listShares().isEmpty());

        while (!tasks.isEmpty()) {
            tasks.remove().run();
        }

        assertTrue(firstRefresh.isDone(), "Обновление не завершилось после выполнения всех задач");
        var shares = firstRefresh.join();
        assertEquals(1, shares.size());
        ShareSnapshot active = shares.get(0);
        assertEquals("a.txt", active.fileName());
        assertEquals(ShareState.SHARING, active.state());

        ShareSnapshot stopped = service.stopShare(active.shareId()).toCompletableFuture().join();

        var secondRefresh = service.refreshShares().toCompletableFuture();
        while (!tasks.isEmpty()) {
            tasks.remove().run();
        }

        assertTrue(secondRefresh.isDone());
        assertEquals(List.of(stopped), secondRefresh.join());
    }

    @Test
    void refreshCompletesExceptionallyWhenDirectoryDisappears() throws IOException {
        SharedDirectoryScanner scanner = new SharedDirectoryScanner(sharedDirectory, registrar);
        LocalShareService service = new LocalShareService(catalog, scanner, Runnable::run, mock(ManifestPublisher.class), registrar);
        Files.delete(sharedDirectory);

        var result = service.refreshShares().toCompletableFuture();

        CompletionException failure = assertThrows(CompletionException.class, result::join);
        assertInstanceOf(IOException.class, failure.getCause());
    }

    @Test
    void providerCreatedByServiceSeesPauseAndResume() throws IOException {
        byte[] content = {11, 22, 33};
        Files.write(sharedDirectory.resolve("sample.bin"), content);

        LocalShareService service = LocalShareService.create(sharedDirectory, Runnable::run, mock(ManifestPublisher.class));
        SharedFileProvider provider = service.fileProvider();

        var shares = service.refreshShares().toCompletableFuture().join();
        assertEquals(1, shares.size());
        var share = shares.get(0);

        assertArrayEquals(content, provider.readChunk(share.fileId(), 0));

        service.stopShare(share.shareId()).toCompletableFuture().join();
        assertTrue(provider.getManifest(share.fileId()).isEmpty());
        assertNull(provider.readChunk(share.fileId(), 0));

        service.resumeShare(share.shareId()).toCompletableFuture().join();
        assertArrayEquals(content, provider.readChunk(share.fileId(), 0));
    }

    @Test
    void registeringSamePathAgainPreservesStoppedSession(@TempDir Path shared)
        throws IOException {
        var catalog = new ShareSessionCatalog();
        var registrar = new LocalShareRegistrar(
            new ManifestBuilder(new Sha256FileHashProvider()),
            catalog
        );
        Path file = Files.writeString(shared.resolve("book.txt"), "chapter one");

        var first = registrar.getOrRegister(
            file, "book.txt", "", "application/octet-stream"
        );
        var stopped = first.stop();

        var second = registrar.getOrRegister(
            shared.resolve(".").resolve("book.txt"),
            "Учебник", "Материалы курса", "application/octet-stream"
        );

        assertEquals(stopped, second.snapshot());
        assertEquals(List.of(stopped), catalog.listShares());
    }
}