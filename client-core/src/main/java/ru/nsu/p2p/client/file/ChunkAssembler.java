package ru.nsu.p2p.client.file;

import java.io.IOException;
import java.nio.file.Path;

public interface ChunkAssembler {

    boolean acceptChunk(int chunkIndex, byte[] data);

    int readVerifiedBytes(long offset, byte[] buffer, int maxLength);

    // long getAvailablePrefixBytes(); это на будущее для стриминга, пока не актуально.

    boolean isComplete();

    Path finish() throws IOException;

    void cancel() throws IOException;
}