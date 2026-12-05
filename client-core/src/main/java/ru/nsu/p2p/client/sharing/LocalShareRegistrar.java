package ru.nsu.p2p.client.sharing;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.manifest.ManifestBuilder;
import ru.nsu.p2p.common.model.FileManifest;

final class LocalShareRegistrar {

    private final ManifestBuilder builder;
    private final ShareSessionCatalog catalog;
    private final Map<Path, ShareSession> sessionsByPath;

    LocalShareRegistrar(ManifestBuilder builder, ShareSessionCatalog catalog) {
        if (builder == null || catalog == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Некорректные аргументы в конструкторе LocalShareRegistrar"
            );
        }

        this.builder = builder;
        this.catalog = catalog;
        this.sessionsByPath = new HashMap<>();
    }

    ShareSession getOrRegister(Path sharedFile, String title, String description, String mediaType) {
        if (sharedFile == null) {
            throw ClientOperationExceptions.createInvalidArgumentException("Невалидный путь к файлу");
        }

        Path path = sharedFile.toAbsolutePath().normalize();
        ShareSession existing = sessionsByPath.get(path);
        if (existing != null) {
            return existing;
        }

        FileManifest manifest = builder.build(path, mediaType);
        SharedFile file = new SharedFile(manifest, path, title, description);
        ShareSession session = new ShareSession(UUID.randomUUID().toString(), file);

        catalog.register(session);
        sessionsByPath.put(path, session);
        return session;
    }
}
