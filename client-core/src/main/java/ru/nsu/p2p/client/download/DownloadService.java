package ru.nsu.p2p.client.download;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import ru.nsu.p2p.common.api.TransferApi;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;

public interface DownloadService extends TransferApi {

    void prioritizeOffset(String transferId, long byteOffset);

    /**
     * Закрывает сборщики всех сессий, сохраняя подтверждённые чанки.
     * Вызывается после завершения подготовки сессий и фоновых скачиваний.
     */
    void closeSessions();

    void stopAcceptingDownloads();
}