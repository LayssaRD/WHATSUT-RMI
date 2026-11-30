package whatsut.common;

/** Erro de regra de negócio (ex.: "senha incorreta"). A mensagem é mostrada ao usuário. */
public class ChatException extends Exception {
    private static final long serialVersionUID = 1L;

    public ChatException(String message) {
        super(message);
    }
}
