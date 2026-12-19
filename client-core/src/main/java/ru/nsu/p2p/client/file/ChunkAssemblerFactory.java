package ru.nsu.p2p.client.file;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import ru.nsu.p2p.common.model.FileManifest;

public interface ChunkAssemblerFactory {

    ChunkAssembler create(FileManifest manifest, Path destination) throws IOException;

    default List<String> savedFileIds() throws IOException {
        return List.of();
    }

    default ChunkAssembler resume(FileManifest manifest, Path destination) throws IOException {
        throw new UnsupportedOperationException("Сборщик не поддерживает восстановление");
    }
}