package ru.nsu.p2p.common.stream;

import java.util.Objects;

/**
 * Метаданные медиапотока.
 * Используются локальным HTTP-сервером для формирования правильных HTTP-заголовков
 * (Content-Length, Content-Type, Accept-Ranges), чтобы JavaFX плеер понимал, с чем работает.
 */
public record MediaDescriptor(
    String transferId,
    String fileId,
    String fileName,
    long sizeBytes,
    String mediaType
) {

    public MediaDescriptor {
        Objects.requireNonNull(transferId);
        Objects.requireNonNull(fileId);
        Objects.requireNonNull(fileName);
        Objects.requireNonNull(mediaType);
    }
}
