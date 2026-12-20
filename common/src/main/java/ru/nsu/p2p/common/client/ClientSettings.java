package ru.nsu.p2p.common.client;

import java.nio.file.Path;
import java.util.Objects;
import ru.nsu.p2p.common.model.PeerAddress;

/**
 * Конфигурация сетевого ядра клиента.
 * Передается в ядро при запуске через {@link ru.nsu.p2p.common.api.ClientLifecycle#start(ClientSettings)}.
 * Объект неизменяем, что гарантирует потокобезопасность настроек во время работы приложения.
 *
 * @param trackerAddress         Сетевой адрес центрального Трекера (IP и порт).
 * @param advertisedPeerAddress  Публичный адрес ЭТОГО клиента, который будет отправлен Трекеру.
 *                               Именно по этому адресу другие пиры будут пытаться к нам подключиться.
 *                               (Может отличаться от локального адреса, если используется NAT или проброс портов).
 * @param peerId                 Уникальный идентификатор этого клиента (например, сгенерированный UUID).
 *                               Должен сохраняться между перезапусками приложения.
 * @param cacheDirectory         Абсолютный путь к папке на диске, куда будут сохраняться скачиваемые чанки и файлы.
 * @param sharedDirectory        Абсолютный путь к каталогу файлов, доступных для раздачи
 * @param connectTimeoutMs       Тайм-аут в миллисекундах на установление сетевого соединения.
 * @param trackerReadTimeOutMs   Тайм-аут (в миллисекундах) на чтение ответа с сервера.
 * @param chunkTimeoutMs         Тайм-аут (в миллисекундах) на ожидание ответа (ChunkPayloadMessage) от пира
 *                               после отправки запроса (ChunkRequestMessage). Если пир не ответил,
 *                               чанк запрашивается у другого узла.
 * @param peerRefreshIntervalSec Положительный интервал в секундах между
 *                               проверками загрузок, ожидающих появления пиров.
 * @param autoResumeDownloads автоматически продолжать активные загрузки
 *                            после перезапуска клиента
 */
public record ClientSettings(
    PeerAddress trackerAddress,
    PeerAddress advertisedPeerAddress,
    String peerId,
    Path cacheDirectory,
    Path sharedDirectory,
    int connectTimeoutMs,
    int trackerReadTimeOutMs,
    int chunkTimeoutMs,
    int peerRefreshIntervalSec,
    boolean autoResumeDownloads
) {

    public ClientSettings(
            PeerAddress trackerAddress,
            PeerAddress advertisedPeerAddress,
            String peerId,
            Path cacheDirectory,
            Path sharedDirectory,
            int connectTimeoutMs,
            int trackerReadTimeOutMs,
            int chunkTimeoutMs,
            int peerRefreshIntervalSec
    ) {
        this(
                trackerAddress,
                advertisedPeerAddress,
                peerId,
                cacheDirectory,
                sharedDirectory,
                connectTimeoutMs,
                trackerReadTimeOutMs,
                chunkTimeoutMs,
                peerRefreshIntervalSec,
                false
        );
    }

    public ClientSettings {
        Objects.requireNonNull(trackerAddress);
        Objects.requireNonNull(advertisedPeerAddress);
        Objects.requireNonNull(peerId);
        Objects.requireNonNull(cacheDirectory);
        Objects.requireNonNull(sharedDirectory);
    }
}
