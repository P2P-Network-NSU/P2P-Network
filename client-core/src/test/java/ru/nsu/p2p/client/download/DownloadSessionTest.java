package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.protocol.ProtocolRules;

class DownloadSessionTest {

    @Test
    void advancesOnlyAfterExpectedChunkIsStored() {
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession(assembler);
        byte[] chunk = {10, 20, 30};

        var writeFailure = new ClientOperationException(
            new OperationError(ErrorCode.IO_ERROR, "Не удалось записать чанк 0", false),
            new IOException("Нет места на диске")
        );

        when(assembler.acceptChunk(0, chunk))
            .thenThrow(writeFailure)
            .thenReturn(true);

        var thrown = assertThrows(
            ClientOperationException.class,
            () -> session.acceptChunk(0, chunk)
        );
        assertSame(writeFailure, thrown);
        assertEquals(0, session.nextChunkIndex());

        session.acceptChunk(0, chunk);
        assertEquals(1, session.nextChunkIndex());
    }

    @Test
    void reportsCompletionAfterLastChunkIsStored() {
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession(assembler);
        byte[] chunk = {10, 20, 30};

        when(assembler.acceptChunk(0, chunk)).thenReturn(true);
        when(assembler.isComplete()).thenReturn(false, true);

        assertFalse(session.isComplete());

        session.acceptChunk(0, chunk);

        assertTrue(session.isComplete());
        assertEquals(1, session.nextChunkIndex());
    }

    @Test
    void finishReturnsPathChosenByAssembler() {
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession(assembler);
        Path savedFile = Path.of("downloads", "book (1).pdf");

        when(assembler.finish()).thenReturn(savedFile);

        assertEquals(savedFile, session.finish());
        verify(assembler).finish();
    }

    @Test
    void countsOnlyBytesAcceptedByAssembler() {
        var assembler = mock(ChunkAssembler.class);
        var session = new DownloadSession(assembler);

        byte[] first = new byte[Math.toIntExact(ProtocolRules.CHUNK_SIZE_BYTES)];
        byte[] tail = {10, 20, 30};
        var writeFailure = new ClientOperationException(
            new OperationError(ErrorCode.IO_ERROR, "Не удалось записать чанк", false)
        );

        when(assembler.acceptChunk(0, first)).thenReturn(true);
        when(assembler.acceptChunk(1, tail))
            .thenThrow(writeFailure)
            .thenReturn(true);

        assertEquals(0L, session.verifiedBytes());

        session.acceptChunk(0, first);
        assertEquals((long) first.length, session.verifiedBytes());

        assertThrows(ClientOperationException.class, () -> session.acceptChunk(1, tail));
        assertEquals((long) first.length, session.verifiedBytes());

        session.acceptChunk(1, tail);
        assertEquals((long) first.length + 3, session.verifiedBytes());
    }
}
