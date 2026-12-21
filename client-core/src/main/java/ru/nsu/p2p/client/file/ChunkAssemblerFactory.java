package ru.nsu.p2p.client.file;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import ru.nsu.p2p.common.model.FileManifest;

public interface ChunkAssemblerFactory {

    ChunkAssembler create(FileManifest manifest, Path destination) throws IOException;

    default List<String> savedFileIds() throws IOException {
        return List.of();
    }

    default ChunkAssembler resume(FileManifest manifest, Path destination) throws IOException {
        throw new UnsupportedOperationException("Сборщик не поддерживает восстановление");
    }

    /**
     * Возвращает идентификаторы загрузок, активных
     * перед предыдущим завершением работы клиента.
     */
    default Set<String> takeActiveFileIds() throws IOException {
        return Set.of();
    }

    /**
     * Сохраняет идентификаторы активных загрузок.
     */
    default void saveActiveFileIds(Set<String> ids) throws IOException {
    }
}