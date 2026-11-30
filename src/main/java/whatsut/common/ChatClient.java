package whatsut.common;

import whatsut.common.Models.*;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * CALLBACKS: é o servidor quem chama estes métodos, no cliente.
 * O cliente entrega uma instância desta interface no login.
 */
public interface ChatClient extends Remote {

    /** Chegou mensagem privada ou de grupo. */
    void onMessage(Message message) throws RemoteException;

    /** Alguém se cadastrou, entrou ou saiu. */
    void onUserStatus(User user) throws RemoteException;

    /** A lista de grupos mudou (grupo criado/eliminado, membro entrou/saiu...). */
    void onGroupsChanged() throws RemoteException;

    /** Para o administrador do grupo: alguém pediu para entrar. */
    void onJoinRequest(JoinRequest request) throws RemoteException;

    /** Aviso em texto (pedido aprovado/recusado, novo administrador, expulsão...). */
    void onNotice(String text) throws RemoteException;

    /** Chegou um arquivo; o cliente decide onde salvar. */
    void onFile(String fromName, String fileName, byte[] data) throws RemoteException;

    /** O usuário foi banido da aplicação; a sessão acaba em seguida. */
    void onBanned(String reason) throws RemoteException;

    /** O servidor está sendo desligado. */
    void onServerStop() throws RemoteException;

    /** Teste de vida: o servidor usa para saber se o cliente ainda está ali. */
    boolean ping() throws RemoteException;
}
