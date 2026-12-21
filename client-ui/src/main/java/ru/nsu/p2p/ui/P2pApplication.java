package ru.nsu.p2p.ui;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.geometry.Orientation;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.*;
import javafx.scene.shape.Circle;
import javafx.scene.text.Font;
import javafx.stage.Stage;
import javafx.util.Duration;
import ru.nsu.p2p.common.client.ClientSettings;
import ru.nsu.p2p.common.client.ClientStatusSnapshot;
import ru.nsu.p2p.common.client.ConnectionState;
import ru.nsu.p2p.common.event.ClientEventListener;
import ru.nsu.p2p.common.event.Subscription;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.stream.StreamSnapshot;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.ui.api.ApiResponses;
import ru.nsu.p2p.ui.api.ClientApis;
import ru.nsu.p2p.ui.catalog.CatalogView;
import ru.nsu.p2p.ui.downloads.DownloadsView;
import ru.nsu.p2p.ui.files.MyFilesView;
import ru.nsu.p2p.ui.files.SharedFilesService;
import ru.nsu.p2p.ui.format.DataSizeFormatters;
import ru.nsu.p2p.ui.settings.SettingsView;
import ru.nsu.p2p.ui.stream.StreamView;
import ru.nsu.p2p.ui.settings.CatalogSettingsStore;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import ru.nsu.p2p.ui.settings.AppearancePane;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Tooltip;
import ru.nsu.p2p.ui.settings.DownloadSettingsStore;
import java.net.UnknownHostException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import javafx.scene.image.Image;
import static ru.nsu.p2p.ui.icons.SvgIconLoader.createIcon;

// Stage - Окно
// Scene - Содержимое окна
// Label - Надпись
// Button - Кнопочка
// VBox - Контейнер для вертикального размещения элементов
// BorderPane - окно с областями top, left, right, center, bottom
// ListView - элемент интерфейса со списком строк
// TableView - таблица

/**
 * Главное JavaFX-приложение P2P-клиента.
 * Отвечает за создание основного окна, навигацию между разделами,
 * инициализацию клиента и обработку событий клиентского ядра.
 */
public final class P2pApplication extends Application {

    private static final double MIN_WINDOW_WIDTH = 600;
    private static final double MIN_WINDOW_HEIGHT = 400;

    private static final double DEFAULT_WINDOW_WIDTH = 1280;
    private static final double DEFAULT_WINDOW_HEIGHT = 720;

    private static final double SIDEBAR_SPACING = 10;

    private static final double FONT_LOAD_SIZE = 14;
    private static final double TRACKER_DOT_RADIUS = 5;

    private static ClientApis apis;
    private static PeerAddress trackerAddress;
    private static Supplier<CompletionStage<PeerAddress>> resolvePeer;
    private static boolean demoMode;

    private DownloadSettingsStore downloadSettings;

    /**
     * Запускает графический интерфейс клиентского приложения.
     *
     * @param args аргументы командной строки
     * @param apis интерфейсы клиентского ядра
     * @param trackerAddress адрес трекера
     * @param resolvePeer операция определения адреса локального пира
     * @param demoMode признак демонстрационного режима
     */
    public static void launchUi(
            String[] args,
            ClientApis apis,
            PeerAddress trackerAddress,
            Supplier<CompletionStage<PeerAddress>> resolvePeer,
            boolean demoMode
    ) {
        P2pApplication.apis = apis;
        P2pApplication.trackerAddress = trackerAddress;
        P2pApplication.resolvePeer = resolvePeer;
        P2pApplication.demoMode = demoMode;

        Application.launch(P2pApplication.class, args);
    }

    private Label trackerStatusLabel;
    private Circle trackerStatusDot;
    private Label ipAddressLabel;
    private Label downloadSpeedLabel;
    private Label uploadSpeedLabel;

    private final ExecutorService fileExecutor =
            Executors.newSingleThreadExecutor();

    private Hyperlink retryLink;

    private boolean connecting;

    private final BooleanProperty clientReady =
            new SimpleBooleanProperty(false);
    private Subscription eventsSubscription;
    private int statusRevision = -1;
    private boolean stopping;

    /**
     * Инициализирует рабочие директории, настройки клиента
     * и компоненты графического интерфейса.
     * Запускает клиентское ядро и подписывается на его события.
     *
     * @param stage главное окно приложения
     */
    @Override
    public void start(Stage stage) {
        System.setProperty("prism.lcdtext", "false");
        loadFont("/fonts/Nunito-Regular.ttf");
        loadFont("/fonts/Nunito-Bold.ttf");

        var args = getParameters().getNamed();
        ClientDirectories directories;
        String peerId;

        try {
            Path clientDirectory = Path.of(System.getProperty("user.home"), ".p2p-client-NSU");

            String profile = args.get("profile");

            if (profile != null) {
                if (!profile.matches("[a-zA-Z0-9_-]{1,32}")) {
                    throw new IllegalArgumentException(
                            "Некорректное имя профиля"
                    );
                }

                clientDirectory = clientDirectory
                        .resolve("profiles")
                        .resolve("peer-" + profile);
            }

            if (demoMode) {
                clientDirectory = clientDirectory.resolve("demo");
            }

            directories = prepareDirectories(clientDirectory);
            peerId = loadOrCreatePeerId(directories.settings());
        } catch (IOException | IllegalArgumentException error) {
            showStartupError(stage, error.getMessage());
            return;
        }

        SharedFilesService sharedFilesService = new SharedFilesService(
                directories.shared(),
                directories.temp()
        );

        // Главное окно
        BorderPane root = new BorderPane();

        Region wallpaper = new Region();
        wallpaper.setMouseTransparent(true);

        StackPane window = new StackPane(wallpaper, root);

        // Окно с каталогом сети
        CatalogSettingsStore settingsStore =
                new CatalogSettingsStore(directories.settings());

        CatalogView catalogScreen = new CatalogView(
                apis.catalog(),
                settingsStore::current
        );

        DownloadsView downloadsScreen = new DownloadsView(
                apis.transfers(),
                directories.downloads()
        );
        Timeline timer = new Timeline(
                new KeyFrame(
                        Duration.millis(500),
                        event -> downloadsScreen.refreshTransfers()
                )
        );

        timer.setCycleCount(Animation.INDEFINITE);

        downloadsScreen.getView().sceneProperty().addListener(
                (observable, oldScene, newScene) -> {
                    if (newScene == null) {
                        timer.stop();
                    } else {
                        timer.playFromStart();
                    }
                }
        );

        stage.setOnHidden(event -> timer.stop());

        // Окно с файлами пользователя
        MyFilesView myFilesScreen =
                new MyFilesView(stage, sharedFilesService, fileExecutor, apis.shares());

        stage.setOnCloseRequest(event -> {
            if (myFilesScreen.isFileOperationRunning()) {
                event.consume();
                Alert alert = new Alert(
                        Alert.AlertType.INFORMATION,
                        "Дождитесь завершения файловой операции."
                );
                alert.initOwner(stage);
                alert.show();
            }
        });

        Parent myFilesView = myFilesScreen.getView();

        // Окно со стримом
        Parent streamView = new StreamView().getView();

        // Окно с настройками
        AppearancePane appearancePane = new AppearancePane(
                window,
                wallpaper,
                directories.settings()
        );

        downloadSettings = new DownloadSettingsStore(
                directories.settings()
        );

        Parent settingsView = new SettingsView(
                settingsStore,
                appearancePane,
                downloadSettings
        ).getView();

        // Левое меню с кнопками
        Parent leftMenuWithButtons = createLeftMenuWithButtons(
                root,
                myFilesView,
                catalogScreen,
                downloadsScreen,
                streamView,
                settingsView
        );

        leftMenuWithButtons.getStyleClass().add("left-menu");

        // BorderPane для расположения элементов
        root.setCenter(myFilesView);
        root.setLeft(leftMenuWithButtons);
        root.setBottom(createStatusBar());

        // Текущая сцена
        Scene scene = new Scene(
                window,
                DEFAULT_WINDOW_WIDTH,
                DEFAULT_WINDOW_HEIGHT
        );

        var stylesheet = P2pApplication.class.getResource("/styles/app.css");

        if (stylesheet == null) {
            throw new IllegalStateException("Не найден /styles/app.css");
        }

        scene.getStylesheets().add(stylesheet.toExternalForm());

        String windowTitle = demoMode
                ? "P2P Network — деморежим"
                : "P2P Network";

        if (args.containsKey("profile")) {
            windowTitle += " — " + args.get("profile");
        }

        stage.setTitle(windowTitle);
        stage.setScene(scene);
        stage.setMinWidth(MIN_WINDOW_WIDTH);
        stage.setMinHeight(MIN_WINDOW_HEIGHT);

        loadApplicationIcons(stage);

        // Показ окна
        stage.show();

        subscribeToEvents(downloadsScreen, myFilesScreen);
        Runnable connect = () -> connect(
                stage,
                directories,
                peerId,
                myFilesScreen,
                downloadsScreen
        );

        retryLink.setOnAction(event -> connect.run());

        connect.run();
    }

    /**
     * Выполняет попытку подключения клиента к трекеру.
     * При ошибке предоставляет возможность повторного подключения.
     */
    private void connect(
            Stage stage,
            ClientDirectories directories,
            String peerId,
            MyFilesView myFilesScreen,
            DownloadsView downloadsScreen
    ) {
        if (stopping || connecting || clientReady.get()) {
            return;
        }

        connecting = true;
        retryLink.setVisible(false);
        trackerStatusLabel.setTooltip(null);

        showTrackerStatus(ConnectionState.CONNECTING);

        if (!demoMode) {
            ipAddressLabel.setText("Мой адрес: —");
        }

        ApiResponses.request(
                () -> resolvePeer.get().thenComposeAsync(
                        peer -> startCore(peer, directories, peerId),
                        ApiResponses.FX_THREAD
                ),
                (snapshot, error) -> {
                    connecting = false;

                    if (stopping) {
                        return;
                    }

                    if (error != null) {
                        showTrackerStatus(ConnectionState.OFFLINE);

                        String reason = ApiResponses.message(error);

                        if (error instanceof UnknownHostException) {
                            trackerStatusLabel.setText(
                                    "Адрес трекера не найден"
                            );

                            reason = "Проверьте DNS или запись для "
                                    + trackerAddress.host()
                                    + " в файле hosts.";
                        }

                        trackerStatusLabel.setTooltip(new Tooltip(reason));
                        retryLink.setVisible(true);
                        return;
                    }

                    clientReady.set(true);

                    showClientStatus(snapshot, myFilesScreen);
                    downloadsScreen.refreshTransfers();

                    if (!demoMode && !snapshot.peerServerRunning()) {
                        Alert alert = new Alert(Alert.AlertType.WARNING);
                        alert.initOwner(stage);
                        alert.setHeaderText("Пир-сервер недоступен");

                        alert.setContentText(
                                snapshot.lastError() != null
                                        ? snapshot.lastError().message()
                                        : "Скачивание доступно, раздача файлов отключена."
                        );

                        alert.show();
                    }
                }
        );
    }

    /**
     * Формирует конфигурацию и запускает клиентское ядро
     * после определения адреса локального пира.
     */
    private CompletionStage<ClientStatusSnapshot> startCore(
            PeerAddress peer,
            ClientDirectories directories,
            String peerId
    ) {
        if (stopping) {
            return CompletableFuture.failedFuture(
                    new CancellationException()
            );
        }

        if (!demoMode) {
            ipAddressLabel.setText(
                    "Мой адрес: " + peer.host() + ":" + peer.port()
            );
        }

        ClientSettings settings = new ClientSettings(
                trackerAddress,
                peer,
                peerId,
                directories.temp(),
                directories.shared(),
                5_000,
                5_000,
                5_000,
                10,
                !demoMode && downloadSettings.autoResume()
        );

        return apis.lifecycle().start(settings)
                .thenCompose(ignored -> apis.lifecycle().getStatus());
    }

    /**
     * Закрывает подписку на события клиента, инициирует завершение
     * работы ядра и останавливает исполнитель файловых операций.
     */
    @Override
    public void stop() {
        stopping = true;
        try {
            if (eventsSubscription != null) {
                eventsSubscription.close();
            }
        } finally {
            try {
                apis.lifecycle().shutdown();
            } finally {
                fileExecutor.shutdown();
            }
        }
    }

    /**
     * Подписывается на события клиентского ядра и передаёт
     * обновления соответствующим компонентам интерфейса.
     *
     * @param downloads экран загрузок
     * @param myFiles   экран локальных файлов
     */
    private void subscribeToEvents(DownloadsView downloads, MyFilesView myFiles) {
        eventsSubscription = apis.events().subscribe(new ClientEventListener() {
            @Override
            public void onTransferUpdated(TransferSnapshot snapshot) {
                showEvent(() -> downloads.showTransfer(snapshot));
            }

            @Override
            public void onShareUpdated(ShareSnapshot snapshot) {
                showEvent(() -> myFiles.showShare(snapshot));
            }

            @Override
            public void onStreamUpdated(StreamSnapshot snapshot) {
                // экран стриминга пока заглушка
            }

            @Override
            public void onClientStatusUpdated(ClientStatusSnapshot snapshot) {
                showEvent(() -> showClientStatus(snapshot, myFiles));
            }
        });
    }

    private void showEvent(Runnable update) {
        ApiResponses.FX_THREAD.execute(() -> {
            if (!stopping) {
                update.run();
            }
        });
    }

    /**
     * Обновляет состояние подключения к трекеру
     * и доступность публикации локальных файлов.
     */
    private void showClientStatus(
            ClientStatusSnapshot snapshot,
            MyFilesView myFiles
    ) {
        if (snapshot.revision() <= statusRevision) {
            return;
        }

        statusRevision = snapshot.revision();

        ConnectionState state = snapshot.trackerConnectionState();
        showTrackerStatus(state);

        boolean canShare = !demoMode && snapshot.peerServerRunning();

        if (state == ConnectionState.ONLINE) {
            myFiles.initializeSharing(canShare);
        } else if (state == ConnectionState.OFFLINE && canShare) {
            myFiles.trackerDisconnected();
        }
    }
    private record ClientDirectories(Path shared, Path downloads, Path settings, Path temp) {
    }

    private static ClientDirectories prepareDirectories(Path clientDirectory) throws IOException {
        return new ClientDirectories(
                Files.createDirectories(clientDirectory.resolve("shared")),
                Files.createDirectories(clientDirectory.resolve("downloads")),
                Files.createDirectories(clientDirectory.resolve("settings")),
                Files.createDirectories(clientDirectory.resolve("temp"))
        );
    }

    private static String loadOrCreatePeerId(Path settingsDirectory) throws IOException {
        Path idFile = settingsDirectory.resolve("peer-id.txt");

        try {
            return UUID.fromString(Files.readString(idFile).strip()).toString();
        } catch (NoSuchFileException ignored) {
            String peerId = UUID.randomUUID().toString();
            Files.writeString(idFile, peerId, StandardOpenOption.CREATE_NEW);
            return peerId;
        }
    }

    private void showStartupError(Stage stage, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.initOwner(stage);
        alert.setTitle("Ошибка запуска");
        alert.setHeaderText("Не удалось создать папку раздач");
        alert.setContentText(message);
        alert.showAndWait();
    }

    private Parent createLeftMenuWithButtons(
            BorderPane root,
            Parent myFilesView,
            CatalogView catalogScreen,
            DownloadsView downloadsScreen,
            Parent streamView,
            Parent settingsView
    ) {
        // Создание кнопок меню
        Button catalogNetworkButton = new Button("Каталог сети");
        Button downloadsButton = new Button("Загрузки");
        Button myFilesButton = new Button("Мои файлы");
        Button streamButton = new Button("Стриминг");
        Button settingsButton = new Button("Настройки");

        catalogNetworkButton.disableProperty().bind(clientReady.not());
        downloadsButton.disableProperty().bind(clientReady.not());

        // Добавление к ним SVG иконок
        catalogNetworkButton.setGraphic(createIcon("/icons/network.svg"));
        downloadsButton.setGraphic(createIcon("/icons/download.svg"));
        myFilesButton.setGraphic(createIcon("/icons/folder.svg"));
        streamButton.setGraphic(createIcon("/icons/stream.svg"));
        settingsButton.setGraphic(createIcon("/icons/settings.svg"));

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        Button[] menuButtons = {catalogNetworkButton, downloadsButton, myFilesButton, streamButton, settingsButton};
        setActiveButton(myFilesButton, menuButtons);

        // Функционал этих кнопок
        catalogNetworkButton.setOnAction(event -> {
            setActiveButton(catalogNetworkButton, menuButtons);
            root.setCenter(catalogScreen.getView());
            catalogScreen.onOpen();
        });

        downloadsButton.setOnAction(event -> {
            setActiveButton(downloadsButton, menuButtons);
            root.setCenter(downloadsScreen.getView());
        });

        catalogScreen.configureDownload(
                downloadsScreen::startCatalogDownload,
                transfer -> {
                    downloadsScreen.trackTransfer(transfer);

                    if (root.getCenter() == catalogScreen.getView()) {
                        downloadsButton.fire();
                    }
                }
        );
        myFilesButton.setOnAction(event -> {
            setActiveButton(myFilesButton, menuButtons);
            root.setCenter(myFilesView);
        });

        streamButton.setOnAction(event -> {
            setActiveButton(streamButton, menuButtons);
            root.setCenter(streamView);
        });

        settingsButton.setOnAction(event -> {
            setActiveButton(settingsButton, menuButtons);
            root.setCenter(settingsView);
        });

        return new VBox(
                SIDEBAR_SPACING,
                catalogNetworkButton,
                downloadsButton,
                myFilesButton,
                streamButton,
                spacer,
                settingsButton
        );
    }

    private void showTrackerStatus(ConnectionState status) {
        trackerStatusLabel.setText(switch (status) {
            case CONNECTING -> "Подключение...";
            case ONLINE -> "Подключён";
            case OFFLINE -> "Нет соединения";
            case STOPPED -> "Клиент остановлен";
        });

        trackerStatusDot.getStyleClass().setAll(
                "tracker-dot",
                "tracker-dot-" + status.name().toLowerCase(Locale.ROOT)
        );
    }

    private void updateTransferSpeeds(long downloadBps, long uploadBps) {
        downloadSpeedLabel.setText("↓ " + DataSizeFormatters.formatSpeed(downloadBps));
        uploadSpeedLabel.setText("↑ " + DataSizeFormatters.formatSpeed(uploadBps));
    }

    private static void setActiveButton(Button activeButton, Button... allButtons) {
        for (Button button : allButtons) {
            button.getStyleClass().remove("active");
        }
        activeButton.getStyleClass().add("active");
    }

    /**
     * Загружает иконки приложения для различных
     * разрешений и масштабов интерфейса.
     *
     * @param stage главное окно приложения
     */
    private static void loadApplicationIcons(Stage stage) {
        int[] sizes = {
                16, 20, 24, 32, 40,
                48, 64, 96, 128, 256
        };

        for (int size : sizes) {
            String path = "/icons/app/p2p-" + size + ".png";

            var resource = P2pApplication.class.getResource(path);

            if (resource != null) {
                stage.getIcons().add(
                        new Image(resource.toExternalForm())
                );
            } else {
                System.err.println("Не найдена иконка: " + path);
            }
        }
    }

    private static void loadFont(String resourcePath) {
        try (InputStream stream =
                     P2pApplication.class.getResourceAsStream(resourcePath)) {
            if (stream == null || Font.loadFont(stream, FONT_LOAD_SIZE) == null) {
                System.err.println("Не удалось загрузить шрифт: " + resourcePath);
            }
        } catch (IOException e) {
            System.err.println("Ошибка загрузки шрифта " + resourcePath + ": " + e.getMessage());
        }
    }

    private HBox createStatusBar() {
        trackerStatusLabel = new Label();
        trackerStatusDot = new Circle(TRACKER_DOT_RADIUS);
        trackerStatusDot.getStyleClass().add("tracker-dot");

        ipAddressLabel = new Label(
                demoMode ? "Сеть отключена" : "Мой адрес: —"
        );

        retryLink = new Hyperlink("Повторить");
        retryLink.setVisible(false);

        retryLink.managedProperty().bind(
                retryLink.visibleProperty()
        );

        downloadSpeedLabel = new Label();
        uploadSpeedLabel = new Label();

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox statusBar = new HBox(
                trackerStatusDot,
                new Label(demoMode ? "Трекер (демо):" : "Трекер:"),
                trackerStatusLabel,
                retryLink,
                new Separator(Orientation.VERTICAL),
                ipAddressLabel,
                new Separator(Orientation.VERTICAL),
                spacer,
                new Separator(Orientation.VERTICAL),
                downloadSpeedLabel,
                new Separator(Orientation.VERTICAL),
                uploadSpeedLabel
        );
        statusBar.getStyleClass().add("tracker-status");

        // FLAG_CHECK_LATER: получать реальные скорости из ядра.
        //updateTransferSpeeds(1_234_567, 67);
        downloadSpeedLabel.setText("↓ —");
        uploadSpeedLabel.setText("↑ —");

        return statusBar;
    }
}