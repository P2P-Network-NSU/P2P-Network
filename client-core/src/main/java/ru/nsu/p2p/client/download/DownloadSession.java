package ru.nsu.p2p.client.download;

import java.nio.file.Path;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.ChunkAssembler;

final class DownloadSession {

    private final ChunkAssembler assembler;
    private int nextChunkIndex = 0;

    DownloadSession(ChunkAssembler assembler) {
        if (assembler == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Невалидные параметры в конструкторе сессии загрузки"
            );
        }

        this.assembler = assembler;
    }

    synchronized int nextChunkIndex() {
        return nextChunkIndex;
    }

    synchronized void acceptChunk(int index, byte[] data) {
        if (index != nextChunkIndex) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Ожидался чанк " + nextChunkIndex + ", получен " + index
            );
        }

        if (!assembler.acceptChunk(index, data)) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Чанк " + index + " уже сохранён сборщиком"
            );
        }

        nextChunkIndex++;
    }

    synchronized boolean isComplete() {
        return assembler.isComplete();
    }

    synchronized Path finish() {
        return assembler.finish();
    }
}
