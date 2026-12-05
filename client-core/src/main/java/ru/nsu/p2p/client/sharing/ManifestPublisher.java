package ru.nsu.p2p.client.sharing;

import java.util.concurrent.CompletionStage;
import ru.nsu.p2p.common.model.FileManifest;

@FunctionalInterface
public interface ManifestPublisher {
    CompletionStage<Void> publish(
        FileManifest manifest,
        String title,
        String description
    );
}