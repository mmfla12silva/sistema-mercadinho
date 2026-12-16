# Homologação e piloto assistido (QA-01, #20)

Plano, roteiro e registro de aceite do piloto. O que a API garante é comprovado por testes automatizados e pelo
roteiro `ops/smoke-piloto.ps1`. O que depende de **equipamento real, pessoas ou decisão da loja** não é executável
por código: fica aqui como roteiro com campos de registro **em branco (pendente)** para os responsáveis preencherem.
Nada nesta página é aceite: aceite é a data, o nome e o resultado escritos por quem executou.

## 1. Estado das dependências (conferido em 2026-12-12)

| Card | Entrega | Situação no repositório |
|---|---|---|
| #13 CX-02 | Fechar turno e conciliar | PR #51 integrado na `main` |
| #14 FISC-01 | Ciclo fiscal com emissor simulado | PR #52 integrado; emissor real e decisão de aplicabilidade pendentes ([homologacao-fiscal.md](homologacao-fiscal.md)) |
| #15 MOB-01 | App React Native de estoque | PR #53 integrado |
| #16 PWA-01 | PWA e conexão instável | PR #54 integrado |
| #17 REL-01 | Relatórios | PR #55 **aberto, fora da `main`** |
| #18 OPS-01 | Auditoria, observabilidade e recuperação | PR #56 integrado |
| #19 MIG-01 | Carga inicial de produtos e saldos | PR #57 **aberto, fora da `main`** |
| #21 a #23 | Desktop (estrutura, PDV e periféricos, sincronização) | Cards abertos; **bloqueiam a homologação Desktop** (seção 5) |

Os cards continuam abertos no GitHub; o aceite do piloto só começa depois que os PRs #55 e #57 forem integrados e
as áreas tiverem um ambiente de homologação separado do de desenvolvimento.

## 2. Roteiro automatizado da API

```powershell
docker compose up -d --build --wait
.\ops\smoke-piloto.ps1          # lê BOOTSTRAP_ADMIN_EMAIL e BOOTSTRAP_ADMIN_SENHA do .env
```

Cria dados sintéticos (prefixo `SMK`) e imprime PASSOU/FALHOU por verificação; sai com código 1 se algo falhar.
Recusa URL que não seja local, salvo `-PermitirNaoLocal` (homologação). **Nunca aponte para produção.**

| # | Verificação | Resultado esperado |
|---|---|---|
| 1 | API e banco no ar | `/api/v1/saude` com `UP` |
| 2 | Rota protegida sem sessão | `401` |
| 3 | Operador de caixa cadastra produto; estoquista abre turno; operador consulta auditoria | `403` nas três |
| 4 | Administrador acessa outra loja | `403` ou `404` (isolamento por loja) |
| 5 | Recebimento reenviado com a mesma chave | `201` e depois `200`; saldo conta uma vez |
| 6 | Abertura de turno e venda reenviadas | `201` e depois `200`, mesmo registro; estoque baixa uma vez |
| 7 | Conciliação e fechamento | esperado = fundo + vendas em dinheiro; diferença zero; reenvio idempotente |
| 8 | Venda em turno fechado | recusada (`409`) |
| 9 | Acesso revogado | sessão derruba na hora (`401`) |
| 10 | Auditoria | consultável pelo administrador, com eventos do roteiro |

Resultado do último ensaio local (2026-12-12, banco novo no Docker, **não** é homologação): 20 verificações, 20
passaram. Os cenários mais profundos (concorrência, estorno, fiscal, fiado) continuam nos testes de integração da API.

## 3. Matriz de fluxos críticos

Coluna "Automático": evidência já existente no repositório. Coluna "Equipamento": execução manual nos aparelhos do
piloto, **pendente** até alguém registrar data, responsável e resultado.

| # | Fluxo (critério de liberação) | Automático | Equipamento (passo a passo) | Registro |
|---|---|---|---|---|
| 1 | Tentativa sem permissão | Roteiro (3, 9); `AcessoIntegracaoTest` | Em cada canal, entrar com perfil sem a permissão e tentar a ação: a tela não oferece e a API recusa | pendente |
| 2 | Isolamento por loja | Roteiro (4); testes de acesso por loja de cada módulo | Com dois usuários de lojas diferentes, confirmar que nenhum vê produto, venda ou turno do outro | pendente |
| 3 | Restauração de backup | `ops/ensaio-restauracao.ps1` e `ops/registro-restauracoes.md` (só ensaio **local**) | Repetir o ensaio no ambiente de **homologação**, anotar RPO e RTO e comparar com as metas (RPO ≤ 24 h, RTO ≤ 4 h, a validar com a operação) | pendente |
| 4 | Queda e retorno da conexão | `conexao.test.tsx`, `pwa.test.ts`, `sw.test.ts` (Web) e testes de fila (Mobile) | Desligar a rede no aparelho no meio de uma contagem e de uma venda; reconectar; conferir pendências e que o PDV não conclui fiado nem venda identificada sem confirmar o saldo | pendente |
| 5 | Fila após reinício | `fila.test.ts` (Web e Mobile) | Com itens na fila, fechar e reabrir o app/navegador; a fila deve permanecer, separada por usuário e loja | pendente |
| 6 | Conflito entre dispositivos | testes de chave de operação e fila; `AjusteEstoqueIntegracaoTest` | Dois aparelhos contam o mesmo produto; reenviar; conferir que o conflito aparece e nenhum movimento duplica | pendente |
| 7 | Fluxos críticos em Web, PWA e React Native | Testes de cada app | Executar a venda do início ao fechamento (Web/PWA) e recebimento e contagem (Mobile) nas telas e aparelhos do piloto | pendente |

## 4. Aceite por área

O critério de aceite do card é que **cada responsável registre o aceite**. Preencha só depois de executar o roteiro da
área. Pendência impeditiva fica na seção 6 e precisa estar resolvida antes da liberação.

| Área | Escopo a conferir | Responsável | Data | Resultado |
|---|---|---|---|---|
| Vendas | Venda completa, pagamentos, troco, cancelamento e devolução, reimpressão sem duplicidade | _pendente_ | _pendente_ | _pendente_ |
| Estoque | Recebimento, contagem, perda e ajuste com aprovação, saldo igual à soma dos movimentos, carga inicial (#19) | _pendente_ | _pendente_ | _pendente_ |
| Caixa | Abertura, suprimento, sangria com autorização, conciliação, fechamento e diferença justificada | _pendente_ | _pendente_ | _pendente_ |
| Canais | Web, PWA e React Native (e Desktop, seção 5) nos aparelhos e telas do piloto | _pendente_ | _pendente_ | _pendente_ |
| Fiscal (se aplicável) | Decisão de aplicabilidade e, se emitir, matriz de [homologacao-fiscal.md](homologacao-fiscal.md) no emissor real | _pendente_ | _pendente_ | _pendente_ |
| Recuperação | Restauração em homologação dentro das metas e runbook ([ops/RUNBOOK-RECUPERACAO.md](../ops/RUNBOOK-RECUPERACAO.md)) | _pendente_ | _pendente_ | _pendente_ |

## 5. Homologação Desktop (#21, #22, #23)

Só começa quando os três cards forem entregues. Execute em **terminal Windows limpo** (sem Node, Java ou Docker):

1. Instalar o instalador gerado pela pipeline e abrir o aplicativo.
2. Entrar por perfil e loja; confirmar menus e recusas por permissão.
3. Operar um turno completo: abertura, vendas, suprimento, sangria, conciliação e fechamento.
4. Usar o leitor e a impressora **reais** (modelos do piloto) e a gaveta, se houver.
5. Reimprimir um comprovante: a venda original é preservada, sem segunda venda nem segundo documento fiscal.
6. Derrubar a conexão, vender offline, reiniciar o aplicativo, reconectar e conferir que a fila foi recuperada e enviada sem duplicidade.

| Passo | Responsável | Data | Resultado |
|---|---|---|---|
| 1 a 6 | _pendente_ | _pendente_ | _pendente_ |

## 6. Pendências e decisões em aberto

Registre aqui o que impede a liberação. Item impeditivo resolvido ganha data e responsável.

| # | Pendência | Impeditiva? | Dono | Situação |
|---|---|---|---|---|
| 1 | Integrar os PRs #55 (REL-01) e #57 (MIG-01) | Sim | equipe | aberto |
| 2 | Entregar Desktop (#21, #22, #23) | Sim, se o Desktop fizer parte do piloto | equipe | aberto |
| 3 | Decidir se o piloto emite documento fiscal e escolher o emissor (DISC-02, #2) | Sim | responsável fiscal | aberto |
| 4 | Ambiente de homologação separado (dev, homologação, produção) e ensaio de restauração nele | Sim | operação | aberto |
| 5 | Decisões da loja: limite de sangria (R$ 200,00), saldo negativo (permitido) e aprovação do próprio pedido de ajuste (quem pediu não aprova, salvo alçada superior) seguem a recomendação padrão aprovada (`docs/plano-decisoes-padrao-itens-abertos.md`) | Aprovada (padrão) | loja | a homologar na loja |
| 6 | Contingência (#30): decidir terminais e meios permitidos sem rede, se haverá fechamento provisório com pendências (hoje o turno fica aberto) e como tratar vendas avulsas em contingência (#34); política de fiado em devolução parcial. O código está pronto com tudo desligado por padrão | A confirmar | loja | aberto |
| 7 | Aparelhos, leitor e impressora do piloto definidos e disponíveis | Sim | loja | aberto |

## 7. Entrada em operação e retorno

**Antes de liberar (go/no-go)**: todas as linhas da seção 3 e da seção 4 com resultado registrado; nenhuma pendência
impeditiva aberta; backup do banco de homologação restaurado com sucesso nos últimos 7 dias; senha do administrador
inicial trocada e `.env` fora do Git; `BACKUP_PASSPHRASE` guardada no cofre de senhas.

**Entrada**: aplicar migrações e subir a API (`docker compose up -d --build --wait`); conferir `/api/v1/saude`; criar
usuários por perfil; executar a carga inicial (#19) em simulação e depois confirmar; conferir saldos por amostragem com
a contagem física; abrir o primeiro turno acompanhado.

**Procedimento automatizado e plano completo:** [implantacao.md](implantacao.md) (OPS-02): `ops/implantar.ps1` faz a entrada com retorno automático e `ops/retornar-versao.ps1` o retorno manual.

**Retorno**: critérios para voltar atrás são divergência de caixa ou estoque sem explicação, falha de sincronização que
duplique movimento ou perda de dados. Passos: suspender a venda nova nos terminais; fechar os turnos abertos; gerar
backup do estado atual; voltar a versão anterior da aplicação (migrações Flyway são só para frente: confira a
compatibilidade do banco com a versão anterior antes) ou restaurar a cópia isolada conforme o
[runbook](../ops/RUNBOOK-RECUPERACAO.md); reconciliar as vendas feitas durante a janela; registrar o incidente.
