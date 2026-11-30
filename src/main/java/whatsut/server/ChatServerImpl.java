package whatsut.server;

import org.mindrot.jbcrypt.BCrypt;
import whatsut.common.ChatClient;
import whatsut.common.ChatException;
import whatsut.common.ChatServer;
import whatsut.common.Models.*;
import whatsut.server.Database.BanRequest;
import whatsut.server.Database.GroupRow;
import whatsut.server.Database.JoinRow;
import whatsut.server.Database.UserRow;

import java.nio.charset.StandardCharsets;
import java.rmi.RemoteException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * As regras do WhatsUT. Cada método público de {@link ChatServer} é uma chamada RMI feita
 * por um cliente; os métodos do bloco "painel do servidor" são chamados pela janela do servidor.
 */
public class ChatServerImpl implements ChatServer {

    /** Quem está logado: o token identifica o usuário e o callback é o "telefone" para avisá-lo. */
    private record Session(String token, long userId, String name, ChatClient callback) {}

    /** Uma ação a executar no cliente (um callback). */
    private interface Call { void run(ChatClient client) throws RemoteException; }

    private static final String DUMMY_HASH = BCrypt.hashpw("senha-falsa", BCrypt.gensalt(10));
    private static final int HISTORY_LIMIT = 200;

    private final Database db;
    private final Consumer<String> log;
    private volatile long maxFileBytes;

    private final Map<String, Session> byToken = new ConcurrentHashMap<>();
    private final Map<Long, Session> byUser = new ConcurrentHashMap<>();
    private final Map<String, List<Long>> failedLogins = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    /** Uma única thread entrega os callbacks: assim as mensagens chegam na ordem em que foram enviadas. */
    private final ExecutorService callbackThread = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "callbacks");
        t.setDaemon(true);
        return t;
    });

    public ChatServerImpl(Database db, long maxFileBytes, Consumer<String> log) {
        this.db = db;
        this.maxFileBytes = maxFileBytes;
        this.log = log;
    }

    public void setMaxFileBytes(long bytes) {
        this.maxFileBytes = bytes;
    }

    // =====================================================================
    // Autenticação
    // =====================================================================

    @Override
    public User register(String name, String password) throws ChatException {
        String n = name == null ? "" : name.trim();
        if (!n.matches("[A-Za-z0-9_.-]{3,20}")) {
            throw new ChatException("O usuário deve ter de 3 a 20 caracteres: letras, números, ponto, hífen ou _.");
        }
        if (password == null || password.length() < 6 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ChatException("A senha deve ter de 6 a 72 caracteres.");
        }
        // A senha NUNCA é guardada: só o hash BCrypt (com "sal" aleatório embutido).
        String hash = BCrypt.hashpw(password, BCrypt.gensalt(10));

        long id;
        synchronized (db) { // verificar e inserir como uma unidade
            if (db.userByName(n) != null) throw new ChatException("Este nome de usuário já está em uso.");
            id = db.addUser(n, hash);
        }
        User user = new User(id, n, false);
        log.accept("Novo cadastro: " + n);
        notifyAll(c -> c.onUserStatus(user));
        return user;
    }

    @Override
    public Login login(String name, String password, ChatClient callback) throws ChatException {
        if (name == null || password == null || callback == null) throw new ChatException("Informe usuário e senha.");
        String key = name.trim().toLowerCase();
        if (recentFailures(key) >= 5) throw new ChatException("Muitas tentativas. Aguarde 1 minuto e tente de novo.");

        UserRow u = db.userByName(name.trim());
        // Mesmo sem usuário, confere um hash falso: o tempo de resposta não revela se o usuário existe.
        boolean ok = BCrypt.checkpw(password, u == null ? DUMMY_HASH : u.hash()) && u != null;
        if (!ok) {
            failedLogins.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(System.currentTimeMillis());
            throw new ChatException("Usuário ou senha inválidos.");
        }
        failedLogins.remove(key);
        if (u.banned()) {
            throw new ChatException("Sua conta foi banida." + (u.banReason() == null ? "" : " Motivo: " + u.banReason()));
        }

        Session old = byUser.get(u.id());
        if (old != null) {
            if (isAlive(old)) throw new ChatException("Este usuário já está conectado em outro lugar.");
            drop(old, "sessão anterior sem resposta");
        }
        Session s = new Session(newToken(), u.id(), u.name(), callback);
        byToken.put(s.token(), s);
        byUser.put(s.userId(), s);
        log.accept("Login: " + u.name());
        User me = new User(u.id(), u.name(), true);
        notifyAll(c -> c.onUserStatus(me));
        return new Login(s.token(), me);
    }

    @Override
    public void logout(String token) {
        Session s = token == null ? null : byToken.get(token);
        if (s != null) drop(s, "logout");
    }

    private int recentFailures(String key) {
        long now = System.currentTimeMillis();
        return (int) failedLogins.getOrDefault(key, List.of()).stream().filter(t -> now - t < 60_000).count();
    }

    private String newToken() {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    /** Descobre quem está chamando a partir do token. */
    private Session who(String token) throws ChatException {
        Session s = token == null ? null : byToken.get(token);
        if (s == null) throw new ChatException("Sessão inválida. Faça login novamente.");
        return s;
    }

    // =====================================================================
    // Usuários e chat privado
    // =====================================================================

    @Override
    public List<User> listUsers(String token) throws ChatException {
        Session me = who(token);
        return db.allUsers().stream()
                .filter(u -> !u.banned() && u.id() != me.userId())
                .map(u -> new User(u.id(), u.name(), byUser.containsKey(u.id())))
                .toList();
    }

    @Override
    public Message sendPrivate(String token, long toUserId, String text) throws ChatException {
        Session me = who(token);
        String t = clean(text, 2000, "A mensagem");
        activeUser(toUserId, me);
        Message msg = db.addMessage(me.userId(), me.name(), toUserId, 0, t);
        notifyUser(toUserId, c -> c.onMessage(msg));
        return msg;
    }

    @Override
    public List<Message> privateHistory(String token, long otherUserId) throws ChatException {
        Session me = who(token);
        return db.privateHistory(me.userId(), otherUserId, HISTORY_LIMIT);
    }

    /** O arquivo vai direto para o destinatário (que precisa estar online); o servidor não o guarda. */
    @Override
    public void sendFile(String token, long toUserId, String fileName, byte[] data) throws ChatException {
        Session me = who(token);
        activeUser(toUserId, me);
        if (data == null || data.length == 0) throw new ChatException("O arquivo está vazio.");
        if (data.length > maxFileBytes) {
            throw new ChatException("Arquivo maior que o limite do servidor (" + maxFileBytes / (1024 * 1024) + " MB).");
        }
        Session to = byUser.get(toUserId);
        if (to == null) throw new ChatException("O destinatário está offline. Só é possível enviar arquivos a quem está conectado.");

        // Fica só o nome do arquivo, sem pastas (evita nomes como "../../x").
        String name = fileName == null ? "" : fileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();
        if (name.isEmpty()) name = "arquivo";
        try {
            to.callback().onFile(me.name(), name, data); // entrega direta: se falhar, o remetente fica sabendo
        } catch (RemoteException e) {
            drop(to, "cliente sem resposta");
            throw new ChatException("Não foi possível entregar o arquivo: o destinatário não respondeu.");
        }
        log.accept("Arquivo \"" + name + "\" (" + data.length / 1024 + " KB) de " + me.name() + " para " + to.name());
    }

    // =====================================================================
    // Grupos
    // =====================================================================

    @Override
    public List<Group> listGroups(String token) throws ChatException {
        return db.groupsFor(who(token).userId());
    }

    @Override
    public Group createGroup(String token, String name, boolean transferOnLeave) throws ChatException {
        Session me = who(token);
        String n = clean(name, 30, "O nome do grupo");
        long id;
        synchronized (db) {
            if (db.groupByName(n) != null) throw new ChatException("Já existe um grupo com este nome.");
            id = db.createGroup(n, me.userId(), transferOnLeave);
        }
        log.accept("Grupo criado: \"" + n + "\" por " + me.name()
                + (transferOnLeave ? " (se o admin sair: passa a administração)" : " (se o admin sair: elimina o grupo)"));
        notifyAll(ChatClient::onGroupsChanged);
        return db.groupFor(id, me.userId());
    }

    @Override
    public void requestJoin(String token, long groupId) throws ChatException {
        Session me = who(token);
        GroupRow g = group(groupId);
        if (db.isMember(g.id(), me.userId())) throw new ChatException("Você já participa deste grupo.");
        if (db.isBannedFromGroup(g.id(), me.userId())) throw new ChatException("Você foi banido deste grupo e não pode pedir entrada.");
        if (db.hasPendingJoin(g.id(), me.userId())) throw new ChatException("Você já pediu para entrar neste grupo.");

        long id = db.addJoinRequest(g.id(), me.userId());
        log.accept(me.name() + " pediu para entrar em \"" + g.name() + "\"");
        JoinRequest req = new JoinRequest(id, g.id(), g.name(), me.userId(), me.name());
        notifyUser(g.adminId(), c -> c.onJoinRequest(req)); // callback para o administrador
    }

    @Override
    public List<JoinRequest> pendingRequests(String token, long groupId) throws ChatException {
        Session me = who(token);
        requireAdmin(group(groupId), me);
        return db.pendingRequests(groupId);
    }

    @Override
    public void answerJoin(String token, long requestId, boolean approve) throws ChatException {
        Session me = who(token);
        JoinRow req = db.joinRequest(requestId);
        if (req == null) throw new ChatException("Pedido não encontrado.");
        GroupRow g = group(req.groupId());
        requireAdmin(g, me);
        if (!db.resolveJoin(req, approve)) throw new ChatException("Este pedido já foi respondido.");

        log.accept("Pedido #" + requestId + " em \"" + g.name() + "\" " + (approve ? "aprovado" : "recusado") + " por " + me.name());
        notifyUser(req.userId(), c -> c.onNotice("Seu pedido para entrar em \"" + g.name() + "\" foi "
                + (approve ? "aprovado." : "recusado.")));
        notifyAll(ChatClient::onGroupsChanged);
    }

    @Override
    public List<User> members(String token, long groupId) throws ChatException {
        Session me = who(token);
        requireMember(group(groupId), me);
        return db.members(groupId).stream()
                .map(u -> new User(u.id(), u.name(), byUser.containsKey(u.id())))
                .toList();
    }

    @Override
    public Message sendGroup(String token, long groupId, String text) throws ChatException {
        Session me = who(token);
        String t = clean(text, 2000, "A mensagem");
        requireMember(group(groupId), me);
        Message msg = db.addMessage(me.userId(), me.name(), 0, groupId, t);
        for (UserRow m : db.members(groupId)) {
            if (m.id() != me.userId()) notifyUser(m.id(), c -> c.onMessage(msg));
        }
        return msg;
    }

    @Override
    public List<Message> groupHistory(String token, long groupId) throws ChatException {
        Session me = who(token);
        requireMember(group(groupId), me);
        return db.groupHistory(groupId, HISTORY_LIMIT);
    }

    @Override
    public void leaveGroup(String token, long groupId) throws ChatException {
        Session me = who(token);
        GroupRow g = group(groupId);
        requireMember(g, me);
        removeFromGroup(g, me.userId());
    }

    @Override
    public void kickFromGroup(String token, long groupId, long userId) throws ChatException {
        Session me = who(token);
        GroupRow g = group(groupId);
        requireAdmin(g, me);
        if (userId == me.userId()) throw new ChatException("O administrador não pode se expulsar. Use \"Sair do grupo\".");
        if (!db.isMember(g.id(), userId)) throw new ChatException("Este usuário não é membro do grupo.");

        db.banFromGroup(g.id(), userId);
        log.accept("Usuário #" + userId + " expulso de \"" + g.name() + "\" por " + me.name());
        notifyUser(userId, c -> c.onNotice("Você foi removido do grupo \"" + g.name() + "\" pelo administrador."));
        notifyAll(ChatClient::onGroupsChanged);
    }

    /**
     * Tira o usuário do grupo. Se ele era o administrador, vale a regra escolhida na criação do grupo:
     * passar a administração ao membro mais antigo, ou eliminar o grupo.
     */
    private void removeFromGroup(GroupRow g, long userId) throws ChatException {
        List<UserRow> others = db.members(g.id()).stream().filter(m -> m.id() != userId).toList();

        if (g.adminId() == userId) {
            UserRow next = g.transferOnLeave() ? db.oldestMember(g.id(), userId) : null;
            if (next == null) { // regra "eliminar" (ou ninguém sobrou para assumir)
                db.deleteGroup(g.id());
                for (UserRow m : others) {
                    notifyUser(m.id(), c -> c.onNotice("O grupo \"" + g.name() + "\" foi eliminado porque o administrador saiu."));
                }
                log.accept("Grupo \"" + g.name() + "\" eliminado (o administrador saiu)");
            } else { // regra "transferir"
                db.passAdminAndRemove(g.id(), userId, next.id());
                for (UserRow m : others) {
                    notifyUser(m.id(), c -> c.onNotice(next.name() + " agora é o administrador de \"" + g.name() + "\"."));
                }
                log.accept("Grupo \"" + g.name() + "\": novo administrador " + next.name());
            }
        } else {
            db.removeMember(g.id(), userId);
        }
        notifyAll(ChatClient::onGroupsChanged);
    }

    // =====================================================================
    // Banimento da aplicação (pedido do usuário, decisão do servidor)
    // =====================================================================

    @Override
    public void requestBan(String token, long userId, String reason) throws ChatException {
        Session me = who(token);
        UserRow target = activeUser(userId, me);
        if (db.hasPendingBan(me.userId(), target.id())) {
            throw new ChatException("Você já pediu o banimento deste usuário. Aguarde a decisão do administrador.");
        }
        String why = reason == null ? "" : reason.trim();
        db.addBanRequest(me.userId(), target.id(), why.length() > 200 ? why.substring(0, 200) : why);
        log.accept("ATENÇÃO: " + me.name() + " pediu o banimento de " + target.name() + (why.isEmpty() ? "" : " — " + why));
    }

    // =====================================================================
    // Painel do servidor (chamado pela janela do servidor, não pelos clientes)
    // =====================================================================

    public List<UserRow> allUsers() throws ChatException {
        return db.allUsers();
    }

    public boolean isOnline(long userId) {
        return byUser.containsKey(userId);
    }

    /** Todos os grupos (visão neutra, sem relação com ninguém). */
    public List<Group> allGroups() throws ChatException {
        return db.groupsFor(0);
    }

    public List<BanRequest> pendingBans() throws ChatException {
        return db.pendingBans();
    }

    /** O administrador do servidor decide um pedido de banimento. */
    public void answerBan(long requestId, boolean approve) throws ChatException {
        BanRequest req = db.banRequest(requestId);
        if (req == null || !db.closeBanRequest(requestId, approve)) throw new ChatException("Pedido já respondido.");
        if (approve) {
            banUser(req.targetId(), "Banido após pedido de " + req.requesterName()
                    + (req.reason() == null || req.reason().isBlank() ? "." : ": " + req.reason()));
        } else {
            log.accept("Pedido de banimento contra " + req.targetName() + " rejeitado");
        }
    }

    /** Bane da aplicação: marca no banco, tira dos grupos e desconecta (com o callback onBanned). */
    public void banUser(long userId, String reason) throws ChatException {
        UserRow u = db.userById(userId);
        if (u == null) throw new ChatException("Usuário não encontrado.");
        if (u.banned()) return;
        String why = reason == null || reason.isBlank() ? "Banido pelo administrador do servidor." : reason;

        db.setBanned(userId, true, why);
        db.closeBanRequestsFor(userId);
        for (GroupRow g : db.groupsOf(userId)) removeFromGroup(g, userId);
        log.accept("Usuário banido da aplicação: " + u.name() + " — " + why);

        Session s = byUser.get(userId);
        if (s != null) {
            callbackThread.execute(() -> {
                try {
                    s.callback().onBanned(why);
                } catch (RemoteException ignored) {
                    // cliente já caiu; encerra mesmo assim
                }
                drop(s, "banido");
            });
        }
    }

    public void unbanUser(long userId) throws ChatException {
        UserRow u = db.userById(userId);
        if (u == null || !u.banned()) return;
        db.setBanned(userId, false, null);
        log.accept("Usuário desbanido: " + u.name());
    }

    /** Chamado a cada 15 s: quem não responde ao ping é desconectado. */
    public void heartbeat() {
        for (Session s : byUser.values()) {
            sendCallback(s, c -> {
                if (!c.ping()) throw new RemoteException("ping recusado");
            });
        }
    }

    /** Avisa os clientes que o servidor vai parar. */
    public void shutdown() {
        notifyAll(ChatClient::onServerStop);
        callbackThread.shutdown();
        try {
            callbackThread.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        byToken.clear();
        byUser.clear();
    }

    // =====================================================================
    // Apoio
    // =====================================================================

    private GroupRow group(long id) throws ChatException {
        GroupRow g = db.groupById(id);
        if (g == null) throw new ChatException("Grupo não encontrado.");
        return g;
    }

    private void requireMember(GroupRow g, Session me) throws ChatException {
        if (!db.isMember(g.id(), me.userId())) throw new ChatException("Você não é membro deste grupo.");
    }

    private void requireAdmin(GroupRow g, Session me) throws ChatException {
        if (g.adminId() != me.userId()) throw new ChatException("Só o administrador do grupo pode fazer isso.");
    }

    /** Usuário que existe, não foi banido e não é o próprio chamador. */
    private UserRow activeUser(long id, Session me) throws ChatException {
        if (id == me.userId()) throw new ChatException("Você não pode fazer isso consigo mesmo.");
        UserRow u = db.userById(id);
        if (u == null) throw new ChatException("Usuário não encontrado.");
        if (u.banned()) throw new ChatException("Este usuário foi banido.");
        return u;
    }

    private static String clean(String text, int max, String what) throws ChatException {
        String v = text == null ? "" : text.trim();
        if (v.isEmpty()) throw new ChatException(what + " não pode ficar vazio.");
        if (v.length() > max) throw new ChatException(what + " deve ter no máximo " + max + " caracteres.");
        return v;
    }

    private boolean isAlive(Session s) {
        try {
            return s.callback().ping();
        } catch (RemoteException e) {
            return false;
        }
    }

    // ---- Envio de callbacks ----

    private void notifyUser(long userId, Call call) {
        Session s = byUser.get(userId);
        if (s != null) sendCallback(s, call);
    }

    private void notifyAll(Call call) {
        for (Session s : byUser.values()) sendCallback(s, call);
    }

    /** Se o cliente não responde (RemoteException), considera que caiu e encerra a sessão dele. */
    private void sendCallback(Session s, Call call) {
        callbackThread.execute(() -> {
            try {
                call.run(s.callback());
            } catch (RemoteException e) {
                drop(s, "cliente sem resposta");
            }
        });
    }

    private void drop(Session s, String why) {
        if (!byToken.remove(s.token(), s)) return; // já tinha saído
        byUser.remove(s.userId(), s);
        log.accept("Logout: " + s.name() + " (" + why + ")");
        User offline = new User(s.userId(), s.name(), false);
        notifyAll(c -> c.onUserStatus(offline));
    }
}
