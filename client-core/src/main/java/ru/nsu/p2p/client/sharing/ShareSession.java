package ru.nsu.p2p.client.sharing;

import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.ShareState;

/**
 * Хранит состояние раздачи уже подготовленного файла.
 */
final class ShareSession {

    private final SharedFile file;
    private final String shareId;
    private ShareState state;
    private int revision;

    ShareSession(String shareId, SharedFile file) {
        if (shareId == null || shareId.isBlank() || file == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Переданы некорректные параметры в конструктор ShareSession"
            );
        }

        this.file = file;
        this.shareId = shareId;
        this.state = ShareState.SHARING;
        this.revision = 0;
    }

    synchronized ShareSnapshot resume() {
        if (state == ShareState.STOPPED) {
            state = ShareState.SHARING;
            revision++;
        }

        return snapshot();
    }

    String getShareId() {
        return shareId;
    }

    SharedFile getFile() {
        return file;
    }

    synchronized ShareState getState() {
        return state;
    }

    synchronized ShareSnapshot snapshot() {
        return new ShareSnapshot(
            shareId,
            file.manifest().fileId(),
            revision,
            file.manifest().originalName(),
            state,
            0,
            0,
            0,
            null
        );
    }

    synchronized ShareSnapshot stop() {
        if (state == ShareState.SHARING) {
            state = ShareState.STOPPED;
            revision++;
        }

        return snapshot();
    }
}
