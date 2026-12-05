package ru.nsu.p2p.client.sharing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.transfer.PublishRequest;

class LocalShareServiceTest {

    @Test
    void publishReusesScannedShareAndWaitsForTracker(@TempDir Path shared)
        throws IOException {
        var acknowledgement = new CompletableFuture<Void>();
        var publisher = mock(ManifestPublisher.class);

        String title = "Учебник по ОС";
        String description = "Материалы курса";
        when(publisher.publish(any(FileManifest.class), eq(title), eq(description)))
            .thenReturn(acknowledgement);

        var service = LocalShareService.create(shared, Runnable::run, publisher);
        Path book = Files.writeString(shared.resolve("book.txt"), "chapter one");
        var scanned = service.refreshShares().toCompletableFuture().join().getFirst();

        var publication = service.publish(new PublishRequest(book, title, description))
            .toCompletableFuture();

        var sentManifest = ArgumentCaptor.forClass(FileManifest.class);
        verify(publisher).publish(sentManifest.capture(), eq(title), eq(description));
        assertEquals(scanned.fileId(), sentManifest.getValue().fileId());
        assertFalse(publication.isDone());

        var stopped = service.stopShare(scanned.shareId()).toCompletableFuture().join();
        acknowledgement.complete(null);

        assertEquals(stopped, publication.join());
        assertEquals(List.of(stopped), service.listShares().toCompletableFuture().join());
    }
}
