package whatsut.server;

import whatsut.common.ChatException;
import whatsut.common.Models.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Todo o acesso ao banco SQLite fica nesta classe. Usa uma única conexão e todos os métodos
 * são "synchronized": só uma thread mexe no banco por vez (simples e seguro para este projeto).
 */
public class Database {

    // ---- Linhas do banco que só o servidor enxerga (têm o hash da senha etc.) ----
    public record UserRow(long id, String name, String hash, boolean banned, String banReason) {}
    public record GroupRow(long id, String name, long adminId, boolean transferOnLeave) {}
    public record JoinRow(long id, long groupId, long userId, String status) {}
    public record BanRequest(long id, long requesterId, String requesterName,
                             long targetId, String targetName, String reason, long time) {}

    private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }

    /** Bloco que roda dentro de uma transação. */
    public interface Work { void run() throws ChatException; }

    private final Connection conn;

    public Database(String file) throws ChatException {
        this.conn = connect(file);
    }

    private static Connection connect(String file) throws ChatException {
        try {
            Class.forName("org.sqlite.JDBC"); // carrega o driver (mostra o erro real se faltar algo)
            Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
            try (Statement st = c.createStatement()) {
                st.execute("PRAGMA foreign_keys = ON");
                for (String sql : SCHEMA.split(";")) {
                    if (!sql.isBlank()) st.execute(sql);
                }
            }
            return c;
        } catch (ClassNotFoundException | SQLException e) {
            throw new ChatException("Não foi possível abrir o banco de dados: " + e.getMessage());
        }
    }

    public synchronized void close() {
        try {
            conn.close();
        } catch (SQLException ignored) {
            // já fechado
        }
    }

    private static final String SCHEMA = """
            CREATE TABLE IF NOT EXISTS users (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                name          TEXT    NOT NULL UNIQUE COLLATE NOCASE,
                password_hash TEXT    NOT NULL,
                banned        INTEGER NOT NULL DEFAULT 0,
                ban_reason    TEXT
            );
            CREATE TABLE IF NOT EXISTS groups (
                id                INTEGER PRIMARY KEY AUTOINCREMENT,
                name              TEXT    NOT NULL UNIQUE COLLATE NOCASE,
                admin_id          INTEGER NOT NULL REFERENCES users(id),
                transfer_on_leave INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS group_members (
                group_id  INTEGER NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
                user_id   INTEGER NOT NULL REFERENCES users(id),
                joined_at INTEGER NOT NULL,
                PRIMARY KEY (group_id, user_id)
            );
            CREATE TABLE IF NOT EXISTS join_requests (
                id       INTEGER PRIMARY KEY AUTOINCREMENT,
                group_id INTEGER NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
                user_id  INTEGER NOT NULL REFERENCES users(id),
                status   TEXT    NOT NULL DEFAULT 'PENDING'
            );
            CREATE TABLE IF NOT EXISTS group_bans (
                group_id INTEGER NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
                user_id  INTEGER NOT NULL REFERENCES users(id),
                PRIMARY KEY (group_id, user_id)
            );
            CREATE TABLE IF NOT EXISTS messages (
                id         INTEGER PRIMARY KEY AUTOINCREMENT,
                from_id    INTEGER NOT NULL REFERENCES users(id),
                to_user_id INTEGER NOT NULL DEFAULT 0,
                group_id   INTEGER NOT NULL DEFAULT 0,
                text       TEXT    NOT NULL,
                time       INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS ban_requests (
                id           INTEGER PRIMARY KEY AUTOINCREMENT,
                requester_id INTEGER NOT NULL REFERENCES users(id),
                target_id    INTEGER NOT NULL REFERENCES users(id),
                reason       TEXT,
                status       TEXT    NOT NULL DEFAULT 'PENDING',
                time         INTEGER NOT NULL
            )
            """;

    // =====================================================================
    // Ferramentas internas
    // =====================================================================

    private PreparedStatement prepare(String sql, Object... params) throws SQLException {
        PreparedStatement ps = conn.prepareStatement(sql);
        for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
        return ps;
    }

    private <T> List<T> query(String sql, Mapper<T> mapper, Object... params) throws ChatException {
        try (PreparedStatement ps = prepare(sql, params); ResultSet rs = ps.executeQuery()) {
            List<T> list = new ArrayList<>();
            while (rs.next()) list.add(mapper.map(rs));
            return list;
        } catch (SQLException e) {
            throw error(e);
        }
    }

    /** Primeiro resultado ou null. */
    private <T> T first(String sql, Mapper<T> mapper, Object... params) throws ChatException {
        List<T> list = query(sql, mapper, params);
        return list.isEmpty() ? null : list.get(0);
    }

    /** INSERT / UPDATE / DELETE: devolve quantas linhas mudaram. */
    private int update(String sql, Object... params) throws ChatException {
        try (PreparedStatement ps = prepare(sql, params)) {
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw error(e);
        }
    }

    /** INSERT que devolve o id criado. */
    private long insert(String sql, Object... params) throws ChatException {
        update(sql, params);
        Long id = first("SELECT last_insert_rowid()", rs -> rs.getLong(1));
        return id == null ? -1 : id;
    }

    private static ChatException error(SQLException e) {
        System.err.println("Erro de banco: " + e.getMessage());
        return new ChatException("Erro interno no banco de dados.");
    }

    /** Executa vários comandos como uma unidade: ou tudo é gravado, ou nada. */
    public synchronized void transaction(Work work) throws ChatException {
        try {
            conn.setAutoCommit(false);
            work.run();
            conn.commit();
        } catch (ChatException | RuntimeException e) {
            rollback();
            throw e;
        } catch (SQLException e) {
            rollback();
            throw error(e);
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ignored) {
                // sem ação
            }
        }
    }

    private void rollback() {
        try {
            conn.rollback();
        } catch (SQLException ignored) {
            // sem ação
        }
    }

    private static UserRow userRow(ResultSet rs) throws SQLException {
        return new UserRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4) == 1, rs.getString(5));
    }

    // =====================================================================
    // Usuários
    // =====================================================================

    public synchronized long addUser(String name, String hash) throws ChatException {
        return insert("INSERT INTO users(name, password_hash) VALUES (?, ?)", name, hash);
    }

    public synchronized UserRow userById(long id) throws ChatException {
        return first("SELECT id, name, password_hash, banned, ban_reason FROM users WHERE id = ?",
                Database::userRow, id);
    }

    public synchronized UserRow userByName(String name) throws ChatException {
        return first("SELECT id, name, password_hash, banned, ban_reason FROM users WHERE name = ?",
                Database::userRow, name);
    }

    public synchronized List<UserRow> allUsers() throws ChatException {
        return query("SELECT id, name, password_hash, banned, ban_reason FROM users ORDER BY name",
                Database::userRow);
    }

    public synchronized void setBanned(long id, boolean banned, String reason) throws ChatException {
        update("UPDATE users SET banned = ?, ban_reason = ? WHERE id = ?", banned ? 1 : 0, banned ? reason : null, id);
    }

    // =====================================================================
    // Grupos
    // =====================================================================

    /**
     * Grupos vistos por {@code viewer}: o CASE calcula a relação dele com cada grupo.
     * Com groupId = 0 devolve todos os grupos; com groupId ≠ 0 devolve só aquele.
     */
    private static final String GROUP_VIEW = """
            SELECT g.id, g.name, a.name, g.transfer_on_leave,
                   (SELECT COUNT(*) FROM group_members m WHERE m.group_id = g.id),
                   CASE WHEN g.admin_id = ?
                        THEN (SELECT COUNT(*) FROM join_requests r
                              WHERE r.group_id = g.id AND r.status = 'PENDING')
                        ELSE 0 END,
                   CASE WHEN g.admin_id = ? THEN 'ADMIN'
                        WHEN EXISTS (SELECT 1 FROM group_members m
                                     WHERE m.group_id = g.id AND m.user_id = ?) THEN 'MEMBER'
                        WHEN EXISTS (SELECT 1 FROM group_bans b
                                     WHERE b.group_id = g.id AND b.user_id = ?) THEN 'BANNED'
                        WHEN EXISTS (SELECT 1 FROM join_requests r
                                     WHERE r.group_id = g.id AND r.user_id = ? AND r.status = 'PENDING') THEN 'PENDING'
                        ELSE 'NONE' END
            FROM groups g JOIN users a ON a.id = g.admin_id
            WHERE (? = 0 OR g.id = ?)
            ORDER BY g.name
            """;

    private static Group groupView(ResultSet rs) throws SQLException {
        return new Group(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4) == 1,
                rs.getInt(5), rs.getInt(6), Role.valueOf(rs.getString(7)));
    }

    public synchronized List<Group> groupsFor(long viewer) throws ChatException {
        return query(GROUP_VIEW, Database::groupView, viewer, viewer, viewer, viewer, viewer, 0L, 0L);
    }

    public synchronized Group groupFor(long groupId, long viewer) throws ChatException {
        return first(GROUP_VIEW, Database::groupView, viewer, viewer, viewer, viewer, viewer, groupId, groupId);
    }

    private static GroupRow groupRow(ResultSet rs) throws SQLException {
        return new GroupRow(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getInt(4) == 1);
    }

    public synchronized GroupRow groupById(long id) throws ChatException {
        return first("SELECT id, name, admin_id, transfer_on_leave FROM groups WHERE id = ?",
                Database::groupRow, id);
    }

    public synchronized GroupRow groupByName(String name) throws ChatException {
        return first("SELECT id, name, admin_id, transfer_on_leave FROM groups WHERE name = ?",
                Database::groupRow, name);
    }

    /** Grupos de que o usuário participa. */
    public synchronized List<GroupRow> groupsOf(long userId) throws ChatException {
        return query("""
                SELECT g.id, g.name, g.admin_id, g.transfer_on_leave
                FROM groups g JOIN group_members m ON m.group_id = g.id
                WHERE m.user_id = ?
                """, Database::groupRow, userId);
    }

    /** Cria o grupo e já coloca o criador como administrador e membro. */
    public synchronized long createGroup(String name, long adminId, boolean transferOnLeave) throws ChatException {
        long[] id = new long[1];
        transaction(() -> {
            id[0] = insert("INSERT INTO groups(name, admin_id, transfer_on_leave) VALUES (?, ?, ?)",
                    name, adminId, transferOnLeave ? 1 : 0);
            update("INSERT INTO group_members(group_id, user_id, joined_at) VALUES (?, ?, ?)",
                    id[0], adminId, System.currentTimeMillis());
        });
        return id[0];
    }

    public synchronized void deleteGroup(long groupId) throws ChatException {
        transaction(() -> {
            update("DELETE FROM messages WHERE group_id = ?", groupId);
            update("DELETE FROM groups WHERE id = ?", groupId); // apaga membros e pedidos em cascata
        });
    }

    // ---- Membros ----

    /** Membros em ordem de entrada (o mais antigo primeiro). */
    public synchronized List<UserRow> members(long groupId) throws ChatException {
        return query("""
                SELECT u.id, u.name, u.password_hash, u.banned, u.ban_reason
                FROM group_members m JOIN users u ON u.id = m.user_id
                WHERE m.group_id = ? ORDER BY m.joined_at, u.id
                """, Database::userRow, groupId);
    }

    public synchronized boolean isMember(long groupId, long userId) throws ChatException {
        return first("SELECT 1 FROM group_members WHERE group_id = ? AND user_id = ?",
                rs -> 1, groupId, userId) != null;
    }

    public synchronized boolean isBannedFromGroup(long groupId, long userId) throws ChatException {
        return first("SELECT 1 FROM group_bans WHERE group_id = ? AND user_id = ?",
                rs -> 1, groupId, userId) != null;
    }

    /** O membro mais antigo, sem contar {@code excludeId} nem usuários banidos do servidor. */
    public synchronized UserRow oldestMember(long groupId, long excludeId) throws ChatException {
        return first("""
                SELECT u.id, u.name, u.password_hash, u.banned, u.ban_reason
                FROM group_members m JOIN users u ON u.id = m.user_id
                WHERE m.group_id = ? AND m.user_id <> ? AND u.banned = 0
                ORDER BY m.joined_at, u.id LIMIT 1
                """, Database::userRow, groupId, excludeId);
    }

    public synchronized void removeMember(long groupId, long userId) throws ChatException {
        update("DELETE FROM group_members WHERE group_id = ? AND user_id = ?", groupId, userId);
    }

    /** Remove do grupo e impede de pedir entrada de novo. */
    public synchronized void banFromGroup(long groupId, long userId) throws ChatException {
        transaction(() -> {
            removeMember(groupId, userId);
            update("INSERT OR IGNORE INTO group_bans(group_id, user_id) VALUES (?, ?)", groupId, userId);
        });
    }

    /** O administrador sai e a administração passa a outro, de uma vez só. */
    public synchronized void passAdminAndRemove(long groupId, long leavingId, long newAdminId) throws ChatException {
        transaction(() -> {
            update("UPDATE groups SET admin_id = ? WHERE id = ?", newAdminId, groupId);
            removeMember(groupId, leavingId);
        });
    }

    // ---- Pedidos de entrada ----

    public synchronized boolean hasPendingJoin(long groupId, long userId) throws ChatException {
        return first("SELECT 1 FROM join_requests WHERE group_id = ? AND user_id = ? AND status = 'PENDING'",
                rs -> 1, groupId, userId) != null;
    }

    public synchronized long addJoinRequest(long groupId, long userId) throws ChatException {
        return insert("INSERT INTO join_requests(group_id, user_id) VALUES (?, ?)", groupId, userId);
    }

    public synchronized JoinRow joinRequest(long id) throws ChatException {
        return first("SELECT id, group_id, user_id, status FROM join_requests WHERE id = ?",
                rs -> new JoinRow(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4)), id);
    }

    public synchronized List<JoinRequest> pendingRequests(long groupId) throws ChatException {
        return query("""
                SELECT r.id, r.group_id, g.name, r.user_id, u.name
                FROM join_requests r
                JOIN groups g ON g.id = r.group_id
                JOIN users  u ON u.id = r.user_id
                WHERE r.group_id = ? AND r.status = 'PENDING' ORDER BY r.id
                """, rs -> new JoinRequest(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getLong(4), rs.getString(5)), groupId);
    }

    /** Aprova ou recusa; se aprovou, já inclui o membro. Devolve false se já tinha sido respondido. */
    public synchronized boolean resolveJoin(JoinRow req, boolean approve) throws ChatException {
        boolean[] changed = new boolean[1];
        transaction(() -> {
            changed[0] = update("UPDATE join_requests SET status = ? WHERE id = ? AND status = 'PENDING'",
                    approve ? "APPROVED" : "REJECTED", req.id()) > 0;
            if (changed[0] && approve) {
                update("INSERT OR IGNORE INTO group_members(group_id, user_id, joined_at) VALUES (?, ?, ?)",
                        req.groupId(), req.userId(), System.currentTimeMillis());
            }
        });
        return changed[0];
    }

    // =====================================================================
    // Mensagens
    // =====================================================================

    private static Message message(ResultSet rs) throws SQLException {
        return new Message(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4),
                rs.getLong(5), rs.getString(6), rs.getLong(7));
    }

    /** Grava a mensagem: {@code groupId > 0} para grupo, senão privada para {@code toUserId}. */
    public synchronized Message addMessage(long fromId, String fromName, long toUserId, long groupId, String text)
            throws ChatException {
        long time = System.currentTimeMillis();
        long id = insert("INSERT INTO messages(from_id, to_user_id, group_id, text, time) VALUES (?, ?, ?, ?, ?)",
                fromId, toUserId, groupId, text, time);
        return new Message(id, fromId, fromName, toUserId, groupId, text, time);
    }

    /** As últimas {@code limit} mensagens entre dois usuários, da mais antiga à mais nova. */
    public synchronized List<Message> privateHistory(long userA, long userB, int limit) throws ChatException {
        return query("""
                SELECT * FROM (
                    SELECT m.id, m.from_id, u.name, m.to_user_id, m.group_id, m.text, m.time
                    FROM messages m JOIN users u ON u.id = m.from_id
                    WHERE m.group_id = 0
                      AND ((m.from_id = ? AND m.to_user_id = ?) OR (m.from_id = ? AND m.to_user_id = ?))
                    ORDER BY m.id DESC LIMIT ?
                ) ORDER BY 1
                """, Database::message, userA, userB, userB, userA, limit);
    }

    public synchronized List<Message> groupHistory(long groupId, int limit) throws ChatException {
        return query("""
                SELECT * FROM (
                    SELECT m.id, m.from_id, u.name, m.to_user_id, m.group_id, m.text, m.time
                    FROM messages m JOIN users u ON u.id = m.from_id
                    WHERE m.group_id = ?
                    ORDER BY m.id DESC LIMIT ?
                ) ORDER BY 1
                """, Database::message, groupId, limit);
    }

    // =====================================================================
    // Pedidos de banimento da aplicação
    // =====================================================================

    private static BanRequest banRequest(ResultSet rs) throws SQLException {
        return new BanRequest(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4),
                rs.getString(5), rs.getString(6), rs.getLong(7));
    }

    public synchronized long addBanRequest(long requesterId, long targetId, String reason) throws ChatException {
        return insert("INSERT INTO ban_requests(requester_id, target_id, reason, time) VALUES (?, ?, ?, ?)",
                requesterId, targetId, reason, System.currentTimeMillis());
    }

    public synchronized boolean hasPendingBan(long requesterId, long targetId) throws ChatException {
        return first("SELECT 1 FROM ban_requests WHERE requester_id = ? AND target_id = ? AND status = 'PENDING'",
                rs -> 1, requesterId, targetId) != null;
    }

    public synchronized List<BanRequest> pendingBans() throws ChatException {
        return query("""
                SELECT b.id, b.requester_id, r.name, b.target_id, t.name, b.reason, b.time
                FROM ban_requests b
                JOIN users r ON r.id = b.requester_id
                JOIN users t ON t.id = b.target_id
                WHERE b.status = 'PENDING' ORDER BY b.id
                """, Database::banRequest);
    }

    public synchronized BanRequest banRequest(long id) throws ChatException {
        return first("""
                SELECT b.id, b.requester_id, r.name, b.target_id, t.name, b.reason, b.time
                FROM ban_requests b
                JOIN users r ON r.id = b.requester_id
                JOIN users t ON t.id = b.target_id
                WHERE b.id = ?
                """, Database::banRequest, id);
    }

    /** Devolve false se o pedido já tinha sido respondido. */
    public synchronized boolean closeBanRequest(long id, boolean approved) throws ChatException {
        return update("UPDATE ban_requests SET status = ? WHERE id = ? AND status = 'PENDING'",
                approved ? "APPROVED" : "REJECTED", id) > 0;
    }

    /** Fecha todos os pedidos pendentes contra o mesmo usuário (ele já foi banido). */
    public synchronized void closeBanRequestsFor(long targetId) throws ChatException {
        update("UPDATE ban_requests SET status = 'APPROVED' WHERE target_id = ? AND status = 'PENDING'", targetId);
    }
}
