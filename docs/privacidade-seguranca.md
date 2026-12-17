# Privacidade e segurança operacional (SEC-01, issue #38)

Política técnica do piloto para dados pessoais de clientes e operadores. Descreve o que o sistema guarda, por quanto
tempo, como atende o titular, como descarta e como isso é demonstrado. **Os prazos são provisórios** e dependem de
validação do contador e do jurídico da loja (marcados com ⚠). Isto não é parecer jurídico.

## 1. Dados mínimos

| Dado | Titular | Onde fica | Por quê | Quem vê |
|---|---|---|---|---|
| Nome e documento (CPF/CNPJ) | Cliente | `cliente` | Identificar o devedor do fiado e evitar duplicidade | Documento completo: `CLIENTE_GERENCIAR`. Demais perfis: documento mascarado (`***.***.***-25`) |
| Telefone e e-mail (opcionais) | Cliente | `cliente` | Contato de cobrança | Só `CLIENTE_GERENCIAR` |
| Vendas e títulos de fiado ligados ao cliente | Cliente | `venda`, `conta_receber` | Saldo, bloqueio e conciliação | `CLIENTE_GERENCIAR` ou `FINANCEIRO_CONSULTAR` (consulta auditada) |
| Nome, e-mail e hash de senha | Operador | `usuario` | Acesso e rastreabilidade | Administração da loja; a senha nunca é exibida |
| Token de sessão (só o hash) | Operador | `sessao` | Sessão revogável | Ninguém |
| Trilha de ações (operador, loja, ação, alvo, requisição) | Operador | `auditoria` (imutável) | Rastreabilidade | `AUDITORIA_CONSULTAR` |

O cadastro de cliente exige apenas nome e documento válido. Não se coleta data de nascimento, endereço, foto nem
qualquer dado além do que o fiado e a cobrança precisam. **A auditoria não guarda nome, telefone, e-mail nem documento
inteiro** (só o documento mascarado), porque é imutável e não poderia ser anonimizada depois.

## 2. Retenção

Os padrões abaixo vêm de `application.yml` (variáveis `PRIVACIDADE_*`) e valem enquanto a loja não salva a própria
política. O administrador com `PRIVACIDADE_GERENCIAR` ajusta os prazos em **Privacidade › Prazos e aviso** (API
`GET/PUT /privacidade/politica`, com controle de versão; a alteração é auditada). Faixas aceitas: resposta ao titular
1–60 dias, sessões 1–365 dias, cliente sem movimento 12–240 meses, operador revogado 1–120 meses:

| Dado | Regra | Padrão ⚠ |
|---|---|---|
| Sessões vencidas ou revogadas | Apagadas pelo descarte agendado diário (03:30) | 30 dias após vencer |
| Cliente sem venda nem alteração, sem fiado em aberto | Elegível à anonimização; o administrador decide e executa | 60 meses |
| Vendas, títulos, caixa, estoque e fiscal | **Não** são apagados pela API: seguem o prazo legal e contábil da loja | A definir com o contador |
| Operador com acesso revogado em todas as lojas | Elegível à anonimização (nome, e-mail e senha trocados; conta inativa; sessões revogadas); o administrador decide e executa | 12 meses |
| Auditoria | Imutável; retida conforme a política da loja (sem dados pessoais do cliente) | A definir |
| Backups | Retenção de 14 dias (primário) e 30 (cópia isolada), ver [runbook](../ops/RUNBOOK-RECUPERACAO.md) | Revisar contra a LGPD |

Backups contêm os dados pessoais do momento em que foram feitos. Uma anonimização feita depois **não os altera**.
Ao restaurar um backup, reaplique as anonimizações posteriores ao corte, a partir do registro de solicitações da loja
mantido fora do banco (a tabela `solicitacao_titular` volta junto com o backup e não as contém).

## 3. Solicitações do titular

Fluxo na API (`/api/v1/lojas/{lojaId}/privacidade`, Swagger em `/swagger-ui.html`):

1. **Registrar** (`POST /solicitacoes`, quem tem `CLIENTE_GERENCIAR` ou `PRIVACIDADE_GERENCIAR`): tipo `ACESSO`,
   `CORRECAO` ou `ANONIMIZACAO`, com prazo de resposta (15 dias corridos ⚠). Não repita documento ou contato na descrição.
2. **Acesso**: `GET /clientes/{id}/dados-titular` (só `PRIVACIDADE_GERENCIAR`) devolve cadastro completo, vendas e
   títulos, sem cache e com auditoria.
3. **Correção**: `PUT /clientes/{id}` (existente), auditado sem repetir os valores.
4. **Anonimização**: `POST /solicitacoes/{id}/resolver` com `ATENDIDA` remove nome, documento, telefone e e-mail e
   inativa o cadastro. Vendas e títulos continuam ligados a um registro que não identifica mais ninguém. Com **fiado em
   aberto** a API responde `409 CLIENTE_COM_FIADO_ABERTO` e nada muda; a loja pode `NEGADA` com justificativa.
5. Toda resolução exige justificativa e fica auditada (quem, loja, tipo, decisão).

`PRIVACIDADE_GERENCIAR` é só do Administrador por padrão.

## 4. Descarte seguro

- `POST /privacidade/descarte` **simula por padrão** e informa o que seria apagado. `simular=false` apaga as sessões
  vencidas; `anonimizarClientes=true` também anonimiza os clientes elegíveis. Executar é auditado.
- O descarte agendado só apaga sessões e nunca anonimiza clientes.
- Dados no aparelho: ver seção 6. Equipamento descartado ou devolvido: apague o perfil do navegador ou do app e revogue
  o acesso do operador (`USUARIO_GERENCIAR`).

## 5. Isolamento por loja, revogação e exportações

- Toda rota por loja valida na API a loja da sessão e a permissão. `IsolamentoPorLojaIntegracaoTest` varre **todas** as
  rotas `/api/v1/lojas/{lojaId}/…`: sem sessão respondem 401; com a sessão de um administrador de outra loja nenhuma
  responde sucesso, 404 ou erro de servidor. Uma rota nova sem a checagem quebra o teste.
- Revogar acesso ou mudar permissões vale na hora (a API reconfere sessão, vínculo e perfil a cada requisição;
  `AcessoIntegracaoTest`). Com a sessão revogada a fila não envia até nova entrada; ao encerrá-la, o token e os caches saem do aparelho.
- Exportações (CSV de relatórios) exigem `RELATORIO_CONSULTAR`, saem sem cache e são auditadas (quem, relatório, período).
  Os CSVs são agregados e não trazem dados pessoais de clientes. A exportação de dados do titular é a da seção 3.

## 6. Dispositivos compartilhados e cache offline

Tudo o que o aparelho guarda fica sob chave de **loja e usuário**. Além disso (Web/PWA e Mobile):

- **Sair, trocar de operador ou sessão expirada**: o aparelho apaga catálogo, promoções, política de contingência, turno e
  rascunhos do usuário. Só a fila com **pendências de envio** permanece, para não perder venda ou contagem; ela é isolada
  e só é enviada quando o dono entrar de novo (a API revalida a sessão). Fila sem pendências é apagada.
- **Entrar**: o que sobrou de outros usuários ou lojas (por exemplo, janela fechada sem sair) é apagado; as pendências
  deles continuam guardadas só para eles.
- Desktop: o token fica no cofre cifrado do sistema e é apagado ao sair ou quando a API o recusa (401).
- Web/PWA: a sessão fica só na aba (`sessionStorage`), para sobreviver ao F5; fechar a aba, sair ou um 401 da API a apagam. Não vai para o `localStorage` nem é compartilhada entre abas. A API revalida o token a cada reabertura.
- Pendência de outro operador não é exibida nem enviada pelo usuário seguinte.

Limite conhecido: o navegador não cifra IndexedDB em repouso. Em aparelho compartilhado, use perfil de navegador por
operador ou o Desktop. As pendências de quem não voltou ficam no aparelho até ele entrar; defina com a loja quem as
resolve (descartar exige decisão consciente, ver #30).

## 7. Logs e suporte

- O log de acesso registra método, rota, status e duração. **Nunca** query string, corpo nem cabeçalhos. Documentos que
  aparecem na rota (`/clientes/documento/{cpf}` ou qualquer segmento de 11 ou mais dígitos) saem como `***`.
- `GET /privacidade/suporte` (`PRIVACIDADE_GERENCIAR` ou `AUDITORIA_CONSULTAR`) entrega o diagnóstico ao suporte: versão do
  esquema, contagens, solicitações vencidas e retenção vigente. Sem nome, documento, contato, e-mail, token nem
  identificador de pessoa. Anexe esse relatório, e não dumps ou logs brutos, aos chamados.
- Credenciais ficam fora do Git, dos logs e das evidências (regra do projeto).

## 8. Demonstração em homologação

`./ops/ensaio-privacidade.ps1 -Url <homologação> -PermitirNaoLocal -Ambiente 'homologação'` cria um cliente sintético e
demonstra: cadastro mínimo, solicitação com prazo, exportação sem cache, recusa sem sessão, resolução com
justificativa, descarte simulado, anonimização, documento não encontrado depois, auditoria e suporte sem dados
pessoais, e os passos de política, aviso e anonimização de operador sintético (recusa com acesso ativo em outra
loja, anonimização depois da revogação, login barrado, auditoria sem nome nem e-mail). Registra a linha em [ops/registro-privacidade.md](../ops/registro-privacidade.md). Complementos manuais
(sem automação possível aqui):

| # | Verificação manual | Como |
|---|---|---|
| 1 | Troca de usuário no mesmo aparelho (Web e Mobile) | Entrar como A, gerar pendência offline, sair, entrar como B: B não vê catálogo, fila nem rascunho de A |
| 2 | Operador de outra loja | Com a sessão da loja B, abrir por URL o recurso de A: 403/404 |
| 3 | Revogação com o aparelho offline | Revogar A, reconectar: a fila não envia e o aviso de sessão aparece |
| 4 | Retenção | Executar o descarte com `simular=false` na homologação e conferir o resultado com o responsável |

## 8.1 Evidências dos roteiros manuais (local, 17/12/2026)

Os quatro roteiros da seção 8 foram exercitados no navegador com a API real, em pilha isolada (Docker, dados
sintéticos, loja com Administrador e dois Operadores de Caixa, A e B). **Não substituem a homologação.**

| # | Roteiro | Resultado |
|---|---|---|
| 1 | Troca de usuário no mesmo aparelho | A gerou uma venda de contingência sem rede (nº 1) e saiu: o aparelho manteve só `fila-vendas` de A e apagou catálogo, promoções, política, turno e rascunho; a tela avisou "Ficaram 1 pendência(s)… só para este operador". Sem rede o login foi barrado. Com B logado, as chaves ficaram separadas por operador, B viu "0 aguardando envio" na Contingência e, ao sair, só restou a fila de A. Ao entrar de novo, A enviou a venda (gravada como nº 1, `CONTINGENCIA`). |
| 2 | Outro operador ou loja | Com a sessão de B (sem permissão de privacidade, usuários nem auditoria): `/privacidade/solicitacoes`, `/privacidade/suporte`, `/privacidade/descarte`, `/auditoria` e `/usuarios` deram 403; loja inexistente ou de terceiros deu 403; sem sessão, 401. O menu de A e B não mostra Privacidade. Não havia segunda loja na pilha: a varredura entre lojas segue pelo `IsolamentoPorLojaIntegracaoTest`. |
| 3 | Revogação com o aparelho offline | A vendeu sem rede (nº 2); a API voltou e o administrador revogou A antes de o aparelho reconectar. A tela mostrou "Sua sessão expirou ou foi revogada… 1 pendência(s) guardada(s) neste aparelho, só para este operador". A venda 2 **não** foi gravada, as sessões de A zeraram, o login de A deu 403 e a fila continuou no aparelho. |
| 4 | Retenção | Duas sessões revogadas foram envelhecidas no banco (vencidas há 45 dias). A tela simulou "Sessões vencidas (retenção de 30 dias): 2" sem apagar, pediu confirmação e executou: `sessao` caiu de 12 para 10 linhas e a auditoria registrou `DESCARTE_RETENCAO_EXECUTADO sessoes=2 clientesAnonimizados=0`. |

Defeito achado e corrigido: o painel "✔ API: UP · Banco: UP" é lido uma vez, no carregamento, e continuava verde
depois de a conexão cair, contradizendo a faixa "Sem conexão". Agora só aparece com conexão.

## 8.2 Evidências em desenvolvimento: lojas, descarte, política, Desktop e Android emulado (17/12/2026)

Pilha isolada com **três lojas** (Loja Teste, Loja B e Loja C), dados sintéticos e um operador ativo em duas lojas.
**Também não substitui a homologação.**

| Verificação | Resultado |
|---|---|
| Varredura entre lojas | As 194 rotas com `{lojaId}` da OpenAPI foram chamadas com o token de cada administrador contra as outras duas lojas e sem sessão (cerca de 1.750 chamadas): **0 violações** (nenhum 2xx entre lojas; sem sessão sempre 401). |
| Ensaio `ops/ensaio-privacidade.ps1` | 22 de 22 passos (inclui política consultada sem alterar, aviso, operador sintético recusado com acesso ativo, anonimizado após a revogação e barrado no login). |
| Descarte com anonimização (Loja Teste) | Clientes de 72, 66 e 61 meses sem movimento, além de um recente (3 meses), e três sessões vencidas há 40 dias. A simulação mostrou 3 sessões, 3 clientes e 1 operador; a execução anonimizou 3 clientes e 1 operador. No banco: clientes sem documento, telefone e e-mail e inativos; o recente intacto; **o cliente antigo da Loja B intacto**; 0 sessões vencidas; auditoria `DESCARTE_RETENCAO_EXECUTADO sessoes=3 clientesAnonimizados=3 operadoresAnonimizados=1`. |
| Visão da Loja B | O administrador da Loja B simulou o descarte e viu só o próprio cliente elegível (1), sem as sessões nem os operadores da Loja Teste. |
| Política e aviso | Salvos pela tela (versão 1: prazo de 10 dias, sessões 30, clientes 60, operador 12, encarregado e aviso). O aviso aparece no cadastro de novo cliente. Valor desatualizado recebe 409; sem permissão a aba não aparece. |
| Anonimização de operador | O operador de duas lojas não aparece na lista; o revogado dentro do prazo e o revogado além do prazo aparecem com a situação certa; a anonimização exige motivo; a auditoria não guarda nome nem e-mail. |
| Desktop (Electron real, `apps/desktop/e2e/privacidade.mjs`) | 12 de 12: sessão cifrada guardada e **apagada ao sair**; só a fila com pendência fica no aparelho; o operador seguinte não vê cache nem contagem do anterior; a fila do anterior não é enviada sob a sessão do seguinte; com a sessão revogada a fila não é enviada e a pendência permanece; ao voltar, o envio ocorre uma vez só. Testes unitários do Desktop (58) e do Mobile (32) passam. |
| Android emulado | Sem SDK nem emulador na máquina. A PWA foi aberta no navegador com perfil Android 14 (Pixel 8), 375 px e toque: Privacidade e Prazos e aviso sem rolagem horizontal, campos dentro da tela e botões com altura de toque. **Não é aparelho Android real.** |

Sem evidência: aparelho Android real (ou emulador Android) e o ensaio no ambiente de **homologação**, que continua
pendente e mantém a issue aberta.

## 9. Pendências e decisões da loja

- ~~Parametrização dos prazos e do encarregado~~: entregue (seção 2). **Falta a loja definir os valores definitivos**
  com contador e jurídico (retenção fiscal e contábil, sessões, inatividade, resposta ao titular); enquanto não
  salvar a política, a tela avisa que valem os padrões provisórios ⚠.
- ~~Aviso de privacidade~~: campo parametrizável por loja, exibido no cadastro do cliente. **Falta o texto jurídico
  definitivo** e a base legal do tratamento do fiado.
- ~~Anonimização de dados de operadores~~: entregue (política, lista, anonimização manual e no descarte). O prazo
  (12 meses por padrão) e a regra "só sem acesso ativo em nenhuma loja" precisam da validação da loja.
- Registro de solicitações fora do banco para reaplicar anonimizações após restauração (seção 2).
- Registros de auditoria anteriores a esta entrega, criados com o nome do cliente no detalhe, não podem ser alterados
  (tabela imutável); em produção ainda não há dados reais, então o piloto começa limpo.
- ~~Telas de atendimento de solicitações e de exportação~~: entregues no item **Privacidade** do menu (Sistema), com
  solicitações, dados do titular, descarte (simulação e execução) e diagnóstico do suporte. Plano e verificação em
  `docs/plano-tela-privacidade.md`.
- Ensaio em **homologação** e teste em aparelho Android real.
