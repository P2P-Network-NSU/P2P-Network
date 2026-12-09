package ru.nsu.p2p.client.file.assembler;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.file.ChunkAssemblerFactory;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.utils.HashUtils;

class FileAssemblerFactoryTest {

    @Test
    void createsAssemblerThatSavesToRequestedDirectory(@TempDir Path root)
        throws IOException {
        Path temp = Files.createDirectory(root.resolve("temp"));
        Path destination = Files.createDirectory(root.resolve("downloads"));

        byte[] content = {10, 20, 30};
        String hash = HashUtils.computeSha256(content);
        var manifest = new FileManifest(
            hash, "book.bin", content.length, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of(hash), "application/octet-stream"
        );

        ChunkAssemblerFactory factory = new FileAssemblerFactory(temp);
        ChunkAssembler assembler = factory.create(manifest, destination);
        try {
            assembler.acceptChunk(0, content);
            Path savedFile = assembler.finish();

            assertTrue(Files.isSameFile(destination, savedFile.getParent()));
            assertArrayEquals(content, Files.readAllBytes(savedFile));
            assertArrayEquals(content, Files.readAllBytes(savedFile));
        } finally {
            assembler.cancel();
        }
    }
}
