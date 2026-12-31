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

## Instalador Windows com API e Java incluídos

No Windows x64 de desenvolvimento, defina `JAVA_HOME` para um JDK x64 com
`jlink` e `jmods`. Na raiz, rode `npm ci` e `npm run build:installer`.
Também é possível usar `build-installer.bat` ou `build-installer.ps1`.
O resultado fica em `apps/desktop/release/local/`. O banco não é usado
durante o build. Para preparar o ambiente de desenvolvimento, use
`setup.bat`, `setup.ps1` ou `sh setup.sh`, que chamam `npm run setup`.

No terminal da loja, instale o PostgreSQL 16+ como serviço do Windows.
Em uma instalação nova, conecte ao PostgreSQL via psql como administrador e crie
o usuário dedicado e o banco. Execute apenas para os recursos ainda ausentes:

```sql
CREATE ROLE mercadinho LOGIN;
\password mercadinho
CREATE DATABASE mercadinho OWNER mercadinho;
```

Instale o executável e abra o Mercadinho pelo atalho. Na primeira abertura,
o aplicativo informa a pasta de configuração e cria `api-local.json`.
Preencha `DB_PASSWORD` com a senha do usuário dedicado e, para banco novo,
`BOOTSTRAP_ADMIN_SENHA` com uma senha de 10 a 72 caracteres. Ainda no banco
novo, ajuste `BOOTSTRAP_LOJA_NOME` (nome da loja) e `BOOTSTRAP_ADMIN_NOME`;
esses valores não alteram um banco já criado. Um `api-local.json` de versão
anterior aceita as duas chaves acrescentadas à mão. O arquivo fica
na pasta de dados do usuário do Windows, com `api-local.log`. Após o primeiro
login, remova a senha inicial do arquivo. Restrinja o acesso ao perfil do usuário.

Abra o aplicativo novamente. O Electron aguarda Flyway, bootstrap e saúde antes
de liberar a interface. A API usa uma porta atribuída pelo Windows e escuta
somente em loopback. Fechar o aplicativo encerra a JVM. Para um terminal que
usa API compartilhada, defina `apiUrl` no `config.json` do Desktop.

Antes de atualizar uma loja, faça backup do PostgreSQL. Instale a nova versão
sobre a anterior e confirme o login e os dados já existentes. Se a API não subir,
confira o serviço PostgreSQL e o log da pasta de dados do aplicativo.

O menu **Sistema** do aplicativo tem **Abrir configurações**, **Ver logs** e
**Reiniciar API local**; não é preciso fechar o Mercadinho depois de corrigir o
`api-local.json`. Se a API não subir ou parar, a janela abre assim mesmo e avisa.
O `api-local.log` é o registro atual; os cinco anteriores ficam como
`api-local.1.log` a `api-local.5.log`. Com API compartilhada os atalhos ficam
desativados.
