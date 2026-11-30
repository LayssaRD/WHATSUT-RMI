package whatsut.common;

import java.io.Serializable;

/**
 * Objetos que viajam entre cliente e servidor pelo RMI.
 * São "records" (classes imutáveis só com dados) e Serializable.
 */
public final class Models {
    private Models() {}

    /** Relação de quem consulta com um grupo (define qual botão o cliente mostra). */
    public enum Role { NONE, PENDING, MEMBER, ADMIN, BANNED }

    public record User(long id, String name, boolean online) implements Serializable {
        @Override public String toString() { return name; }
    }

    /**
     * Grupo, visto por quem consulta: {@code role} é a relação dessa pessoa com o grupo e
     * {@code pending} (pedidos de entrada esperando) só vem preenchido para o administrador.
     */
    public record Group(long id, String name, String adminName, boolean transferOnLeave,
                        int members, int pending, Role role) implements Serializable {
        public boolean isMember() { return role == Role.MEMBER || role == Role.ADMIN; }
        @Override public String toString() { return name; }
    }

    /** Mensagem de texto. Se {@code groupId > 0} é do grupo; senão é privada para {@code toUserId}. */
    public record Message(long id, long fromId, String fromName, long toUserId, long groupId,
                          String text, long time) implements Serializable {
        public boolean isGroup() { return groupId > 0; }
    }

    /** Pedido de entrada em grupo, apresentado ao administrador. */
    public record JoinRequest(long id, long groupId, String groupName,
                              long userId, String userName) implements Serializable {}

    /** Resultado do login: o token identifica a sessão nas chamadas seguintes. */
    public record Login(String token, User user) implements Serializable {}
}
