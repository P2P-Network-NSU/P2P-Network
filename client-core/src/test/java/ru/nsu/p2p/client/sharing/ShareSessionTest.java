package ru.nsu.p2p.client.sharing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.ShareState;

class ShareSessionTest {

    @Test
    void stopsActiveShare() {
        SharedFile file = sampleFile();

        ShareSession session = new ShareSession("share-1", file);

        assertEquals(ShareState.SHARING, session.getState());

        session.stop();
        assertEquals(ShareState.STOPPED, session.getState());

        assertEquals("share-1", session.getShareId());
        assertSame(file, session.getFile());
    }

    @Test
    void resumesStoppedShare() {
        SharedFile file = sampleFile();
        ShareSession session = new ShareSession("share-1", file);
        session.stop();
        assertEquals(ShareState.STOPPED, session.getState());

        session.resume();

        assertEquals(ShareState.SHARING, session.getState());
        assertEquals("share-1", session.getShareId());
        assertSame(file, session.getFile());
    }

    @Test
    void resumingActiveShareKeepsItActive() {
        ShareSession session = new ShareSession("share-1", sampleFile());

        session.resume();

        assertEquals(ShareState.SHARING, session.getState());
    }

    @Test
    void snapshotDescribesThePreparedFileAndKeepsItsOriginalState() {
        SharedFile file = sampleFile();
        ShareSession session = new ShareSession("share-1", file);

        ShareSnapshot before = session.snapshot();
        session.stop();
        ShareSnapshot after = session.snapshot();

        assertEquals("share-1", before.shareId());
        assertEquals(file.manifest().fileId(), before.fileId());
        assertEquals(file.manifest().originalName(), before.fileName());
        assertEquals(ShareState.SHARING, before.state());
        assertEquals(0, before.revision());

        assertEquals(ShareState.STOPPED, after.state());
        assertEquals(1, after.revision());
    }

    @Test
    void revisionChangesOnlyWhenShareStateChanges() {
        ShareSession session = new ShareSession("share-1", sampleFile());

        session.resume();
        assertEquals(0, session.snapshot().revision());

        session.stop();
        session.stop();
        assertEquals(1, session.snapshot().revision());

        session.resume();
        session.resume();
        ShareSnapshot resumed = session.snapshot();
        assertEquals(ShareState.SHARING, resumed.state());
        assertEquals(2, resumed.revision());
    }

    @Test
    void stopReturnsSnapshotOfItsOwnTransition() {
        ShareSession session = new ShareSession("share-1", sampleFile());

        ShareSnapshot stopped = session.stop();
        ShareSnapshot stoppedAgain = session.stop();
        session.resume();

        assertEquals("share-1", stopped.shareId());
        assertEquals(ShareState.STOPPED, stopped.state());
        assertEquals(1, stopped.revision());
        assertEquals(stopped, stoppedAgain);
        assertEquals(ShareState.SHARING, session.getState());
    }

    @Test
    void resumeReturnsSnapshotOfItsOwnTransition() {
        ShareSession session = new ShareSession("share-1", sampleFile());
        session.stop();

        ShareSnapshot resumed = session.resume();
        ShareSnapshot resumedAgain = session.resume();
        session.stop();

        assertEquals(ShareState.SHARING, resumed.state());
        assertEquals(2, resumed.revision());
        assertEquals(resumed, resumedAgain);
        assertEquals(ShareState.STOPPED, session.getState());
    }

    private static SharedFile sampleFile() {
        String hash = "ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb";
        FileManifest manifest = new FileManifest(
            hash, "a.txt", 1, ProtocolRules.CHUNK_SIZE_BYTES, List.of(hash), "text/plain"
        );
        return new SharedFile(manifest, Path.of("shared", "a.txt"), "a.txt", "");
    }
}
