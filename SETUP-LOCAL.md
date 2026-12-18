# Setup local sem Docker

Instale o JDK 17 ou superior, Node.js 22 ou superior (com npm) e PostgreSQL 16 ou superior.
O PostgreSQL precisa estar em execução em `127.0.0.1:5432` e o cliente `psql` precisa
estar no PATH. Na raiz do repositório, execute:

```sh
npm run setup
```

O setup provisiona o banco e o usuário `mercadinho` quando necessário. O `psql` pode
pedir a senha do administrador local. Caso seu usuário administrativo tenha outro nome,
defina `MERCADINHO_PG_ADMIN` antes de executar. O setup instala os workspaces com
`npm ci`, prepara `apps/api/certs/` (fora do Git), empacota a API com o Maven Wrapper e
sobe a API temporariamente para rodar o Flyway e verificar a saúde do banco.

As senhas geradas ficam em `.env.native.json`, ignorado pelo Git. Use o e-mail e a
senha de bootstrap desse arquivo para entrar em um **banco novo**. O Mercadinho usa
tokens de sessão opacos emitidos pela API, então o setup gera senhas de banco e do
administrador inicial. Uma segunda execução preserva o arquivo e os dados. Se existir
um banco nativo `mercadinho`, ajuste `DB_PASSWORD` no arquivo para a senha do usuário
`mercadinho` e execute novamente. Dados do PostgreSQL em Docker precisam ser migrados
por backup e restauração para aparecer no banco nativo.

| Comando | Resultado |
| --- | --- |
| `npm run dev:server` | Compila e inicia a API em `http://127.0.0.1:8080`. |
| `npm run dev:web` | Inicia Web/PWA em `http://localhost:5173` com proxy para a API. |
| `npm run dev:electron` | Compila o Web e abre o Electron. |
| `npm run dev:mobile` | Inicia o Expo. Para celular físico, defina `EXPO_PUBLIC_API_URL` com o endereço de rede da API e `SERVER_ADDRESS=0.0.0.0` ao iniciar o servidor, em rede de desenvolvimento. |
| `npm run build:electron` | No Windows, gera o instalador em `apps/desktop/release/`. O aplicativo conecta à URL da API configurada no terminal. |

Execute cada cliente em um terminal separado enquanto a API estiver rodando.
A suíte de integração baseada em Testcontainers continua usando o ambiente descrito
no README principal.
