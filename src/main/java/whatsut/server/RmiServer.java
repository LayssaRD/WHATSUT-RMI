package whatsut.server;

import whatsut.common.ChatServer;
import whatsut.common.Tls;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Liga e desliga o servidor RMI (registry + objeto remoto + banco). */
public class RmiServer {

    private Database db;
    private ChatServerImpl impl;
    private Registry registry;
    private ScheduledExecutorService heartbeat;

    public boolean isRunning() {
        return impl != null;
    }

    public ChatServerImpl impl() {
        return impl;
    }

    public synchronized void start(int port, String publicHost, String dbFile, long maxFileMb, boolean tls,
                                   Consumer<String> log) throws Exception {
        // Evita que um cliente travado segure o servidor esperando resposta para sempre.
        System.setProperty("sun.rmi.transport.tcp.responseTimeout", "8000");
        System.setProperty("sun.rmi.transport.tcp.handshakeTimeout", "8000");
        // Endereço que os clientes recebem para voltar a falar com o servidor (importante em rede).
        if (publicHost == null || publicHost.isBlank()) System.clearProperty("java.rmi.server.hostname");
        else System.setProperty("java.rmi.server.hostname", publicHost.trim());

        if (tls) {
            Tls.ensureKeystore();
            Tls.configure();
        }
        db = new Database(dbFile);
        impl = new ChatServerImpl(db, maxFileMb * 1024 * 1024, log);
        try {
            if (tls) {
                registry = LocateRegistry.createRegistry(port, Tls.clientFactory(), Tls.serverFactory());
                registry.rebind(ChatServer.NAME,
                        UnicastRemoteObject.exportObject(impl, 0, Tls.clientFactory(), Tls.serverFactory()));
            } else {
                registry = LocateRegistry.createRegistry(port);
                registry.rebind(ChatServer.NAME, UnicastRemoteObject.exportObject(impl, 0));
            }
        } catch (Exception e) {
            cleanUp();
            throw e;
        }
        heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "heartbeat");
            t.setDaemon(true);
            return t;
        });
        ChatServerImpl current = impl;
        heartbeat.scheduleWithFixedDelay(current::heartbeat, 15, 15, TimeUnit.SECONDS);
        log.accept("Servidor iniciado na porta " + port + (tls ? " (TLS ligado)" : " (SEM criptografia de canal)"));
    }

    public synchronized void stop(Consumer<String> log) {
        if (impl == null) return;
        log.accept("Parando o servidor...");
        cleanUp();
        log.accept("Servidor parado.");
    }

    private void cleanUp() {
        if (heartbeat != null) heartbeat.shutdownNow();
        heartbeat = null;
        if (impl != null) {
            impl.shutdown();
            try {
                UnicastRemoteObject.unexportObject(impl, true);
            } catch (Exception ignored) {
                // já removido
            }
        }
        if (registry != null) {
            try {
                UnicastRemoteObject.unexportObject(registry, true);
            } catch (Exception ignored) {
                // já removido
            }
        }
        if (db != null) db.close();
        impl = null;
        registry = null;
        db = null;
    }
}
