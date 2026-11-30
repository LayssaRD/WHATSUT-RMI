package whatsut.common;

import javax.rmi.ssl.SslRMIClientSocketFactory;
import javax.rmi.ssl.SslRMIServerSocketFactory;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Path;
import java.rmi.server.RMIClientSocketFactory;
import java.rmi.server.RMIServerSocketFactory;

/**
 * Criptografia do canal (TLS). O servidor cria um certificado autoassinado no arquivo
 * whatsut.p12 e o cliente usa uma CÓPIA desse mesmo arquivo para confiar no servidor.
 * (Projeto didático: o mesmo arquivo serve de identidade e de lista de confiança.)
 */
public final class Tls {
    private Tls() {}

    public static final String FILE = "whatsut.p12";
    private static final String PASSWORD = "whatsut-lab";

    public static File file() {
        return new File(FILE);
    }

    /** Servidor: cria o certificado na primeira vez, usando o keytool que vem com o JDK. */
    public static void ensureKeystore() throws IOException, InterruptedException {
        if (file().exists()) return;
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "whatsut",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "3650",
                "-storetype", "PKCS12", "-keystore", file().getPath(), "-storepass", PASSWORD,
                "-dname", "CN=WhatsUT", "-ext", "san=dns:localhost,ip:127.0.0.1")
                .redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new IOException("Não foi possível criar o certificado: " + output);
    }

    /** Servidor e cliente: aponta o Java para o certificado. Chamar antes de abrir qualquer conexão. */
    public static void configure() throws FileNotFoundException {
        if (!file().exists()) {
            throw new FileNotFoundException("Arquivo " + FILE + " não encontrado. "
                    + "Copie-o da pasta do servidor para a pasta deste programa.");
        }
        String path = file().getAbsolutePath();
        System.setProperty("javax.net.ssl.keyStore", path);
        System.setProperty("javax.net.ssl.keyStorePassword", PASSWORD);
        System.setProperty("javax.net.ssl.keyStoreType", "PKCS12");
        System.setProperty("javax.net.ssl.trustStore", path);
        System.setProperty("javax.net.ssl.trustStorePassword", PASSWORD);
        System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
    }

    public static RMIClientSocketFactory clientFactory() {
        return new SslRMIClientSocketFactory();
    }

    public static RMIServerSocketFactory serverFactory() {
        return new SslRMIServerSocketFactory();
    }
}
