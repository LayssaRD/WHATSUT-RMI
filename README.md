# WhatsUT — sistema de comunicação interpessoal (Java RMI + JavaFX)

Projeto simples e completo: **servidor** (com painel gráfico), **cliente** (JavaFX), banco **SQLite**,
senhas com **BCrypt**, canal com **TLS** e **callbacks** RMI. Código em ~2.000 linhas, uma interface remota
(`ChatServer`) e uma de callback (`ChatClient`).

## Como rodar
Requisitos: **JDK 17+** e **Maven**.

```bash
mvn compile
mvn javafx:run@server      # abre o painel do servidor
mvn javafx:run@client      # abre um cliente (rode quantos quiser)
```
1. No painel do servidor, confira porta/IP e clique em **Iniciar servidor** (cria `whatsut.p12` e `whatsut.db`).
2. No cliente, clique em **Criar conta**, depois entre. Abra outro cliente para conversar.
3. **Em outra máquina:** copie `whatsut.p12` para a pasta onde o cliente roda, informe o IP do servidor
   e libere a porta (padrão 1099) e as portas dinâmicas do RMI no firewall. No painel, preencha "IP público"
   com o IP da máquina do servidor.

## Requisitos do trabalho → onde estão
| Requisito | Onde |
|---|---|
| Cadastro/login com senha criptografada | `ChatServerImpl.register/login` (hash BCrypt; token de sessão; bloqueio após 5 falhas); canal TLS em `common/Tls` |
| Lista de usuários online | `listUsers` + callback `onUserStatus` |
| Lista de grupos, pedido de entrada, aprovação/recusa pelo criador | `listGroups`, `requestJoin`, `answerJoin`, callback `onJoinRequest` |
| Chat privado e em grupo | `sendPrivate`, `sendGroup`, callback `onMessage` |
| Arquivos no chat privado | `sendFile` → callback `onFile` (destinatário online decide onde salvar) |
| Banir usuário da aplicação (pedido ao servidor) | `requestBan`; decisão na aba "Pedidos de banimento" do painel |
| Banir do grupo (admin do grupo) | `kickFromGroup` |
| Admin sai do grupo: transferir ou eliminar | escolha ao criar o grupo (`transferOnLeave`); `removeFromGroup` |
| Interface moderna (cliente e servidor) | `ClientApp/LoginView/MainView`, `ServerApp`, `whatsut.css` |
| Callbacks e tela de configuração do servidor (pontos extras) | `ChatClient`; painel: porta, IP, banco, limite de arquivo, TLS |
| UML | `docs/uml/*.puml` e `.png` |

## Estrutura
```
common/  ChatServer, ChatClient, Models, ChatException, Tls
server/  ChatServerImpl (regras), Database (SQLite), RmiServer, ServerApp (painel)
client/  ClientApp, LoginView, MainView, ChatCallback
```
Capturas de tela em `docs/screenshots`.

## Observações
- Arquivos são repassados direto ao destinatário **online** e não ficam guardados no servidor.
- O certificado TLS é autoassinado e o mesmo arquivo `.p12` serve de identidade e confiança (suficiente para o trabalho;
  em produção usaria-se uma CA).
