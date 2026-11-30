package whatsut.server;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.stage.Stage;
import javafx.util.Duration;
import whatsut.common.Models.Group;
import whatsut.server.Database.BanRequest;
import whatsut.server.Database.UserRow;

import java.net.InetAddress;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Janela do servidor: configuração, usuários, grupos, pedidos de banimento e log. */
public class ServerApp extends Application {

    private final RmiServer server = new RmiServer();

    private final TextField portField = new TextField("1099");
    private final TextField hostField = new TextField();
    private final TextField dbField = new TextField("whatsut.db");
    private final TextField maxMbField = new TextField("10");
    private final CheckBox tlsBox = new CheckBox("Criptografar o canal (TLS)");
    private final Button toggle = new Button("Iniciar servidor");
    private final Label status = new Label("Parado");
    private final Circle lamp = new Circle(6, Color.web("#6d6580"));

    private final TableView<UserRow> usersTable = new TableView<>();
    private final TableView<Group> groupsTable = new TableView<>();
    private final TableView<BanRequest> bansTable = new TableView<>();
    private final TextArea logArea = new TextArea();
    private final Tab bansTab = new Tab("Pedidos de banimento");

    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm:ss");

    @Override
    public void start(Stage stage) {
        try {
            hostField.setText(InetAddress.getLocalHost().getHostAddress());
        } catch (Exception e) {
            hostField.setText("localhost");
        }
        hostField.setPromptText("IP que os clientes usam");
        tlsBox.setSelected(true);

        Label title = new Label("WhatsUT · Servidor");
        title.getStyleClass().add("title");
        HBox state = new HBox(8, lamp, status);
        state.setAlignment(Pos.CENTER_LEFT);
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        toggle.getStyleClass().add("primary");
        toggle.setOnAction(e -> toggleServer());

        HBox top = new HBox(12, title, state, grow, toggle);
        top.setAlignment(Pos.CENTER_LEFT);

        portField.setPrefWidth(70);
        hostField.setPrefWidth(150);
        dbField.setPrefWidth(140);
        maxMbField.setPrefWidth(60);
        HBox config = new HBox(10, labeled("Porta", portField), labeled("IP público", hostField),
                labeled("Banco de dados", dbField), labeled("Arquivo máx. (MB)", maxMbField), tlsBox);
        config.setAlignment(Pos.BOTTOM_LEFT);

        VBox header = new VBox(12, top, config);
        header.getStyleClass().add("header");

        TabPane tabs = new TabPane(
                new Tab("Usuários", buildUsers()),
                new Tab("Grupos", buildGroups()),
                bansTab,
                new Tab("Log", buildLog()));
        bansTab.setContent(buildBans());
        tabs.getTabs().forEach(t -> t.setClosable(false));

        BorderPane root = new BorderPane(tabs);
        root.setTop(header);
        Scene scene = new Scene(root, 960, 620);
        scene.getStylesheets().add(getClass().getResource("/whatsut.css").toExternalForm());
        stage.setTitle("WhatsUT · Servidor");
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> server.stop(this::log));
        stage.show();

        // O painel se atualiza sozinho a cada 2 segundos.
        Timeline refresh = new Timeline(new KeyFrame(Duration.seconds(2), e -> refresh()));
        refresh.setCycleCount(Timeline.INDEFINITE);
        refresh.play();
        refresh();
    }

    // ------------------------------------------------------------------ abas

    private Node buildUsers() {
        TableColumn<UserRow, UserRow> state = new TableColumn<>("");
        state.setPrefWidth(40);
        state.setCellValueFactory(c -> new javafx.beans.property.SimpleObjectProperty<>(c.getValue()));
        state.setCellFactory(c -> new TableCell<>() {
            @Override protected void updateItem(UserRow u, boolean empty) {
                super.updateItem(u, empty);
                if (empty || u == null) { setGraphic(null); return; }
                boolean on = server.isRunning() && server.impl().isOnline(u.id());
                setGraphic(new Circle(5, Color.web(u.banned() ? "#F0506E" : on ? "#FFB020" : "#4a4259")));
            }
        });
        TableColumn<UserRow, String> name = textColumn("Usuário", 200, UserRow::name);
        TableColumn<UserRow, String> st = textColumn("Situação", 340, u -> u.banned()
                ? "Banido" + (u.banReason() == null ? "" : " — " + u.banReason())
                : server.isRunning() && server.impl().isOnline(u.id()) ? "Online" : "Offline");
        usersTable.getColumns().addAll(List.of(state, name, st));
        usersTable.setPlaceholder(new Label("Nenhum usuário cadastrado."));

        Button ban = new Button("Banir");
        ban.getStyleClass().add("danger");
        Button unban = new Button("Desbanir");
        ban.setOnAction(e -> act(() -> {
            UserRow u = usersTable.getSelectionModel().getSelectedItem();
            if (u == null) return;
            TextInputDialog d = new TextInputDialog();
            d.setTitle("Banir " + u.name());
            d.setHeaderText("Banir " + u.name() + " do WhatsUT");
            d.setContentText("Motivo:");
            d.showAndWait().ifPresent(reason -> run(() -> server.impl().banUser(u.id(), reason)));
        }));
        unban.setOnAction(e -> act(() -> {
            UserRow u = usersTable.getSelectionModel().getSelectedItem();
            if (u != null) run(() -> server.impl().unbanUser(u.id()));
        }));
        ban.disableProperty().bind(usersTable.getSelectionModel().selectedItemProperty().isNull());
        unban.disableProperty().bind(usersTable.getSelectionModel().selectedItemProperty().isNull());
        return page(usersTable, new HBox(8, ban, unban));
    }

    private Node buildGroups() {
        groupsTable.getColumns().addAll(List.of(
                textColumn("Grupo", 200, Group::name),
                textColumn("Administrador", 160, Group::adminName),
                textColumn("Membros", 90, g -> String.valueOf(g.members())),
                textColumn("Se o admin sair", 220, g -> g.transferOnLeave() ? "Passa a administração" : "Elimina o grupo")));
        groupsTable.setPlaceholder(new Label("Nenhum grupo criado."));
        return page(groupsTable, null);
    }

    private Node buildBans() {
        bansTable.getColumns().addAll(List.of(
                textColumn("Pedido por", 130, BanRequest::requesterName),
                textColumn("Contra", 130, BanRequest::targetName),
                textColumn("Motivo", 380, b -> b.reason() == null ? "" : b.reason())));
        bansTable.setPlaceholder(new Label("Nenhum pedido de banimento pendente."));
        Button approve = new Button("Aprovar (banir)");
        approve.getStyleClass().add("danger");
        Button reject = new Button("Rejeitar");
        approve.setOnAction(e -> answerBan(true));
        reject.setOnAction(e -> answerBan(false));
        approve.disableProperty().bind(bansTable.getSelectionModel().selectedItemProperty().isNull());
        reject.disableProperty().bind(bansTable.getSelectionModel().selectedItemProperty().isNull());
        return page(bansTable, new HBox(8, approve, reject));
    }

    private Node buildLog() {
        logArea.setEditable(false);
        logArea.setWrapText(true);
        logArea.getStyleClass().add("log");
        VBox box = new VBox(logArea);
        VBox.setVgrow(logArea, Priority.ALWAYS);
        box.setPadding(new Insets(14));
        return box;
    }

    // ------------------------------------------------------------------ ações

    private void toggleServer() {
        if (server.isRunning()) {
            server.stop(this::log);
        } else {
            try {
                server.start(Integer.parseInt(portField.getText().trim()), hostField.getText(), dbField.getText().trim(),
                        Long.parseLong(maxMbField.getText().trim()), tlsBox.isSelected(), this::log);
            } catch (NumberFormatException e) {
                error("Porta e tamanho máximo devem ser números.");
            } catch (Exception e) {
                Throwable root = e;
                while (root.getCause() != null) root = root.getCause();
                error(root instanceof java.net.BindException
                        ? "A porta " + portField.getText() + " já está em uso. Escolha outra."
                        : String.valueOf(root.getMessage() == null ? root : root.getMessage()));
            }
        }
        refresh();
    }

    private void answerBan(boolean approve) {
        BanRequest b = bansTable.getSelectionModel().getSelectedItem();
        if (b != null) run(() -> server.impl().answerBan(b.id(), approve));
        refresh();
    }

    private interface Action { void run() throws Exception; }

    private void run(Action a) {
        try {
            a.run();
        } catch (Exception e) {
            error(e.getMessage());
        }
        refresh();
    }

    private void act(Runnable r) {
        r.run();
    }

    private void refresh() {
        boolean on = server.isRunning();
        toggle.setText(on ? "Parar servidor" : "Iniciar servidor");
        toggle.getStyleClass().removeAll("primary", "danger");
        toggle.getStyleClass().add(on ? "danger" : "primary");
        status.setText(on ? "Online na porta " + portField.getText() : "Parado");
        lamp.setFill(Color.web(on ? "#FFB020" : "#6d6580"));
        for (TextField f : List.of(portField, hostField, dbField, maxMbField)) f.setDisable(on);
        tlsBox.setDisable(on);
        if (on) server.impl().setMaxFileBytes(parseMb() * 1024 * 1024);

        try {
            if (on) {
                keepSelection(usersTable, server.impl().allUsers());
                keepSelection(groupsTable, server.impl().allGroups());
                List<BanRequest> bans = server.impl().pendingBans();
                keepSelection(bansTable, bans);
                bansTab.setText(bans.isEmpty() ? "Pedidos de banimento" : "Pedidos de banimento (" + bans.size() + ")");
            } else {
                usersTable.getItems().clear();
                groupsTable.getItems().clear();
                bansTable.getItems().clear();
                bansTab.setText("Pedidos de banimento");
            }
        } catch (Exception ignored) {
            // o servidor pode estar parando; a próxima atualização corrige
        }
    }

    private long parseMb() {
        try {
            return Math.max(1, Long.parseLong(maxMbField.getText().trim()));
        } catch (NumberFormatException e) {
            return 10;
        }
    }

    /** Troca os itens da tabela sem perder a linha selecionada. */
    private static <T> void keepSelection(TableView<T> table, List<T> items) {
        int sel = table.getSelectionModel().getSelectedIndex();
        table.setItems(FXCollections.observableArrayList(items));
        if (sel >= 0 && sel < items.size()) table.getSelectionModel().select(sel);
    }

    private void log(String text) {
        String line = "[" + LocalTime.now().format(HOUR) + "] " + text + "\n";
        Platform.runLater(() -> logArea.appendText(line));
    }

    private void error(String msg) {
        Alert a = new Alert(Alert.AlertType.ERROR, msg, ButtonType.OK);
        a.setHeaderText(null);
        a.getDialogPane().getStylesheets().add(getClass().getResource("/whatsut.css").toExternalForm());
        a.showAndWait();
    }

    // ------------------------------------------------------------------ helpers de layout

    private static <T> TableColumn<T, String> textColumn(String title, double width, java.util.function.Function<T, String> f) {
        TableColumn<T, String> c = new TableColumn<>(title);
        c.setPrefWidth(width);
        c.setCellValueFactory(v -> new SimpleStringProperty(f.apply(v.getValue())));
        return c;
    }

    private static VBox labeled(String text, Node field) {
        Label l = new Label(text);
        l.getStyleClass().addAll("muted", "small");
        return new VBox(4, l, field);
    }

    private static VBox page(Node table, Node buttons) {
        VBox box = new VBox(10, table);
        if (buttons != null) box.getChildren().add(buttons);
        VBox.setVgrow(table, Priority.ALWAYS);
        box.setPadding(new Insets(14));
        return box;
    }

    public static void main(String[] args) {
        launch(args);
    }
}
