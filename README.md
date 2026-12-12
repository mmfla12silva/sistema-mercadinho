# sistema-mercadinho
Sistema para Mercadinho com PDV, estoque e caixa para Web, Mobile e PWA.

## Estrutura do monorepo

| Caminho | Conteúdo |
|---|---|
| `apps/api` | API Spring Boot (Java 17, Maven), PostgreSQL, migrações Flyway e OpenAPI |
| `apps/web` | Web/PWA em React + TypeScript (Vite) |
| `apps/desktop` | Desktop em Electron; empacota a interface do `apps/web` e gera o instalador Windows |
| `apps/mobile` | Mobile em React Native (Expo) com TypeScript |
| `packages/contracts` | Contratos e cliente HTTP compartilhados entre Web, Desktop e Mobile |
| `.github/workflows/ci.yml` | Pipeline: build e verificações da API e dos clientes, instalador Windows e ambiente Docker |

O Desktop reaproveita a interface do Web e os contratos de `packages/contracts`. O renderer roda com
isolamento de contexto, sem Node e com sandbox; o preload expõe apenas operações nomeadas por IPC.

## Pré-requisitos

Java 17, Node.js 20 ou superior (testado com 22+) e Docker. Maven não é necessário: use o wrapper `./mvnw`.

## Subir o ambiente local

Banco e API com Docker (credenciais de desenvolvimento em `docker-compose.yml`; para mudar, copie `.env.example` para `.env`):

```powershell
# antes: copie .env.example para .env e defina BOOTSTRAP_ADMIN_SENHA (primeiro administrador)
docker compose up -d --build --wait
```

Verifique:

- API e banco: <http://localhost:8080/api/v1/saude> deve responder `{"status":"UP","banco":"UP"}`
- Documentação OpenAPI: <http://localhost:8080/swagger-ui.html> (JSON em `/v3/api-docs`)

Para derrubar (o volume do banco é mantido): `docker compose down`.


### Acesso por perfil e loja (AUTH-01)

A API exige sessão em todas as rotas, exceto `/api/v1/saude`, `/api/v1/auth/login`, OpenAPI e `/actuator/health`. Cada rota valida na API a **loja da sessão** e a **permissão da ação**; menus e botões apenas refletem isso.

- **Perfis iniciais por loja:** Administrador (protegido), Gerente, Operador de Caixa e Estoquista. Administradores criam e configuram outros perfis; ninguém concede permissão que não possui, e a loja sempre mantém ao menos um administrador.
- **Sessão:** `POST /api/v1/auth/login` devolve um token Bearer opaco (só o hash fica no banco, validade `SESSAO_HORAS`, padrão 12). A cada requisição o servidor reconfere sessão, usuário, loja, vínculo e permissões atuais; alterar permissões ou revogar acesso vale na hora, e reconectar usa `GET /api/v1/auth/sessao`. Login, mudança de permissões e reconexão exigem a API online. Cinco senhas erradas bloqueiam a conta por 15 minutos.
- **Auditoria:** login, falhas, revogações, mudanças de perfil e negativas de acesso ficam em `auditoria` (imutável no banco), consultável em `GET /api/v1/lojas/{lojaId}/auditoria`. Senhas e tokens nunca entram nela.
- **Primeiro administrador:** em banco sem usuários, a API cria a loja e o administrador a partir de `BOOTSTRAP_ADMIN_EMAIL` e `BOOTSTRAP_ADMIN_SENHA` (10 a 72 caracteres) definidos no `.env`, que fica fora do Git. Para recomeçar do zero no ambiente local: `docker compose down -v`.

Exemplo (PowerShell):

```powershell
$r = Invoke-RestMethod -Method Post http://localhost:8080/api/v1/auth/login -ContentType 'application/json' -Body (@{ email = 'admin@mercadinho.local'; senha = '<sua senha do .env>' } | ConvertTo-Json)
Invoke-RestMethod http://localhost:8080/api/v1/lojas/$($r.sessao.loja.id)/perfis -Headers @{ Authorization = "Bearer $($r.token)" }
```

As telas de login dos clientes ficam para uma próxima entrega; `packages/contracts` já traz `entrar`, `consultarSessao`, `sair` e `temPermissao`.

### Catálogo de produtos (CAT-01)

Produtos, unidades, códigos e preços ficam em `/api/v1/lojas/{lojaId}/produtos`, sempre filtrados pela loja da sessão. Consultar exige `CATALOGO_GERENCIAR`, `PDV_OPERAR`, `ESTOQUE_MOVIMENTAR` ou `CONTAGEM_REGISTRAR`; cadastrar e alterar exige `CATALOGO_GERENCIAR`. Toda mudança é auditada.

- **Cadastro:** SKU (único por loja, sem diferenciar maiúsculas), descrição, unidade (`UN`, `KG`, `G`, `L`, `ML`, `CX`, `PCT`), preço inicial maior que zero com até 2 casas e nenhum, um ou vários códigos de barras. Código já cadastrado na loja, ou igual ao SKU de outro produto, é recusado com `409 CODIGO_DUPLICADO`; SKU repetido, com `409 SKU_DUPLICADO`. O banco garante a unicidade também sob requisições simultâneas.
- **Busca:** `GET .../produtos?q=` procura por descrição, SKU ou código (parcial); `GET .../produtos/codigo/{codigo}` faz a busca exata por código de barras ou SKU e devolve `404` se não existir.
- **Preços:** `PUT .../produtos/{id}/preco` fecha a vigência do preço atual e abre a nova; `GET .../produtos/{id}/precos` lista o histórico. O banco impede apagar ou reescrever o histórico, para preservar o preço aplicado em vendas concluídas.
- **Inativar:** `PUT .../produtos/{id}` com `"ativo": false` tira o produto da busca padrão sem apagar nada.
- **Fora desta entrega:** produto pesável, conversão de embalagem (CAT-02, #27), promoções (CAT-03, #37), importação e telas dos clientes. `packages/contracts` traz `clienteCatalogo`.

### API fora do Docker (desenvolvimento)

Suba só o banco (`docker compose up -d db`) e rode:

```powershell
cd apps/api; ./mvnw spring-boot:run
```

### Clientes

```powershell
npm install
npm run dev -w @mercadinho/web                 # Web em http://localhost:5173 (proxy /api para a API)
npm run build -w @mercadinho/web; npm start -w @mercadinho/desktop   # Desktop (usa o build do Web)
npm start -w @mercadinho/mobile                # Mobile (Expo); emulador Android acessa a API em 10.0.2.2:8080
```

Variáveis: `MERCADINHO_API_URL` (Desktop, padrão `http://localhost:8080`), `VITE_API_URL` e `VITE_API_PROXY` (Web),
`EXPO_PUBLIC_API_URL` (Mobile). O binário do Electron é baixado no `npm install`; se o seu npm bloquear scripts de
instalação, rode `npm rebuild electron`.

### Instalador Windows

```powershell
npm run build -w @mercadinho/web; npm run dist -w @mercadinho/desktop   # gera apps/desktop/release/*.exe
```

## Verificações (as mesmas do pipeline)

```powershell
npm run verify                  # lint, tipos, testes e build de Web, Desktop, Mobile e contratos
cd apps/api; ./mvnw verify      # testes de integração com PostgreSQL isolado (Testcontainers; requer Docker)
```
