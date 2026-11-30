package ru.nsu.p2p.client.sharing;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import ru.nsu.p2p.common.api.ShareApi;
import ru.nsu.p2p.common.transfer.PublishRequest;
import ru.nsu.p2p.common.transfer.ShareSnapshot;

public interface ShareService extends ShareApi {

    CompletionStage<ShareSnapshot> publish(PublishRequest request);

    CompletionStage<ShareSnapshot> stopShare(String shareId);

    CompletionStage<ShareSnapshot> resumeShare(String shareId);

    CompletionStage<List<ShareSnapshot>> listShares();

    CompletionStage<List<ShareSnapshot>> refreshShares();

    CompletionStage<ShareSnapshot> shareDownloaded(String transferId);

    Set<String> getActiveFileIds();
}