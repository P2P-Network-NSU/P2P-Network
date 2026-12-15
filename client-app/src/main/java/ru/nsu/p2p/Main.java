package ru.nsu.p2p;

import ru.nsu.p2p.client.core.P2PClientCore;
import ru.nsu.p2p.client.download.Http3PeerDownloadApi;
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

        try (var downloads = new Http3PeerDownloadApi()) {
            var apis = new ClientApis(core, core, core, core, core, downloads);
            P2pApplication.launchUi(args, apis, peerPort, false);
        } finally {
            core.shutdown().toCompletableFuture().join();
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
}