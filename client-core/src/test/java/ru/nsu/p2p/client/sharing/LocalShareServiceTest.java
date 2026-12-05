package ru.nsu.p2p.client.sharing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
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
        when(publisher.publish(any(FileManifest.class), eq("book.txt"), eq("")))
            .thenReturn(CompletableFuture.completedFuture(null));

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

    @Test
    void failedPublicationCanBeRetriedWithTheSameLocalShare(@TempDir Path shared)
        throws IOException {
        var publisher = mock(ManifestPublisher.class);
        var service = LocalShareService.create(shared, Runnable::run, publisher);

        Path file = Files.writeString(shared.resolve("book.txt"), "chapter one");
        var request = new PublishRequest(file, "Учебник по ОС", "Материалы курса");
        var trackerFailure = new ClientOperationException(
            new OperationError(ErrorCode.TRACKER_UNAVAILABLE, "Трекер недоступен", true)
        );

        when(publisher.publish(any(FileManifest.class),
            eq(request.title()), eq(request.description())))
            .thenReturn(CompletableFuture.failedFuture(trackerFailure))
            .thenReturn(CompletableFuture.completedFuture(null));

        var failure = assertThrows(CompletionException.class,
            () -> service.publish(request).toCompletableFuture().join());
        assertSame(trackerFailure, failure.getCause());

        var sharesAfterFailure = service.listShares().toCompletableFuture().join();
        assertEquals(1, sharesAfterFailure.size());
        var original = sharesAfterFailure.getFirst();

        var published = service.publish(request).toCompletableFuture().join();

        assertEquals(original.shareId(), published.shareId());
        assertEquals(List.of(published), service.listShares().toCompletableFuture().join());
        verify(publisher, times(2)).publish(
            any(FileManifest.class), eq(request.title()), eq(request.description())
        );
    }

    @Test
    void refreshPublishesDiscoveredFileOnlyOnce(@TempDir Path shared) throws IOException {
        var publisher = mock(ManifestPublisher.class);
        var service = LocalShareService.create(shared, Runnable::run, publisher);

        Files.writeString(shared.resolve("book.txt"), "chapter one");
        when(publisher.publish(any(FileManifest.class), eq("book.txt"), eq("")))
            .thenReturn(CompletableFuture.completedFuture(null));

        var first = service.refreshShares().toCompletableFuture().join();
        var second = service.refreshShares().toCompletableFuture().join();

        assertEquals(1, first.size());
        assertEquals(first, second);

        var manifest = ArgumentCaptor.forClass(FileManifest.class);
        verify(publisher, times(1)).publish(manifest.capture(), eq("book.txt"), eq(""));
        assertEquals(first.getFirst().fileId(), manifest.getValue().fileId());
    }

    @Test
    void overlappingRefreshesPublishTheSameFileOnce(@TempDir Path shared)
        throws IOException {
        var acknowledgement = new CompletableFuture<Void>();
        var publisher = mock(ManifestPublisher.class);
        when(publisher.publish(any(FileManifest.class), eq("book.txt"), eq("")))
            .thenReturn(acknowledgement);

        var service = LocalShareService.create(shared, Runnable::run, publisher);
        Files.writeString(shared.resolve("book.txt"), "chapter one");

        var first = service.refreshShares().toCompletableFuture();
        var second = service.refreshShares().toCompletableFuture();

        assertFalse(first.isDone());
        assertFalse(second.isDone());

        acknowledgement.complete(null);

        var firstShares = first.join();
        assertEquals(1, firstShares.size());
        assertEquals(firstShares, second.join());
        verify(publisher, times(1))
            .publish(any(FileManifest.class), eq("book.txt"), eq(""));
    }

    @Test
    void refreshRetriesPublicationAfterTrackerFailure(@TempDir Path shared)
        throws IOException {
        var publisher = mock(ManifestPublisher.class);
        var service = LocalShareService.create(shared, Runnable::run, publisher);
        Files.writeString(shared.resolve("book.txt"), "chapter one");

        var trackerFailure = new ClientOperationException(
            new OperationError(ErrorCode.TRACKER_UNAVAILABLE, "Трекер недоступен", true)
        );
        when(publisher.publish(any(FileManifest.class), eq("book.txt"), eq("")))
            .thenReturn(CompletableFuture.failedFuture(trackerFailure))
            .thenReturn(CompletableFuture.completedFuture(null));

        var failure = assertThrows(CompletionException.class,
            () -> service.refreshShares().toCompletableFuture().join());
        assertSame(trackerFailure, failure.getCause());

        var localShares = service.listShares().toCompletableFuture().join();
        assertEquals(1, localShares.size());

        var afterRetry = service.refreshShares().toCompletableFuture().join();
        assertEquals(localShares, afterRetry);
        verify(publisher, times(2))
            .publish(any(FileManifest.class), eq("book.txt"), eq(""));
    }
}
