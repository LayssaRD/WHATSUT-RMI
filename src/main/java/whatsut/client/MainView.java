package whatsut.client;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import whatsut.common.ChatException;
import whatsut.common.ChatServer;
import whatsut.common.Models.*;

import java.io.File;
import java.nio.file.Files;
import java.rmi.RemoteException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Consumer;

/** Tela principal: pessoas e grupos à esquerda, conversa à direita. */
public final class MainView {

    /** Uma chamada ao servidor (pode demorar, por isso roda fora da thread da tela). */
    private interface Call<T> { T get() throws Exception; }

    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private final ClientApp app;
    private final ChatServer server;
    private final String token;
    private final User me;
    private final ChatCallback callback;

    private final ObservableList<User> users = FXCollections.observableArrayList();
    private final ObservableList<Group> groups = FXCollections.observableArrayList();
    private final ListView<User> usersList = new ListView<>(users);
    private final ListView<Group> groupsList = new ListView<>(groups);
    private final Map<String, Integer> unread = new HashMap<>(); // "u12" ou "g3" -> mensagens não lidas

    private User curUser;    // conversa privada aberta...
    private Group curGroup;  // ...ou grupo aberto
    private boolean quiet;   // true enquanto recolocamos a seleção por código

    private final BorderPane root = new BorderPane();
    private final BorderPane chat = new BorderPane();
    private final VBox messages = new VBox(6);
    private final ScrollPane scroll = new ScrollPane(messages);
    private final TextField input = new TextField();
    private final Button attachBtn = new Button("Anexar arquivo");
    private final HBox inputBar;
    private final Label banner = new Label();
    private final HBox bannerBox = new HBox(banner);
    private final PauseTransition bannerTimer = new PauseTransition(Duration.seconds(6));

    public MainView(ClientApp app, ChatServer server, Login login, ChatCallback callback) {
        this.app = app;
        this.server = server;
        this.token = login.token();
        this.me = login.user();
        this.callback = callback;

        // ---- esquerda: eu + abas Pessoas/Grupos
        Circle lamp = new Circle(5, Color.web("#FFB020"));
        Label myName = new Label(me.name());
        myName.getStyleClass().add("subtitle");
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        Button logout = new Button("Sair");
        logout.getStyleClass().add("flat");
        logout.setOnAction(e -> logout());
        HBox meBar = new HBox(8, lamp, myName, grow, logout);
        meBar.setAlignment(Pos.CENTER_LEFT);
        meBar.setPadding(new Insets(14));

        usersList.setCellFactory(l -> new UserCell());
        usersList.setPlaceholder(new Label("Ninguém por aqui ainda."));
        groupsList.setCellFactory(l -> new GroupCell());
        groupsList.setPlaceholder(new Label("Nenhum grupo ainda."));
        usersList.getSelectionModel().selectedItemProperty().addListener((o, a, u) -> {
            if (!quiet && u != null) openUser(u);
        });
        groupsList.getSelectionModel().selectedItemProperty().addListener((o, a, g) -> {
            if (!quiet && g != null) openGroup(g);
        });

        Button newGroup = new Button("Novo grupo");
        newGroup.getStyleClass().add("primary");
        newGroup.setMaxWidth(Double.MAX_VALUE);
        newGroup.setOnAction(e -> createGroup());
        VBox groupsPane = new VBox(8, groupsList, newGroup);
        groupsPane.setPadding(new Insets(0, 10, 10, 10));
        VBox.setVgrow(groupsList, Priority.ALWAYS);

        Tab people = new Tab("Pessoas", usersList);
        Tab grps = new Tab("Grupos", groupsPane);
        TabPane tabs = new TabPane(people, grps);
        tabs.getTabs().forEach(t -> t.setClosable(false));

        VBox side = new VBox(meBar, tabs);
        VBox.setVgrow(tabs, Priority.ALWAYS);
        side.getStyleClass().add("side");
        side.setPrefWidth(300);
        side.setMinWidth(260);

        // ---- direita: conversa
        scroll.setFitToWidth(true);
        messages.setPadding(new Insets(14));
        input.setPromptText("Escreva uma mensagem");
        input.setOnAction(e -> send());
        HBox.setHgrow(input, Priority.ALWAYS);
        Button sendBtn = new Button("Enviar");
        sendBtn.getStyleClass().add("primary");
        sendBtn.setOnAction(e -> send());
        attachBtn.setOnAction(e -> sendFile());
        inputBar = new HBox(8, attachBtn, input, sendBtn);
        inputBar.setPadding(new Insets(12));
        inputBar.setAlignment(Pos.CENTER);

        bannerBox.getStyleClass().add("banner");
        bannerBox.setVisible(false);
        bannerBox.setManaged(false);
        bannerTimer.setOnFinished(e -> {
            bannerBox.setVisible(false);
            bannerBox.setManaged(false);
        });

        BorderPane right = new BorderPane(chat);
        right.setTop(bannerBox);
        root.setLeft(side);
        root.setCenter(right);
        renderChat();
    }

    public Parent root() {
        return root;
    }

    /** Carrega as listas iniciais (chamado depois que a tela está na janela). */
    public void start() {
        loadUsers();
        loadGroups();
    }

    // =====================================================================
    // Chamadas ao servidor
    // =====================================================================

    private <T> void bg(Call<T> call, Consumer<T> ok) {
        Thread t = new Thread(() -> {
            try {
                T result = call.get();
                Platform.runLater(() -> ok.accept(result));
            } catch (Exception e) {
                Platform.runLater(() -> failed(e));
            }
        }, "rpc");
        t.setDaemon(true);
        t.start();
    }

    private void failed(Exception e) {
        if (e instanceof ChatException) toast(e.getMessage(), true);
        else if (e instanceof RemoteException) endSession("A conexão com o servidor foi perdida.");
        else toast("Erro: " + e.getMessage(), true);
    }

    private void loadUsers() {
        bg(() -> server.listUsers(token), list -> {
            users.setAll(sortUsers(list));
            reselect();
        });
    }

    public void loadGroups() {
        bg(() -> server.listGroups(token), list -> {
            List<Group> sorted = new ArrayList<>(list);
            sorted.sort(Comparator.comparing(g -> g.name().toLowerCase()));
            groups.setAll(sorted);
            if (curGroup != null) {
                Group before = curGroup;
                curGroup = sorted.stream().filter(g -> g.id() == before.id()).findFirst().orElse(null);
                if (curGroup == null) {
                    toast("O grupo \"" + before.name() + "\" não existe mais.", false);
                    renderChat();
                } else if (curGroup.role() != before.role()) {
                    renderChat();
                    if (curGroup.isMember()) loadHistory();
                } else {
                    renderChat();
                }
            }
            reselect();
        });
    }

    private static List<User> sortUsers(List<User> list) {
        List<User> sorted = new ArrayList<>(list);
        sorted.sort(Comparator.comparing((User u) -> !u.online()).thenComparing(u -> u.name().toLowerCase()));
        return sorted;
    }

    /** Depois de trocar os itens de uma lista, a seleção some; aqui ela volta para a conversa aberta. */
    private void reselect() {
        quiet = true;
        usersList.getSelectionModel().clearSelection();
        groupsList.getSelectionModel().clearSelection();
        if (curUser != null) {
            users.stream().filter(u -> u.id() == curUser.id()).findFirst()
                    .ifPresent(u -> usersList.getSelectionModel().select(u));
        } else if (curGroup != null) {
            groups.stream().filter(g -> g.id() == curGroup.id()).findFirst()
                    .ifPresent(g -> groupsList.getSelectionModel().select(g));
        }
        quiet = false;
    }

    // =====================================================================
    // Abrir conversas
    // =====================================================================

    private void openUser(User u) {
        curUser = u;
        curGroup = null;
        unread.remove("u" + u.id());
        reselectLater();
        renderChat();
        loadHistory();
    }

    private void openGroup(Group g) {
        curGroup = g;
        curUser = null;
        unread.remove("g" + g.id());
        reselectLater();
        renderChat();
        if (g.isMember()) loadHistory();
    }

    private void reselectLater() {
        usersList.refresh();
        groupsList.refresh();
        // limpa a seleção da outra lista para não parecer que há duas conversas abertas
        quiet = true;
        if (curUser != null) groupsList.getSelectionModel().clearSelection();
        else usersList.getSelectionModel().clearSelection();
        quiet = false;
    }

    private void loadHistory() {
        messages.getChildren().clear();
        if (curUser != null) {
            User u = curUser;
            bg(() -> server.privateHistory(token, u.id()), list -> {
                if (curUser != null && curUser.id() == u.id()) showHistory(list);
            });
        } else if (curGroup != null) {
            Group g = curGroup;
            bg(() -> server.groupHistory(token, g.id()), list -> {
                if (curGroup != null && curGroup.id() == g.id()) showHistory(list);
            });
        }
    }

    private void showHistory(List<Message> list) {
        messages.getChildren().clear();
        list.forEach(this::addBubble);
        scrollDown();
    }

    // =====================================================================
    // Desenho da conversa
    // =====================================================================

    private void renderChat() {
        if (curUser == null && curGroup == null) {
            chat.setTop(null);
            chat.setBottom(null);
            chat.setCenter(centered(new Label("Escolha uma pessoa ou um grupo para conversar.")));
            return;
        }
        chat.setTop(header());
        if (curGroup != null && !curGroup.isMember()) {
            chat.setBottom(null);
            chat.setCenter(joinPane());
            return;
        }
        attachBtn.setVisible(curUser != null);
        attachBtn.setManaged(curUser != null);
        attachBtn.setDisable(curUser != null && !curUser.online());
        chat.setCenter(scroll);
        chat.setBottom(inputBar);
    }

    private Node header() {
        Label title = new Label(curUser != null ? curUser.name() : curGroup.name());
        title.getStyleClass().add("subtitle");
        Label sub = new Label();
        sub.getStyleClass().addAll("muted", "small");
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        HBox bar = new HBox(10, new VBox(2, title, sub), grow);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(12, 16, 12, 16));
        bar.getStyleClass().add("panel");

        if (curUser != null) {
            sub.setText(curUser.online() ? "Online" : "Offline");
            Button ban = new Button("Pedir banimento");
            ban.getStyleClass().add("danger");
            ban.setOnAction(e -> requestBan(curUser));
            bar.getChildren().add(ban);
        } else {
            Group g = curGroup;
            sub.setText(g.members() + (g.members() == 1 ? " membro" : " membros") + (g.role() == Role.ADMIN ? " · você administra" : ""));
            if (g.isMember()) {
                Button members = new Button("Membros");
                members.setOnAction(e -> showMembers(g));
                bar.getChildren().add(members);
                if (g.role() == Role.ADMIN) {
                    Button reqs = new Button(g.pending() > 0 ? "Pedidos de entrada (" + g.pending() + ")" : "Pedidos de entrada");
                    reqs.setOnAction(e -> showRequests(g));
                    bar.getChildren().add(reqs);
                }
                Button leave = new Button("Sair do grupo");
                leave.getStyleClass().add("danger");
                leave.setOnAction(e -> leaveGroup(g));
                bar.getChildren().add(leave);
            }
        }
        return bar;
    }

    private Node joinPane() {
        Group g = curGroup;
        Label text = new Label();
        Button ask = new Button("Pedir para entrar");
        ask.getStyleClass().add("primary");
        ask.setVisible(g.role() == Role.NONE);
        ask.setManaged(g.role() == Role.NONE);
        switch (g.role()) {
            case PENDING -> text.setText("Pedido enviado. Aguardando a resposta do administrador (" + g.adminName() + ").");
            case BANNED -> text.setText("O administrador removeu você deste grupo.");
            default -> text.setText("Grupo de " + g.adminName() + " · " + g.members() + (g.members() == 1 ? " membro." : " membros.")+"\nPara ver as conversas, peça para entrar.");
        }
        text.setWrapText(true);
        text.setStyle("-fx-text-alignment: center;");
        ask.setOnAction(e -> bg(() -> {
            server.requestJoin(token, g.id());
            return true;
        }, ok -> {
            toast("Pedido enviado ao administrador.", false);
            loadGroups();
        }));
        VBox box = new VBox(14, text, ask);
        box.setAlignment(Pos.CENTER);
        box.setMaxWidth(380);
        return centered(box);
    }

    private static Node centered(Node n) {
        StackPane p = new StackPane(n);
        p.setPadding(new Insets(30));
        if (n instanceof Label l) l.getStyleClass().add("muted");
        return p;
    }

    private void addBubble(Message m) {
        boolean mine = m.fromId() == me.id();
        VBox bubble = new VBox(2);
        bubble.getStyleClass().add("bubble");
        if (mine) bubble.getStyleClass().add("mine");
        if (!mine && m.isGroup()) {
            Label who = new Label(m.fromName());
            who.getStyleClass().add("who");
            bubble.getChildren().add(who);
        }
        Label text = new Label(m.text());
        text.setWrapText(true);
        text.setMaxWidth(440);
        Label time = new Label(HOUR.format(Instant.ofEpochMilli(m.time())));
        time.getStyleClass().addAll("muted", "small");
        bubble.getChildren().addAll(text, time);
        bubble.setMaxWidth(480);
        HBox row = new HBox(bubble);
        row.setAlignment(mine ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        messages.getChildren().add(row);
        scrollDown();
    }

    private void note(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("notice");
        HBox row = new HBox(l);
        row.setAlignment(Pos.CENTER);
        messages.getChildren().add(row);
        scrollDown();
    }

    private void scrollDown() {
        Platform.runLater(() -> scroll.setVvalue(1.0));
    }

    // =====================================================================
    // Ações do usuário
    // =====================================================================

    private void send() {
        String text = input.getText().trim();
        if (text.isEmpty()) return;
        input.clear();
        if (curUser != null) {
            User u = curUser;
            bg(() -> server.sendPrivate(token, u.id(), text), m -> {
                if (curUser != null && curUser.id() == u.id()) addBubble(m);
            });
        } else if (curGroup != null) {
            Group g = curGroup;
            bg(() -> server.sendGroup(token, g.id(), text), m -> {
                if (curGroup != null && curGroup.id() == g.id()) addBubble(m);
            });
        }
    }

    private void sendFile() {
        if (curUser == null) return;
        User u = curUser;
        FileChooser fc = new FileChooser();
        fc.setTitle("Escolha o arquivo para enviar a " + u.name());
        File f = fc.showOpenDialog(root.getScene().getWindow());
        if (f == null) return;
        bg(() -> {
            server.sendFile(token, u.id(), f.getName(), Files.readAllBytes(f.toPath()));
            return f.getName();
        }, name -> {
            if (curUser != null && curUser.id() == u.id()) note("Você enviou o arquivo " + name);
        });
    }

    /** Chegou um arquivo: o usuário escolhe se e onde salvar. */
    public void fileReceived(String from, String name, byte[] data) {
        ButtonType save = new ButtonType("Salvar…", ButtonBar.ButtonData.OK_DONE);
        ButtonType discard = new ButtonType("Descartar", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert a = new Alert(Alert.AlertType.NONE, from + " enviou o arquivo \"" + name + "\" (" + Math.max(1, data.length / 1024) + " KB).", save, discard);
        a.setTitle("Arquivo recebido");
        styled(a.getDialogPane());
        a.initOwner(root.getScene().getWindow());
        a.showAndWait().filter(b -> b == save).ifPresent(b -> {
            FileChooser fc = new FileChooser();
            fc.setInitialFileName(name);
            File dest = fc.showSaveDialog(root.getScene().getWindow());
            if (dest == null) return;
            bg(() -> {
                Files.write(dest.toPath(), data);
                return dest.getName();
            }, saved -> toast("Arquivo salvo: " + saved, false));
        });
    }

    private void requestBan(User u) {
        TextInputDialog d = new TextInputDialog();
        d.setTitle("Pedir banimento");
        d.setHeaderText("Pedir ao servidor que bana " + u.name());
        d.setContentText("Motivo:");
        styled(d.getDialogPane());
        d.initOwner(root.getScene().getWindow());
        d.showAndWait().ifPresent(reason -> bg(() -> {
            server.requestBan(token, u.id(), reason);
            return true;
        }, ok -> toast("Pedido enviado. O administrador do servidor vai decidir.", false)));
    }

    private void createGroup() {
        Dialog<ButtonType> d = new Dialog<>();
        d.setTitle("Novo grupo");
        styled(d.getDialogPane());
        d.initOwner(root.getScene().getWindow());
        TextField name = new TextField();
        name.setPromptText("Nome do grupo");
        CheckBox transfer = new CheckBox("Se eu sair, passar a administração ao membro mais antigo");
        transfer.setSelected(true);
        Label hint = new Label("Desmarcado: o grupo é eliminado quando o administrador sair.");
        hint.getStyleClass().addAll("muted", "small");
        hint.setWrapText(true);
        VBox content = new VBox(10, name, transfer, hint);
        content.setPrefWidth(380);
        d.getDialogPane().setContent(content);
        ButtonType create = new ButtonType("Criar grupo", ButtonBar.ButtonData.OK_DONE);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, create);
        d.showAndWait().filter(b -> b == create).ifPresent(b -> bg(
                () -> server.createGroup(token, name.getText(), transfer.isSelected()),
                g -> {
                    loadGroups();
                    toast("Grupo \"" + g.name() + "\" criado.", false);
                }));
    }

    private void leaveGroup(Group g) {
        String extra = g.role() != Role.ADMIN ? "" : g.transferOnLeave()
                ? "\nComo administrador, a administração passa ao membro mais antigo."
                : "\nComo administrador, ao sair o grupo será eliminado.";
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, "Sair de \"" + g.name() + "\"?" + extra, ButtonType.OK, ButtonType.CANCEL);
        a.setHeaderText(null);
        styled(a.getDialogPane());
        a.initOwner(root.getScene().getWindow());
        a.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b -> bg(() -> {
            server.leaveGroup(token, g.id());
            return true;
        }, ok -> {
            curGroup = null;
            renderChat();
            loadGroups();
        }));
    }

    private void showMembers(Group g) {
        ListView<User> list = new ListView<>();
        list.setPrefSize(360, 300);
        list.setCellFactory(l -> new ListCell<>() {
            @Override protected void updateItem(User u, boolean empty) {
                super.updateItem(u, empty);
                if (empty || u == null) { setGraphic(null); return; }
                Label name = new Label(u.name() + (u.id() == me.id() ? " (você)" : ""));
                Region grow = new Region();
                HBox.setHgrow(grow, Priority.ALWAYS);
                HBox row = new HBox(8, new Circle(4, Color.web(u.online() ? "#FFB020" : "#4a4259")), name, grow);
                row.setAlignment(Pos.CENTER_LEFT);
                if (g.role() == Role.ADMIN && u.id() != me.id()) {
                    Button kick = new Button("Expulsar");
                    kick.getStyleClass().add("danger");
                    kick.setOnAction(e -> bg(() -> {
                        server.kickFromGroup(token, g.id(), u.id());
                        return true;
                    }, ok -> getListView().getItems().remove(u)));
                    row.getChildren().add(kick);
                }
                setText(null);
                setGraphic(row);
            }
        });
        bg(() -> server.members(token, g.id()), list.getItems()::setAll);
        infoDialog("Membros de " + g.name(), list);
    }

    private void showRequests(Group g) {
        ListView<JoinRequest> list = new ListView<>();
        list.setPrefSize(400, 300);
        list.setPlaceholder(new Label("Nenhum pedido pendente."));
        list.setCellFactory(l -> new ListCell<>() {
            @Override protected void updateItem(JoinRequest r, boolean empty) {
                super.updateItem(r, empty);
                if (empty || r == null) { setGraphic(null); return; }
                Region grow = new Region();
                HBox.setHgrow(grow, Priority.ALWAYS);
                Button yes = new Button("Aprovar");
                yes.getStyleClass().add("primary");
                Button no = new Button("Recusar");
                no.getStyleClass().add("danger");
                yes.setOnAction(e -> answer(r, true));
                no.setOnAction(e -> answer(r, false));
                HBox row = new HBox(8, new Label(r.userName()), grow, yes, no);
                row.setAlignment(Pos.CENTER_LEFT);
                setText(null);
                setGraphic(row);
            }

            private void answer(JoinRequest r, boolean approve) {
                bg(() -> {
                    server.answerJoin(token, r.id(), approve);
                    return true;
                }, ok -> getListView().getItems().remove(r));
            }
        });
        bg(() -> server.pendingRequests(token, g.id()), list.getItems()::setAll);
        infoDialog("Pedidos para entrar em " + g.name(), list);
    }

    private void infoDialog(String title, Node content) {
        Dialog<Void> d = new Dialog<>();
        d.setTitle(title);
        styled(d.getDialogPane());
        d.initOwner(root.getScene().getWindow());
        d.getDialogPane().setContent(content);
        d.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        d.showAndWait();
        loadGroups();
    }

    private void logout() {
        Thread t = new Thread(() -> {
            try {
                server.logout(token);
            } catch (RemoteException ignored) {
                // servidor já não responde; saímos assim mesmo
            }
        }, "logout");
        t.setDaemon(true);
        t.start();
        app.showLogin(null);
    }

    /** O servidor nos desconectou (banimento, desligamento) ou a rede caiu: volta para o login. */
    public void endSession(String reason) {
        app.showLogin(reason);
    }

    // =====================================================================
    // Eventos vindos do servidor (callbacks), já na thread da tela
    // =====================================================================

    public void incoming(Message m) {
        boolean open = m.isGroup()
                ? curGroup != null && curGroup.id() == m.groupId()
                : curUser != null && curUser.id() == m.fromId();
        if (open) {
            addBubble(m);
        } else {
            unread.merge(m.isGroup() ? "g" + m.groupId() : "u" + m.fromId(), 1, Integer::sum);
            usersList.refresh();
            groupsList.refresh();
        }
    }

    public void userStatus(User u) {
        if (u.id() == me.id()) return;
        boolean known = users.stream().anyMatch(x -> x.id() == u.id());
        if (!known) {
            loadUsers(); // cadastro novo (ou alguém que foi banido/desbanido)
            return;
        }
        List<User> list = new ArrayList<>(users);
        list.replaceAll(x -> x.id() == u.id() ? u : x);
        users.setAll(sortUsers(list));
        if (curUser != null && curUser.id() == u.id()) {
            curUser = u;
            renderChat();
        }
        reselect();
        if (!u.online()) loadUsers(); // quem saiu pode ter sido banido: confere a lista
    }

    public void joinRequest(JoinRequest r) {
        toast(r.userName() + " quer entrar em \"" + r.groupName() + "\".", false);
        loadGroups();
    }

    // =====================================================================
    // Aviso no topo, estilo e células
    // =====================================================================

    public void toast(String text, boolean error) {
        banner.setText(text);
        banner.getStyleClass().remove("error");
        if (error) banner.getStyleClass().add("error");
        bannerBox.setVisible(true);
        bannerBox.setManaged(true);
        bannerTimer.playFromStart();
    }

    private static void styled(DialogPane p) {
        p.getStylesheets().add(ClientApp.CSS);
    }

    private static Label badge(int n) {
        Label b = new Label(String.valueOf(n));
        b.setStyle("-fx-background-color:#FFB020; -fx-text-fill:#17131F; -fx-background-radius:10;"
                + "-fx-padding:1 7; -fx-font-size:11px; -fx-font-weight:bold;");
        return b;
    }

    private class UserCell extends ListCell<User> {
        @Override protected void updateItem(User u, boolean empty) {
            super.updateItem(u, empty);
            if (empty || u == null) { setGraphic(null); return; }
            Circle dot = new Circle(5, Color.web(u.online() ? "#FFB020" : "#4a4259"));
            Label name = new Label(u.name());
            if (!u.online()) name.getStyleClass().add("muted");
            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            HBox row = new HBox(10, dot, name, grow);
            row.setAlignment(Pos.CENTER_LEFT);
            int n = unread.getOrDefault("u" + u.id(), 0);
            if (n > 0) row.getChildren().add(badge(n));
            setText(null);
            setGraphic(row);
        }
    }

    private class GroupCell extends ListCell<Group> {
        @Override protected void updateItem(Group g, boolean empty) {
            super.updateItem(g, empty);
            if (empty || g == null) { setGraphic(null); return; }
            Label name = new Label(g.name());
            String role = switch (g.role()) {
                case ADMIN -> "Você administra" + (g.pending() > 0 ? " · " + g.pending() + " pedido(s)" : "");
                case MEMBER -> "Você participa";
                case PENDING -> "Pedido enviado";
                case BANNED -> "Removido";
                default -> g.members() + (g.members() == 1 ? " membro" : " membros");
            };
            Label sub = new Label(role);
            sub.getStyleClass().addAll("muted", "small");
            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            HBox row = new HBox(10, new VBox(1, name, sub), grow);
            row.setAlignment(Pos.CENTER_LEFT);
            int n = unread.getOrDefault("g" + g.id(), 0);
            if (n > 0) row.getChildren().add(badge(n));
            setText(null);
            setGraphic(row);
        }
    }
}
