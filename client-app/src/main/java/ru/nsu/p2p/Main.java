package ru.nsu.p2p;

import java.nio.file.Files;
import java.nio.file.Path;
import ru.nsu.p2p.client.core.P2PClientCore;
import ru.nsu.p2p.client.download.Http3PeerDownloadApi;
import ru.nsu.p2p.client.peer.http.server.Http3PeerServer;
import ru.nsu.p2p.client.sharing.DirectorySharedFileProvider;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.demo.DemoClient;
import ru.nsu.p2p.demo.DemoMode;
import ru.nsu.p2p.ui.P2pApplication;
import ru.nsu.p2p.ui.api.ClientApis;

public final class Main {

    private static final int DEFAULT_PEER_PORT = 6881;

    private Main() {
    }

    public static void main(String[] args) {
        int peerPort = readPeerPort(args);
        var demoMode = DemoMode.fromArgs(args);

        if (demoMode.isPresent()) {
            try (var demo = new DemoClient(demoMode.get())) {
                var apis = new ClientApis(demo, demo, demo, demo, demo, demo);
                P2pApplication.launchUi(args, apis, peerPort, true);
            }
            return;
        }

        P2PClientCore core = new P2PClientCore();
        Path sharedDirectory = resolveSharedDirectory();
        try (
            var downloads = new Http3PeerDownloadApi();
            var peerServer = startPeerServer(peerPort, sharedDirectory)
        ) {
            var apis = new ClientApis(core, core, core, core, core, downloads);
            P2pApplication.launchUi(args, apis, peerPort, false);
        }
    }

    private static int readPeerPort(String[] args) {
        String prefix = "--peerPort=";
        String value = Integer.toString(DEFAULT_PEER_PORT);

        for (String arg : args) {
            if (arg.startsWith(prefix)) {
                value = arg.substring(prefix.length());
            }
        }

        try {
            int port = Integer.parseInt(value);
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException ignored) {
            // Ниже общая ошибка для неверного порта.
        }

        throw new IllegalArgumentException("--peerPort должен быть целым числом от 1 до 65535");
    }

    private static Path resolveSharedDirectory() {
        return Path.of(
            System.getProperty("user.home"),
            ".p2p-client-NSU",
            "shared"
        );
    }

    private static Http3PeerServer startPeerServer(int port, Path sharedDirectory) {
        try {
            Files.createDirectories(sharedDirectory);
            var provider = new DirectorySharedFileProvider(sharedDirectory);
            var server = new Http3PeerServer(new PeerAddress("0.0.0.0", port), provider);
            server.start().toCompletableFuture().join();
            System.out.println("[P2P] Сервер раздачи запущен на UDP-порту " + port
                + ", папка: " + sharedDirectory);
            return server;
        } catch (Exception e) {
            // Если порт занят (например, открыто второе окно на том же ПК),
            // приложение всё равно запустится в режиме скачивания.
            System.err.println("[P2P] Не удалось запустить сервер раздачи на порту "
                + port + ": " + e.getMessage());
            return null;
        }
    }
}