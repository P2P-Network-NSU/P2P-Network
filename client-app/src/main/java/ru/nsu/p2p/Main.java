package ru.nsu.p2p;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import ru.nsu.p2p.client.core.P2PClientCore;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.demo.DemoClient;
import ru.nsu.p2p.demo.DemoMode;
import ru.nsu.p2p.ui.P2pApplication;
import ru.nsu.p2p.ui.api.ClientApis;

public final class Main {

    private static final String DEFAULT_TRACKER_HOST = "tracker.home.arpa";
    private static final int DEFAULT_TRACKER_PORT = 45500;
    private static final int DEFAULT_PEER_PORT = 6881;

    private Main() {
    }

    public static void main(String[] args) {
        var demoMode = DemoMode.fromArgs(args);

        var tracker = new PeerAddress(
                option(args, "trackerHost", DEFAULT_TRACKER_HOST),
                readPort(args, "trackerPort", DEFAULT_TRACKER_PORT)
        );

        String peerHost = option(
                args, "peerHost",
                demoMode.isPresent() ? "localhost" : null
        );

        int peerPort = readPort(args, "peerPort", DEFAULT_PEER_PORT);

        Supplier<CompletionStage<PeerAddress>> resolvePeer = () ->
                CompletableFuture.supplyAsync(() -> {
                    try {
                        String host = peerHost != null
                                ? peerHost
                                : detectPeerHost(tracker);

                        return new PeerAddress(host, peerPort);
                    } catch (IOException error) {
                        throw new CompletionException(error);
                    }
                }, Thread::startVirtualThread);

        if (demoMode.isPresent()) {
            try (var demo = new DemoClient(demoMode.get())) {
                var apis = new ClientApis(demo, demo, demo, demo, demo);
                P2pApplication.launchUi(args, apis, tracker, resolvePeer, true);
            }
            return;
        }

        P2PClientCore core = new P2PClientCore();

        try {
            var apis = new ClientApis(core, core, core, core, core);
            P2pApplication.launchUi(args, apis, tracker, resolvePeer, false);
        } finally {
            core.shutdown().toCompletableFuture().join();
        }
    }

    private static String detectPeerHost(PeerAddress tracker) throws IOException {
        for (var ip : InetAddress.getAllByName(tracker.host())) {
            if (!(ip instanceof Inet4Address)) {
                continue;
            }

            try (var socket = new DatagramSocket()) {
                socket.connect(new InetSocketAddress(ip, tracker.port()));

                var local = socket.getLocalAddress();

                if (local instanceof Inet4Address && !local.isAnyLocalAddress()) {
                    return local.getHostAddress();
                }
            }
        }

        throw new IOException(
                "Не удалось определить IPv4 для " + tracker.host()
        );
    }

    private static String option(String[] args, String key, String fallback) {
        String prefix = "--" + key + "=";

        for (String arg : args) {
            if (arg.startsWith(prefix)) {
                return arg.substring(prefix.length());
            }
        }

        return fallback;
    }

    private static int readPort(String[] args, String key, int fallback) {
        String value = option(args, key, null);

        if (value == null) {
            return fallback;
        }

        try {
            int port = Integer.parseInt(value);

            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException ignored) {
            // Для неверного формата и диапазона сообщение общее.
        }

        throw new IllegalArgumentException(
                "--" + key + " должен быть числом от 1 до 65535"
        );
    }
}