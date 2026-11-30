package whatsut.common;

import whatsut.common.Models.*;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

/**
 * O que o cliente pode pedir ao servidor (objeto remoto RMI).
 * Depois do login, toda chamada leva o {@code token}: é por ele que o servidor
 * sabe quem está chamando (o cliente nunca informa o próprio id).
 */
public interface ChatServer extends Remote {

    String NAME = "WhatsUT";

    // ---- Autenticação ----
    User register(String name, String password) throws RemoteException, ChatException;
    /** Faz login e guarda o {@code callback}, pelo qual o servidor avisa o cliente de eventos. */
    Login login(String name, String password, ChatClient callback) throws RemoteException, ChatException;
    void logout(String token) throws RemoteException;

    // ---- Usuários e conversas ----
    List<User> listUsers(String token) throws RemoteException, ChatException;
    Message sendPrivate(String token, long toUserId, String text) throws RemoteException, ChatException;
    List<Message> privateHistory(String token, long otherUserId) throws RemoteException, ChatException;
    /** Arquivo só em chat privado, e só se o destinatário estiver online. */
    void sendFile(String token, long toUserId, String fileName, byte[] data) throws RemoteException, ChatException;

    // ---- Grupos ----
    List<Group> listGroups(String token) throws RemoteException, ChatException;
    /** {@code transferOnLeave}: se o admin sair, true passa a administração; false elimina o grupo. */
    Group createGroup(String token, String name, boolean transferOnLeave) throws RemoteException, ChatException;
    void requestJoin(String token, long groupId) throws RemoteException, ChatException;
    List<JoinRequest> pendingRequests(String token, long groupId) throws RemoteException, ChatException;
    void answerJoin(String token, long requestId, boolean approve) throws RemoteException, ChatException;
    List<User> members(String token, long groupId) throws RemoteException, ChatException;
    Message sendGroup(String token, long groupId, String text) throws RemoteException, ChatException;
    List<Message> groupHistory(String token, long groupId) throws RemoteException, ChatException;
    void leaveGroup(String token, long groupId) throws RemoteException, ChatException;
    /** Só o administrador do grupo. */
    void kickFromGroup(String token, long groupId, long userId) throws RemoteException, ChatException;

    // ---- Banimento da aplicação ----
    /** Pede ao servidor que bana alguém; o administrador do servidor decide no painel. */
    void requestBan(String token, long userId, String reason) throws RemoteException, ChatException;
}
