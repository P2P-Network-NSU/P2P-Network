package ru.nsu.p2p.client.file.assembler;

import java.nio.file.Path;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.file.ChunkAssemblerFactory;
import ru.nsu.p2p.common.model.FileManifest;

public final class FileAssemblerFactory implements ChunkAssemblerFactory {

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
        return new FileAssembler(manifest, tempDirectory, destinationDirectory);
    }
}