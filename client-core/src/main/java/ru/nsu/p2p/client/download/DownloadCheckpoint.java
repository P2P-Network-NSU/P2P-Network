package ru.nsu.p2p.client.download;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import ru.nsu.p2p.common.model.FileManifest;

public record DownloadCheckpoint(
    String transferId,
    FileManifest manifest,
    Path destination,
    Instant updatedAt
) {

    public DownloadCheckpoint {
        Objects.requireNonNull(transferId);
        Objects.requireNonNull(manifest);
        Objects.requireNonNull(destination);
        Objects.requireNonNull(updatedAt);
    }
}