package whatsut.client;

import javafx.application.Application;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;
import whatsut.common.ChatServer;
import whatsut.common.Models.Login;

/** Janela do cliente: alterna entre a tela de login e a tela principal. */
public class ClientApp extends Application {

    public static final String CSS = ClientApp.class.getResource("/whatsut.css").toExternalForm();

    private Stage stage;
    private ChatCallback callback;

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        stage.setTitle("WhatsUT");
        showLogin(null);
        stage.show();
    }

    public void showLogin(String message) {
        if (callback != null) callback.unexport();
        callback = null;
        show(new LoginView(this, message).root(), 860, 520);
    }

    public void showMain(ChatServer server, Login login, ChatCallback cb) {
        callback = cb;
        MainView main = new MainView(this, server, login, cb);
        show(main.root(), 1040, 680);
        cb.attach(main);
        main.start();
    }

    private void show(Parent root, double w, double h) {
        Scene scene = new Scene(root, w, h);
        scene.getStylesheets().add(CSS);
        stage.setScene(scene);
        stage.setMinWidth(760);
        stage.setMinHeight(480);
        stage.centerOnScreen();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
