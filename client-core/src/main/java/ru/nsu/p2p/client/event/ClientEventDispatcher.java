package ru.nsu.p2p.client.event;

import ru.nsu.p2p.common.api.ClientEvents;
import ru.nsu.p2p.common.client.ClientStatusSnapshot;
import ru.nsu.p2p.common.event.ClientEventListener;
import ru.nsu.p2p.common.event.Subscription;
import ru.nsu.p2p.common.stream.StreamSnapshot;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

public class ClientEventDispatcher implements EventBus, ClientEvents {

    private final CopyOnWriteArrayList<ClientEventListener> listeners =
            new CopyOnWriteArrayList<>();

    @Override
    public void publishTransferUpdated(TransferSnapshot snapshot) {

    }

    @Override
    public void publishShareUpdated(ShareSnapshot snapshot) {

    }

    @Override
    public void publishStreamUpdated(StreamSnapshot snapshot) {

    }

    @Override
    public void publishClientStatusUpdated(ClientStatusSnapshot snapshot) {
        for (ClientEventListener listener : listeners) {
            try {
                listener.onClientStatusUpdated(snapshot);
            } catch (RuntimeException e) {
                System.getLogger(getClass().getName()).log(
                        System.Logger.Level.WARNING,
                        "Ошибка обработчика статуса",
                        e
                );
            }
        }
    }

    @Override
    public Subscription subscribe(ClientEventListener listener) {
        listeners.add(Objects.requireNonNull(listener));

        return () -> listeners.remove(listener);
    }
}
