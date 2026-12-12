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
docker compose up -d --build --wait
```

Verifique:

- API e banco: <http://localhost:8080/api/v1/saude> deve responder `{"status":"UP","banco":"UP"}`
- Documentação OpenAPI: <http://localhost:8080/swagger-ui.html> (JSON em `/v3/api-docs`)

Para derrubar (o volume do banco é mantido): `docker compose down`.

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
