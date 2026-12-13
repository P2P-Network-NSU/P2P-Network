package ru.nsu.p2p.ui.downloads;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import ru.nsu.p2p.common.api.PeerDownloadApi;
import ru.nsu.p2p.common.api.TransferApi;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.ui.api.ApiResponses;

import java.nio.file.Path;
import java.util.regex.Pattern;

import static ru.nsu.p2p.ui.icons.SvgIconLoader.createIcon;

/**
 * Экран загрузки файлов.
 * Поддерживает прямое скачивание файла по имени и адресу пира,
 * а также отображение состояния передачи из сетевого каталога.
 */
public class DownloadsView {

    private final Parent root;

    private static final Pattern IPV4_PATTERN = Pattern.compile(
            "^((25[0-5]|(2[0-4]|1\\d|[1-9]|)\\d)\\.?\\b){4}$|^localhost$"
    );

    private final TextField nameFile;
    private final TextField peerIp;
    private final TextField peerPort;
    private final Button downloadButton;
    private final Label statusLabel;

    private final BooleanProperty downloading;

    private final PeerDownloadApi downloadApi;
    private final TransferApi transferApi;
    private final Path downloadDirectory;
    private final Label transferStatus = new Label("Получение списка загрузок…");
    private TransferSnapshot latestTransfer;

    /**
     * Создаёт экран загрузок и настраивает элементы
     * управления скачиванием файлов.
     *
     * @param downloadApi интерфейс прямого скачивания файлов у пиров
     * @param transferApi интерфейс управления передачами
     * @param downloadDirectory директория сохранения загруженных файлов
     */
    public DownloadsView(PeerDownloadApi downloadApi, TransferApi transferApi, Path downloadDirectory) {
        this.downloadApi = downloadApi;
        this.transferApi = transferApi;
        this.downloadDirectory = downloadDirectory;

        Label title = new Label("Загрузки");
        title.getStyleClass().add("screen-title");

        nameFile = new TextField();
        nameFile.setPromptText("Имя файла с указанием расширения");
        nameFile.getStyleClass().add("name-file");

        peerIp = new TextField();
        peerIp.setPromptText("Адрес пира");
        peerIp.getStyleClass().add("peer-ip");

        peerPort = new TextField();
        peerPort.setPromptText("Port пира");
        peerPort.getStyleClass().add("peer-port");

        downloadButton = new Button("Скачать");
        downloadButton.getStyleClass().add("download-file-peer");
        downloadButton.setGraphic(createIcon("/icons/download.svg"));

        statusLabel = new Label("");
        statusLabel.managedProperty().bind(
                statusLabel.textProperty().isNotEmpty()
        );

        downloading = new SimpleBooleanProperty(false);

        downloadButton.disableProperty().bind(
                downloading
                        .or(nameFile.textProperty().isEmpty())
                        .or(peerIp.textProperty().isEmpty())
                        .or(peerPort.textProperty().isEmpty())
        );

        downloadButton.setOnAction(event -> startDownload());

        VBox view = new VBox(
                title,
                new Label("Загрузка по имени файла у конкретного пользователя"),
                nameFile,
                new HBox(peerIp, new Label(" : "), peerPort),
                downloadButton,
                statusLabel,
                new Separator(),
                new Label("Загрузки из каталога"),
                transferStatus
        );
        view.getStyleClass().add("downloads-view");

        this.root = view;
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
     * Асинхронно запрашивает список передач у клиентского ядра
     * и отображает состояние первой доступной передачи.
     */
    public void refreshTransfers() {
        ApiResponses.request(transferApi::list, (transfers, error) -> {
            if (error != null) {
                transferStatus.setText("Ошибка списка загрузок. " + ApiResponses.message(error));
            } else if (!transfers.isEmpty()) {
                showTransfer(transfers.getFirst());
            } else if (latestTransfer == null) {
                transferStatus.setText("Загрузок из каталога пока нет");
            }
        });
    }

    /**
     * Обновляет сведения о передаче и рассчитывает процент загрузки
     * по количеству проверенных байтов.
     * Игнорирует устаревшие снимки той же передачи.
     *
     * @param transfer снимок состояния передачи
     */
    public void showTransfer(TransferSnapshot transfer) {
        if (latestTransfer != null && latestTransfer.transferId().equals(transfer.transferId())
                && latestTransfer.revision() > transfer.revision()) {
            return;
        }
        latestTransfer = transfer;

        long progress = transfer.totalBytes() == 0 ? 0
            : Math.round(100.0 * transfer.verifiedBytes() / transfer.totalBytes());
        transferStatus.setText(transfer.fileName() + " · " + transfer.state() + " · " + progress + "%");
    }

    /**
     * Проверяет введённое имя файла, адрес и порт пира,
     * после чего запускает асинхронное скачивание файла.
     */
    private void startDownload() {
        String file = nameFile.getText().trim();
        String ip = peerIp.getText().trim();

        if (file.isEmpty() || ip.isEmpty()) {
            statusLabel.setText("Введите имя файла и адрес пира");
            return;
        }

        if (!IPV4_PATTERN.matcher(ip).matches()) {
            statusLabel.setText("Некорректный формат IP-адреса");
            return;
        }

        int port;
        try {
            port = Integer.parseInt(peerPort.getText().trim());
        } catch (NumberFormatException e) {
            statusLabel.setText("Порт должен быть целым числом от 1 до 65535");
            return;
        }

        if (port < 1 || port > 65535) {
            statusLabel.setText("Порт должен быть от 1 до 65535");
            return;
        }

        PeerAddress peer = new PeerAddress(ip, port);
        downloading.set(true);
        statusLabel.setText("Скачивается " + file + " с " + ip + ":" + port + "…");

        ApiResponses.request(() -> downloadApi.download(peer, file, downloadDirectory), this::finishDownload);
    }

    /**
     * Восстанавливает доступность элементов управления
     * и отображает результат скачивания.
     *
     * @param savedPath путь к сохранённому файлу при успешной загрузке
     * @param error причина ошибки или {@code null} при успешной загрузке
     */
    private void finishDownload(Path savedPath, Throwable error) {
        downloading.set(false);

        if (error == null) {
            statusLabel.setText("Файл сохранён: " + savedPath);
            return;
        }

        String message = error.getMessage();
        if (error instanceof ClientOperationException operation) {
            message = switch (operation.getError().code()) {
                case NOT_FOUND -> "Файл не найден у пира";
                case CONNECTION_TIMEOUT -> "Пир недоступен";
                case TARGET_EXISTS -> "Такой файл уже есть в папке загрузок";
                default -> operation.getMessage();
            };
        }

        statusLabel.setText(message == null
                ? "Не удалось скачать файл"
                : "Ошибка загрузки: " + message);
    }
}