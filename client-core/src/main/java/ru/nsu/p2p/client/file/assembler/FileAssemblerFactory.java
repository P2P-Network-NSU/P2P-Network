package ru.nsu.p2p.client.file.assembler;

import java.nio.file.Path;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.file.ChunkAssemblerFactory;
import ru.nsu.p2p.common.model.FileManifest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import ru.nsu.p2p.common.utils.HashUtils;
import java.util.Set;
import java.nio.file.StandardCopyOption;

public final class FileAssemblerFactory implements ChunkAssemblerFactory {

    private static final String ACTIVE_DOWNLOADS = "active-downloads.txt";

    private final Path tempDirectory;

    public FileAssemblerFactory(Path tempDirectory) {
        if (tempDirectory == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Не указан каталог временных файлов"
            );
        }
        this.tempDirectory = tempDirectory;
    }

    @Override
    public ChunkAssembler create(FileManifest manifest, Path destinationDirectory) {
        return new FileAssembler(manifest, tempDirectory, destinationDirectory,
                FileAssembler.Mode.DOWNLOAD);
    }

    @Override
    public List<String> savedFileIds() throws IOException {
        if (Files.notExists(tempDirectory)) {
            return List.of();
        }
        try (var files = Files.list(tempDirectory)) {
            return files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(".state"))
                    .map(name -> name.substring(0, name.length() - ".state".length()))
                    .filter(HashUtils::isValidHash)
                    .filter(id -> Files.isRegularFile(
                            tempDirectory.resolve(id + ".part"), LinkOption.NOFOLLOW_LINKS))
                    .toList();
        }
    }

    @Override
    public ChunkAssembler resume(FileManifest manifest, Path destination) {
        return new FileAssembler(manifest, tempDirectory, destination,
                FileAssembler.Mode.RECOVER);
    }

    @Override
    public Set<String> takeActiveFileIds() throws IOException {
        Path file = tempDirectory.resolve(ACTIVE_DOWNLOADS);

        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return Set.of();
        }

        Set<String> ids = Set.copyOf(Files.readAllLines(file));

        Files.delete(file);

        return ids;
    }

    @Override
    public void saveActiveFileIds(Set<String> ids) throws IOException {
        Path file = tempDirectory.resolve(ACTIVE_DOWNLOADS);

        if (ids.isEmpty()) {
            Files.deleteIfExists(file);
            return;
        }

        Path next = Files.createTempFile(
                tempDirectory, "active-", ".tmp"
        );

        try {
            Files.write(next, ids);

            Files.move(
                    next,
                    file,
                    StandardCopyOption.REPLACE_EXISTING
            );
        } finally {
            Files.deleteIfExists(next);
        }
    }
}