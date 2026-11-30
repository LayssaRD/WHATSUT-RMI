package whatsut.client;

import javafx.application.Platform;
import whatsut.common.ChatClient;
import whatsut.common.Models.JoinRequest;
import whatsut.common.Models.Message;
import whatsut.common.Models.User;
import whatsut.common.Tls;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;

/**
 * Os CALLBACKS: o servidor chama estes métodos quando acontece algo (mensagem nova, pedido de entrada...).
 * Eles rodam numa thread de rede do RMI, então repassamos tudo para a thread da tela com Platform.runLater.
 */
public class ChatCallback implements ChatClient {

    private volatile MainView view; // só existe depois do login

    /** Cria o objeto e o "exporta": a partir daí o servidor consegue chamá-lo pela rede. */
    public static ChatCallback export(boolean tls) throws RemoteException {
        ChatCallback cb = new ChatCallback();
        if (tls) UnicastRemoteObject.exportObject(cb, 0, Tls.clientFactory(), Tls.serverFactory());
        else UnicastRemoteObject.exportObject(cb, 0);
        return cb;
    }

    public void unexport() {
        try {
            UnicastRemoteObject.unexportObject(this, true);
        } catch (Exception ignored) {
            // já estava removido
        }
    }

    public void attach(MainView v) {
        this.view = v;
    }

    @Override public void onMessage(Message m) {
        MainView v = view;
        if (v != null) Platform.runLater(() -> v.incoming(m));
    }

    @Override public void onUserStatus(User u) {
        MainView v = view;
        if (v != null) Platform.runLater(() -> v.userStatus(u));
    }

    @Override public void onGroupsChanged() {
        MainView v = view;
        if (v != null) Platform.runLater(v::loadGroups);
    }

    @Override public void onJoinRequest(JoinRequest r) {
        MainView v = view;
        if (v != null) Platform.runLater(() -> v.joinRequest(r));
    }

    @Override public void onNotice(String text) {
        MainView v = view;
        if (v != null) Platform.runLater(() -> v.toast(text, false));
    }

    @Override public void onFile(String from, String name, byte[] data) {
        MainView v = view;
        if (v != null) Platform.runLater(() -> v.fileReceived(from, name, data));
    }

    @Override public void onBanned(String reason) {
        MainView v = view;
        if (v != null) Platform.runLater(() -> v.endSession("Sua conta foi banida. " + reason));
    }

    @Override public void onServerStop() {
        MainView v = view;
        if (v != null) Platform.runLater(() -> v.endSession("O servidor foi desligado."));
    }

    @Override public boolean ping() {
        return true;
    }
}

