package whatsut.client;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import whatsut.common.ChatException;
import whatsut.common.ChatServer;
import whatsut.common.Models.Login;
import whatsut.common.Tls;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;

/** Tela de entrada: servidor, usuário e senha. */
public class LoginView {

    private final ClientApp app;
    private final TextField hostField = new TextField("localhost");
    private final TextField portField = new TextField("1099");
    private final CheckBox tlsBox = new CheckBox("Canal criptografado (TLS)");
    private final TextField userField = new TextField();
    private final PasswordField passField = new PasswordField();
    private final Label message = new Label();
    private final Button loginBtn = new Button("Entrar");
    private final Button registerBtn = new Button("Criar conta");

    public LoginView(ClientApp app, String initialMessage) {
        this.app = app;
        message.setWrapText(true);
        message.getStyleClass().add("error");
        message.setText(initialMessage == null ? "" : initialMessage);
        tlsBox.setSelected(true);
        userField.setPromptText("Nome de usuário");
        passField.setPromptText("Senha");
        portField.setPrefWidth(80);
        loginBtn.getStyleClass().add("primary");
        loginBtn.setDefaultButton(true);
        loginBtn.setOnAction(e -> go(false));
        registerBtn.setOnAction(e -> go(true));
    }

    public Parent root() {
        // lado esquerdo: a "marca"
        Circle lamp = new Circle(9, Color.web("#FFB020"));
        lamp.setEffect(new javafx.scene.effect.DropShadow(24, Color.web("#FFB020")));
        Label brand = new Label("WhatsUT");
        brand.setStyle("-fx-font-size: 40px; -fx-font-weight: bold;");
        Label tag = new Label("Conversas privadas, grupos e arquivos. Senhas guardadas com hash e canal protegido por TLS.");
        tag.setWrapText(true);
        tag.setMaxWidth(260);
        tag.getStyleClass().add("muted");
        tag.setStyle("-fx-font-size: 14px; -fx-line-spacing: 4;");
        VBox left = new VBox(14, lamp, brand, tag);
        left.setAlignment(Pos.CENTER_LEFT);
        left.setPadding(new Insets(40));
        left.setPrefWidth(340);
        left.getStyleClass().add("side");

        // lado direito: o formulário
        Label title = new Label("Entrar na sua conta");
        title.getStyleClass().add("title");
        HBox server = new HBox(10, field("Servidor", hostField, true), field("Porta", portField, false));
        HBox buttons = new HBox(10, loginBtn, registerBtn);
        VBox form = new VBox(14, title, server, field("Usuário", userField, false), field("Senha", passField, false),
                tlsBox, message, buttons);
        form.setMaxWidth(380);
        form.setAlignment(Pos.CENTER_LEFT);
        StackPane right = new StackPane(form);
        right.setPadding(new Insets(40));

        HBox.setHgrow(right, Priority.ALWAYS);
        return new HBox(left, right);
    }

    private static VBox field(String label, Control c, boolean grow) {
        Label l = new Label(label);
        l.getStyleClass().addAll("muted", "small");
        VBox box = new VBox(4, l, c);
        if (grow) HBox.setHgrow(box, Priority.ALWAYS);
        c.setMaxWidth(Double.MAX_VALUE);
        return box;
    }

    /** Conecta (e cadastra, se pedido) numa thread à parte para a tela não travar. */
    private void go(boolean register) {
        String user = userField.getText().trim();
        String pass = passField.getText();
        if (user.isEmpty() || pass.isEmpty()) {
            message.setText("Informe usuário e senha.");
            return;
        }
        loginBtn.setDisable(true);
        registerBtn.setDisable(true);
        message.setText("Conectando…");

        Thread t = new Thread(() -> {
            ChatCallback cb = null;
            try {
                boolean tls = tlsBox.isSelected();
                ChatServer server = connect(tls);
                if (register) server.register(user, pass);
                cb = ChatCallback.export(tls);
                Login login = server.login(user, pass, cb);
                ChatCallback done = cb;
                Platform.runLater(() -> app.showMain(server, login, done));
            } catch (Exception e) {
                if (cb != null) cb.unexport();
                String msg = explain(e);
                Platform.runLater(() -> {
                    message.setText(msg);
                    loginBtn.setDisable(false);
                    registerBtn.setDisable(false);
                });
            }
        }, "login");
        t.setDaemon(true);
        t.start();
    }

    private ChatServer connect(boolean tls) throws Exception {
        String host = hostField.getText().trim();
        int port = Integer.parseInt(portField.getText().trim());
        if (tls) Tls.configure();
        // O servidor precisa do NOSSO endereço para chamar os callbacks: descobrimos qual IP usamos para falar com ele.
        System.setProperty("java.rmi.server.hostname", myAddressTowards(host, port));
        Registry registry = tls ? LocateRegistry.getRegistry(host, port, Tls.clientFactory())
                : LocateRegistry.getRegistry(host, port);
        return (ChatServer) registry.lookup(ChatServer.NAME);
    }

    private static String myAddressTowards(String host, int port) {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(InetAddress.getByName(host), port);
            return s.getLocalAddress().getHostAddress();
        } catch (Exception e) {
            return "localhost";
        }
    }

    private String explain(Exception e) {
        if (e instanceof ChatException) return e.getMessage();
        if (e instanceof NumberFormatException) return "A porta deve ser um número.";
        Throwable root = e;
        while (root.getCause() != null) root = root.getCause();
        if (root instanceof java.io.FileNotFoundException) return root.getMessage();
        return "Não foi possível conectar a " + hostField.getText().trim() + ":" + portField.getText().trim()
                + ". O servidor está ligado? " + (tlsBox.isSelected()
                ? "O TLS do servidor está ligado e o arquivo " + Tls.FILE + " é o mesmo dele?"
                : "O servidor está com o TLS desligado?");
    }
}
