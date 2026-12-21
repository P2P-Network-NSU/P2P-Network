package ru.nsu.p2p.ui.downloads;

import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ru.nsu.p2p.common.api.TransferApi;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.ui.api.ApiResponses;
import javafx.scene.control.Tooltip;
import javafx.scene.control.OverrunStyle;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static ru.nsu.p2p.ui.icons.SvgIconLoader.createIcon;

/**
 * Запускает загрузки из каталога и обновляет таблицу передач.
 */
public class DownloadsView {

    private final Parent root;

    private final TransferApi transferApi;
    private final Path downloadDirectory;
    private final TransfersPane transfers;
    private boolean refreshing;

    /**
     * Создаёт экран загрузок и настраивает элементы
     * управления скачиванием файлов.
     *
     * @param transferApi интерфейс управления передачами
     * @param downloadDirectory директория сохранения загруженных файлов
     */
    public DownloadsView(TransferApi transferApi, Path downloadDirectory) {
        this.transferApi = transferApi;
        this.downloadDirectory = downloadDirectory;
        this.transfers = new TransfersPane(
                transferApi,
                downloadDirectory
        );

        Label title = new Label("Загрузки");
        title.getStyleClass().add("screen-title");

        Label folder = new Label("Папка: " + downloadDirectory);
        folder.getStyleClass().add("folder-path");
        folder.setMinWidth(0);
        folder.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        folder.setTooltip(new Tooltip(folder.getText()));

        Button openFolderButton = new Button(
                "Открыть папку",
                createIcon("/icons/folder.svg")
        );

        openFolderButton.setOnAction(event ->
                TransfersPane.openDirectory(
                        downloadDirectory,
                        openFolderButton
                )
        );

        Button refreshButton = new Button(
                "Обновить",
                createIcon("/icons/refresh.svg")
        );

        refreshButton.setOnAction(event -> refreshTransfers());

        HBox fileActions = new HBox(
                openFolderButton,
                refreshButton
        );

        fileActions.getStyleClass().add("file-actions");

        VBox.setVgrow(transfers, Priority.ALWAYS);

        VBox view = new VBox(
                title,
                folder,
                fileActions,
                transfers
        );

        view.getStyleClass().add("downloads-view");

        ScrollPane scroll = new ScrollPane(view);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.getStyleClass().add("downloads-scroll");

        this.root = scroll;
    }

    /**
     * Возвращает корневой элемент экрана загрузок.
     *
     * @return корневой элемент интерфейса
     */
    public Parent getView() {
        return root;
    }

    /**
     * Запускает скачивание файла из сетевого каталога.
     * Если файл уже скачивается, возвращает существующую передачу.
     *
     * @param fileId идентификатор файла
     * @return снимок состояния передачи
     */
    public CompletionStage<TransferSnapshot> startCatalogDownload(String fileId) {
        return transferApi.list().thenCompose(transfers -> {
            for (TransferSnapshot transfer : transfers) {
                if (fileId.equals(transfer.fileId()) && isActive(transfer)) {
                    return CompletableFuture.completedFuture(transfer);
                }
            }

            return transferApi.start(
                    new DownloadRequest(fileId, downloadDirectory.toString())
            );
        });
    }

    private static boolean isActive(TransferSnapshot transfer) {
        return switch (transfer.state()) {
            case COMPLETED, FAILED, CANCELLED -> false;
            default -> true;
        };
    }

    /**
     * Выбирает загрузку, открытую из каталога.
     *
     * @param transfer новая или уже активная передача
     */
    public void trackTransfer(TransferSnapshot transfer) {
        transfers.selectTransfer(transfer);
    }

    /** Запрашивает список загрузок. Одновременно выполняется не более одного запроса. */
    public void refreshTransfers() {
        if (refreshing) {
            return;
        }

        refreshing = true;
        ApiResponses.request(transferApi::list, (list, error) -> {
            refreshing = false;
            if (error != null) {
                transfers.showRefreshError(ApiResponses.message(error));
                return;
            }
            transfers.updateAll(list);
        });
    }

    /**
     * Обрабатывает событие ядра без переключения выбранной пользователем строки.
     *
     * @param transfer снимок передачи, полученный в потоке JavaFX
     */
    public void showTransfer(TransferSnapshot transfer) {
        transfers.updateTransfer(transfer);
    }
}
