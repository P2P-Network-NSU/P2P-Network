package ru.nsu.p2p.client.file;

import java.io.IOException;
import java.nio.file.Path;

public interface ChunkAssembler extends AutoCloseable {

    boolean acceptChunk(int chunkIndex, byte[] data);

    int readVerifiedBytes(long offset, byte[] buffer, int maxLength);

    // long getAvailablePrefixBytes(); это на будущее для стриминга, пока не актуально.

    boolean isComplete();

    Path finish();

    void cancel();

    /**
     * Освобождает файловые ресурсы, сохраняя подтверждённые чанки
     * для последующего открытия сборщика. Повторный вызов безопасен.
     */
    @Override
    void close();
}