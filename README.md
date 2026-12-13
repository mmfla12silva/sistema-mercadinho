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
| `ops` | Backup criptografado, restauração isolada, ensaio de RPO e RTO e runbook de recuperação (OPS-01); implantação, retorno de versão e ensaio de virada (OPS-02) |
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
- **Fora desta entrega:** promoções (CAT-03, #37), importação e telas dos clientes. Produto pesável e conversão de embalagem estão em CAT-02, abaixo. `packages/contracts` traz `clienteCatalogo`.

### Produtos pesáveis, etiqueta de balança e embalagens (CAT-02)

O estoque de cada produto continua numa **única unidade (a de venda)**; a embalagem só converte na entrada. Permissões: cadastrar produto, embalagem e perfil exige `CATALOGO_GERENCIAR`; interpretar etiqueta aceita as permissões de consulta do catálogo. Tudo é filtrado pela loja da sessão e auditado.

- **Pesável:** `pesavel: true` exige unidade `KG` ou `G` e `codigoBalanca` (PLU de 1 a 10 dígitos, único na loja, guardado sem zeros à esquerda). Produto inativo deixa de ser lido pela balança. `PUT .../produtos/{id}` sem esses campos mantém o que já estava cadastrado.
- **Perfil de etiqueta por equipamento homologado:** `POST/GET/PUT /api/v1/lojas/{lojaId}/balanca/perfis`. O layout EAN-13 é prefixo + código do produto + valor + dígito verificador (opcional) e deve somar 13 posições. O valor é `PESO` (em `KG` ou `G`) ou `TOTAL` (preço da etiqueta), com 0 a 4 casas. Não há perfil padrão: a loja cadastra o layout confirmado no manual do modelo (ver pendências).
- **Ler a etiqueta:** `POST .../balanca/etiquetas/interpretar` com `{"codigo": "..."}` devolve produto, `quantidade`, `precoUnitario` (vigente no catálogo), `total`, `saldo` e `saldoSuficiente`. Código que não segue nenhum perfil ativo responde `404 ETIQUETA_NAO_RECONHECIDA` (o PDV trata como código de barras comum); dígito errado, valor zero ou PLU sem produto pesável ativo são recusados com mensagem. Sem consulta à API (offline) o PDV não interpreta etiqueta.
- **Arredondamento:** quantidade com 3 casas e total da linha = quantidade × preço, 2 casas, meio para cima (a mesma regra da venda e da devolução). Etiqueta com **total** impresso: quantidade = total ÷ preço (3 casas); a diferença para o total impresso vem em `diferencaCentavos`, sem ajuste automático. A venda e a devolução fracionadas seguem as regras existentes (devolução parcial proporcional, último trecho fecha o valor original).
- **Embalagens:** `POST/PUT .../produtos/{id}/embalagens` (`CX` ou `PCT`, nome único por produto, `fator` = quanto da unidade de venda cabe nela; fator inteiro em unidade inteira). No recebimento, o item com `embalagemId` informa **quantidade e custo por embalagem**; a API grava na unidade de venda (`quantidade = embalagens × fator`, `custoUnitario = custo da embalagem ÷ fator`, 4 casas) e guarda em `recebimento_item_embalagem` a embalagem, o fator e os valores originais, imutáveis. Mudar o fator vale só para recebimentos futuros; o histórico mantém o fator da época. Vender unidades baixa o mesmo saldo.
- **Fora desta entrega:** vender por caixa ou pacote no PDV, embalagem em pedido de compra (COM-01 recebe na unidade do pedido), impressão de etiqueta, telas de cadastro de perfil e embalagem e etiqueta com preço unitário embutido. `packages/contracts` traz `clienteBalanca` e as chamadas de embalagem em `clienteCatalogo`; o PDV Web passa a interpretar leituras de 13 dígitos quando online.
- **Pendências da homologação:** o layout real de cada modelo de balança (prefixo, tamanhos, casas, unidade e dígito) e o conteúdo da etiqueta (peso ou total) precisam ser confirmados com uma etiqueta impressa pelo equipamento da loja antes do piloto; os testes usam um layout sintético.

### Recebimentos e movimentos de estoque (EST-01)

Recebimentos, saldo e movimentos ficam em `/api/v1/lojas/{lojaId}/estoque`, sempre filtrados pela loja da sessão. Registrar recebimento e cadastrar fornecedor exige `ESTOQUE_MOVIMENTAR`; consultar também aceita `CONTAGEM_REGISTRAR`, `CATALOGO_GERENCIAR`, `AJUSTE_APROVAR` ou `RELATORIO_CONSULTAR`. Toda confirmação é auditada.

- **Confirmar recebimento:** `POST .../estoque/recebimentos` com `chaveOperacao`, fornecedor (opcional), `documentoRef` (ex.: nota) e itens (`produtoId`, `quantidade`, `custoUnitario`, `lote` e `validade` opcionais). Numa única transação a API grava o recebimento, um movimento `ENTRADA_RECEBIMENTO` por item, soma o saldo e audita; qualquer item inválido desfaz tudo.
- **Reenvio seguro:** o cliente gera a `chaveOperacao` uma vez por recebimento e a reutiliza no reenvio (inclusive de fila offline). A primeira confirmação responde `201`; o reenvio com a mesma chave responde `200` com o recebimento original e **não** cria nova entrada, nem sob requisições simultâneas (índice único por loja e chave). A mesma chave com conteúdo diferente é recusada com `409 CHAVE_OPERACAO_REUTILIZADA`.
- **Quantidades e custos:** quantidade maior que zero com até 3 casas (inteira para `UN`, `CX` e `PCT`); custo unitário com até 4 casas, sem negativos. Produto inativo ou de outra loja é recusado.
- **Saldo e movimentos:** `GET .../estoque/saldos?q=` e `.../saldos/{produtoId}` (produto sem movimento tem saldo zero); `GET .../estoque/movimentos?produtoId=` lista o razão. O saldo é sempre a soma dos movimentos. Recebimentos e movimentos são imutáveis no banco.
- **Fornecedores:** `POST` e `GET .../fornecedores` (nome único por loja), cadastro mínimo para identificar a origem; o cadastro completo e os pedidos de compra estão em COM-01 (abaixo).
- **Fora desta entrega:** telas dos clientes. Saldo por lote, validade, perdas e alertas de reposição estão em EST-03 (abaixo), vendas e devoluções em PDV-02 e PDV-03 e o recebimento parcial contra pedido em COM-01. Quais produtos exigem lote e validade segue pendente de decisão da loja; `lote` e `validade` são opcionais, por padrão, e cada item com lote ou validade cria um lote. `packages/contracts` traz `clienteEstoque`.

### Fornecedores, pedidos de compra e recebimento parcial (COM-01)

Fornecedores e pedidos ficam em `/api/v1/lojas/{lojaId}/fornecedores` e `/api/v1/lojas/{lojaId}/compras/pedidos`, sempre filtrados pela loja da sessão. Permissões novas: `COMPRA_GERENCIAR` (fornecedores, criar, editar e cancelar pedido) e `COMPRA_APROVAR` (aprovar). Por padrão, Administrador e Gerente têm as duas e o Estoquista só `COMPRA_GERENCIAR`: quem cria o pedido não o aprova. Receber uma entrega exige `ESTOQUE_MOVIMENTAR`. Tudo é auditado.

- **Fornecedor:** nome (único na loja), documento, contato, telefone, e-mail e observação; `PUT .../fornecedores/{id}` altera os dados e a situação. Fornecedor inativo não recebe novos pedidos, mas o histórico permanece.
- **Pedido:** nasce em `RASCUNHO` com numeração sequencial por loja, fornecedor ativo e itens (um por produto, quantidade e custo unitário; a unidade é a do produto). Só o rascunho é editável (`PUT`). `POST .../aprovar` o libera para entrega.
- **Entrega parcial:** `POST .../compras/pedidos/{id}/recebimentos` com `chaveOperacao`, `documentoRef` e itens (`pedidoItemId`, `quantidade`, `custoUnitario`, `lote` e `validade` opcionais). Usa o mesmo recebimento de estoque do EST-01: um movimento `ENTRADA_RECEBIMENTO` por item e saldo somado na mesma transação. O pedido acumula `quantidadeRecebida`, mostra `quantidadePendente` por item e passa de `APROVADO` a `PARCIAL` e a `RECEBIDO` quando não resta saldo.
- **Divergência:** quantidade acima do saldo pendente ou custo diferente do pedido exige `justificativa` por item (`422 JUSTIFICATIVA_OBRIGATORIA`); a divergência (`QUANTIDADE`, `CUSTO`) e o texto ficam gravados no item do recebimento. Entrega menor que o pedido não é divergência: o saldo segue pendente.
- **Reenvio seguro:** a primeira confirmação responde `201`; o reenvio com a mesma `chaveOperacao` responde `200` com o recebimento original e não cria nova entrada, nem sob requisições simultâneas. A mesma chave com outro conteúdo ou outro pedido é `409 CHAVE_OPERACAO_REUTILIZADA`. Entregas do mesmo pedido são serializadas pelo bloqueio da linha do pedido, então duas entregas simultâneas não passam do saldo sem justificativa.
- **Cancelar:** `POST .../cancelar` exige `motivo`. Sem entrega, o pedido fica `CANCELADO`. Com entrega parcial, só o saldo pendente é cancelado (`SALDO_CANCELADO`, `quantidadeCancelada` por item): recebimentos, movimentos e estoque permanecem e o reenvio de uma entrega antiga continua devolvendo o original. Pedido `RECEBIDO` ou já cancelado não pode ser cancelado.
- **Fora desta entrega:** conferência documental e devolução ao fornecedor (COM-02, #36), contas a pagar e prazo de pagamento (FIN-01, abaixo), conversão de embalagem (CAT-02) e telas dos clientes. `packages/contracts` traz `clienteCompras`.

### Contas a pagar e fluxo de caixa (FIN-01)

Obrigações, baixas e fluxo ficam em `/api/v1/lojas/{lojaId}/financeiro`, sempre filtrados pela loja da sessão. Permissões novas: `FINANCEIRO_GERENCIAR` (gerar obrigação e pagar) e `FINANCEIRO_CONSULTAR` (consultar; `RELATORIO_CONSULTAR` também lê). **Estornar** uma baixa exige `ESTORNO_APROVAR`. Por padrão, Administrador e Gerente têm as permissões financeiras; Operador de Caixa e Estoquista não. Tudo é auditado.

- **Obrigação de compra:** `POST .../contas-pagar/compras` com `pedidoId`, `chaveOperacao` e `parcelas` (`vencimento` e `valor`, de 1 a 60). **Um pedido gera uma única obrigação**, garantida por bloqueio do pedido e por índice único no banco: o reenvio com a mesma chave responde `200` com a original, outra chave para o mesmo pedido é `409 OBRIGACAO_JA_GERADA` e a mesma chave com outro conteúdo é `409 CHAVE_OPERACAO_REUTILIZADA`. Pedido em rascunho ou cancelado responde `409 PEDIDO_NAO_FATURAVEL`. O fornecedor vem do pedido.
- **Despesa:** `POST .../contas-pagar/despesas` (descrição, categoria, fornecedor opcional e parcelas), com a mesma idempotência.
- **Parcelas:** valores com até 2 casas, numeradas por vencimento. A obrigação, as parcelas e as baixas não mudam depois de criadas (só o valor pago da parcela, no banco, pela API). Parcela vencida e com saldo aparece com `emAtraso: true`.
- **Pagamento parcial:** `POST .../contas-pagar/{id}/parcelas/{parcelaId}/baixas` com `chaveOperacao`, `valor`, `meio` (`DINHEIRO`, `PIX`, `TRANSFERENCIA`, `BOLETO`, `CARTAO`, `CHEQUE`, `OUTRO`) e `dataPagamento` opcional (padrão hoje, nunca futura). Valor acima do saldo da parcela é `422 VALOR_ACIMA_DO_SALDO`. Pagamentos e estornos da mesma obrigação são serializados, então baixas simultâneas não passam do saldo. A obrigação passa de `ABERTA` a `PARCIAL` e a `QUITADA` conforme o saldo.
- **Estorno:** `POST .../contas-pagar/{id}/baixas/{baixaId}/estornos` com `chaveOperacao` e `motivo`. Cria um lançamento `ESTORNO` ligado à baixa original (que permanece, imutável) e devolve o valor ao saldo da parcela. Cada baixa é estornada uma vez (`409 BAIXA_JA_ESTORNADA`); um estorno não é estornável.
- **Fluxo:** `GET .../fluxo-caixa?de=&ate=` (padrão: hoje a 30 dias; máximo 366 dias) devolve, por dia, o **realizado** (pagamentos menos estornos na data efetiva da baixa) e o **previsto** (saldo em aberto das parcelas por vencimento, já com estornos devolvidos), além dos totais, da projeção (realizado + previsto) e do saldo vencido antes do período.
- **Consulta:** `GET .../contas-pagar` filtra por situação, origem, fornecedor e período de vencimento; `GET .../contas-pagar/{id}` traz parcelas, saldo e todas as baixas.
- **Pendências de negócio (a confirmar com a loja):** em que momento a compra a prazo gera a obrigação (hoje, a pedido do operador sobre pedido aprovado, parcial ou recebido) e se o total das parcelas deve bater com o valor recebido do pedido (hoje não é exigido, pois a nota pode trazer frete e ajustes). O prazo padrão por fornecedor não foi definido.
- **Fora desta entrega:** entradas do fluxo (agora em FIN-03, na projeção de caixa), vínculo do pagamento em dinheiro com o turno de caixa (CX-02, #13), cancelamento de obrigação inteira, conciliação bancária e telas dos clientes. `packages/contracts` traz `clienteFinanceiro`.

### Documento fiscal da venda (FISC-01)

Ciclo do documento fiscal em `/api/v1/lojas/{lojaId}/vendas/{vendaId}/fiscal`, independente do emissor (porta `EmissorFiscal`). **Emitir** exige `PDV_OPERAR`; **cancelar** exige `ESTORNO_APROVAR`; **consultar o emissor** aceita as duas. Sempre na loja da sessão.

- **Emissor:** `mercadinho.fiscal.emissor` (env `MERCADINHO_FISCAL_EMISSOR`). O padrão `desativado` recusa a emissão com `409 FISCAL_NAO_CONFIGURADO`, porque o cenário fiscal ainda depende da DISC-02 (#2). `simulado` ativa o emissor de homologação, **sem valor fiscal e nunca para produção**.
- **Um documento por venda:** `POST .../fiscal/emissao` repetido não cria outro documento. Rejeição volta `200` com `situacao: REJEITADO` e o motivo.
- **Retorno incerto:** perda de retorno volta `202` com `INCERTO`; a API consulta o emissor pela correlação **antes** de qualquer novo envio (`POST .../fiscal/consulta` faz só a consulta). Consulta sem resposta responde `409 RETORNO_INCERTO`.
- **Cancelamento:** `POST .../fiscal/cancelamento` só vale para venda já cancelada no PDV e documento autorizado.
- **Matriz de homologação, decisão de aplicabilidade e pendências:** [docs/homologacao-fiscal.md](docs/homologacao-fiscal.md). `packages/contracts` traz `clienteFiscal`.
- **Fora desta entrega:** emissor real, devolução parcial com documento, contingência (#30), emissão automática na finalização da venda e telas.

### Contagem, perdas e ajustes de estoque (EST-02)

Pedidos de contagem, perda e ajuste ficam em `/api/v1/lojas/{lojaId}/estoque/ajustes`, sempre filtrados pela loja da sessão. **Registrar** exige `CONTAGEM_REGISTRAR` (Estoquista, Gerente, Administrador); **aprovar e rejeitar** exigem `AJUSTE_APROVAR` (Gerente, Administrador); consultar aceita também `RELATORIO_CONSULTAR`. Registro, aprovação e rejeição são auditados.

- **Registrar (não altera o saldo):** `POST .../estoque/ajustes` com `chaveOperacao`, `tipo`, `produtoId`, `quantidade` e `motivo` (3 a 200 caracteres, obrigatório). `CONTAGEM`: `quantidade` é o que foi contado (zero ou mais); a API guarda o saldo do sistema naquele instante e calcula a divergência (`variacao = contada - saldoSistema`). `PERDA`: quantidade perdida, maior que zero. `AJUSTE`: variação com sinal, diferente de zero. Contagem igual ao saldo fica `SEM_DIVERGENCIA` e não pede aprovação. Quantidade com até 3 casas (inteira para `UN`, `CX` e `PCT`).
- **Reenvio seguro:** a `chaveOperacao` é gerada uma vez por pedido (serve para a fila offline de contagens). Primeira vez: `201`; reenvio com a mesma chave: `200` com o pedido original, sem recalcular a divergência, nem sob requisições simultâneas. Mesma chave com conteúdo diferente: `409 CHAVE_OPERACAO_REUTILIZADA`.
- **Aprovar:** `POST .../ajustes/{id}/aprovar`. Na mesma transação a API grava **um** movimento no razão (`AJUSTE`, ou `PERDA` para perdas; `origemTipo = AJUSTE_ESTOQUE`, `origemId` = id do pedido, operador = quem aprovou), soma a variação ao saldo e audita com saldo antes e depois. O pedido guarda `decisorId`, `decididoEm` e `movimentoId`. Reenviar a aprovação devolve o pedido já aprovado, sem novo movimento.
- **Rejeitar:** `POST .../ajustes/{id}/rejeitar` com `motivo`. Não altera saldo nem gera movimento. Pedido decidido não muda mais (`409 AJUSTE_JA_APROVADO` / `AJUSTE_JA_REJEITADO`); o banco impede alterar ou apagar o que já foi decidido.
- **Concorrência com vendas:** a aprovação soma a **variação** medida no registro ao saldo **atual**, em vez de gravar a quantidade contada como saldo final. Vendas e recebimentos lançados entre a contagem e a aprovação são preservados (ex.: saldo 10, contado 7, venda de 2 antes da aprovação: saldo final 5, não 7). A atualização trava a linha do saldo, a mesma que todo lançamento de estoque atualiza, e a decisão trava o pedido: aprovações simultâneas do mesmo ajuste geram um só movimento, e aprovar e rejeitar ao mesmo tempo terminam numa única decisão.
- **Saldo negativo:** política aprovada para o piloto: a aprovação pode deixar o saldo negativo (o movimento e o saldo registram o valor, e o saldo continua igual à soma dos movimentos). Com `ESTOQUE_PERMITIR_SALDO_NEGATIVO=false`, a aprovação que o negativaria é recusada com `409 SALDO_INSUFICIENTE` e o pedido continua pendente (rejeite e refaça a contagem, ou aprove depois de nova entrada). É a mesma configuração usada na venda (PDV-02).
- **Consulta:** `GET .../ajustes?status=&produtoId=` e `GET .../ajustes/{id}` trazem `saldoSistema` (do registro), `saldoAtual` (agora) e `variacao`, para o aprovador ver o que mudou desde a contagem.
- **Decisões da loja ainda pendentes:** se quem registra pode aprovar o próprio pedido (hoje não há bloqueio; ambos ficam gravados), alçada por valor ou quantidade, motivos em lista fechada e política de saldo negativo. Fora desta entrega: contagem por câmera e telas (UX-01, apps), contagem por lote ou validade (a contagem opera no saldo do produto; a baixa de ajuste negativo sai pelo primeiro vencimento, ver EST-03) e a baixa real por venda (o teste de concorrência simula a venda com o mesmo contrato de trava). `packages/contracts` traz `registrarAjuste`, `ajustes`, `ajuste`, `aprovarAjuste` e `rejeitarAjuste` em `clienteEstoque`.

### Validade, perdas e reposição (EST-03)

Lotes, perdas e alertas ficam em `/api/v1/lojas/{lojaId}/estoque`, sempre filtrados pela loja da sessão. Registrar perda e definir a política do produto exige `ESTOQUE_MOVIMENTAR` (a do produto também aceita `CATALOGO_GERENCIAR`); a política de validade da loja exige `LOJA_CONFIGURAR`. Consultar aceita as mesmas permissões do estoque. Toda perda e toda mudança de política são auditadas.

- **Lote na entrada:** cada item de recebimento (direto ou contra pedido de compra) com `lote` ou `validade` cria um lote com saldo próprio (`GET .../lotes?produtoId=`, `.../lotes/{id}`, `.../lotes/{id}/movimentos`). Item sem lote nem validade continua só no saldo do produto. O saldo de um lote é sempre a soma do seu razão (`estoque_movimento_lote`), que é imutável, assim como o movimento do produto. Com `PUT .../produtos/{id}/politica` (`estoqueMinimo`, `controlaValidade`), um produto passa a exigir a validade no recebimento (`400 VALIDADE_OBRIGATORIA`).
- **Saída pelo primeiro vencimento:** venda, perda sem lote informado e ajuste negativo aprovado tiram do lote de menor validade (lote sem validade por último) na mesma transação do movimento, sob a trava do saldo do produto. `GET .../produtos/{id}/saida-sugerida?quantidade=` mostra de onde tirar. O que passa dos lotes sai do estoque sem lote e, depois, segue a política de saldo negativo de sempre.
- **Item vencido:** com a política da loja ligada (padrão), a venda não tira lote vencido; se a quantidade não couber nos lotes válidos e no estoque sem lote e houver estoque vencido, responde `409 ITEM_VENCIDO` e nada é gravado. `GET`/`PUT .../politica-validade` (`bloquearVencido`, `diasAlerta`) ajusta o bloqueio e a antecedência do alerta (padrão 7 dias). A validade vale até o fim do dia indicado, no fuso da loja (`RELATORIO_FUSO`).
- **Devolução:** o item devolvido para revenda volta ao(s) lote(s) de onde a venda o tirou, sem passar do que saiu de cada um; destino `DESCARTE` não volta ao estoque.
- **Perda (descarte):** `POST .../perdas` com `chaveOperacao`, `produtoId`, `loteId` (opcional), `quantidade`, `motivo` (`VENCIMENTO`, `AVARIA`, `QUEBRA`, `EXTRAVIO` ou `OUTRO`) e `observacao` (obrigatória para `EXTRAVIO` e `OUTRO`). Baixa o saldo e o lote e grava o movimento `PERDA` com origem e responsável. A primeira confirmação responde `201`; o reenvio com a mesma chave responde `200` com a original e não baixa de novo (outro conteúdo: `409 CHAVE_OPERACAO_REUTILIZADA`). A perda nunca passa do saldo (`409 SALDO_INSUFICIENTE`) nem do saldo do lote; `VENCIMENTO` exige lote já vencido. `GET .../perdas` lista o histórico.
- **Reposição:** `GET .../alertas?dias=` traz lotes vencidos, lotes a vencer e produtos abaixo do estoque mínimo, com a falta, o que já está a caminho em pedidos aprovados ou parciais e a compra sugerida.
- **Simulação:** `GET .../simulacao?horizonteDias=30&janelaConsumoDias=30` projeta o estoque no ritmo de venda recente (vendas menos devoluções, média por dia) e aponta lotes que não serão vendidos antes de vencer (saída pelo primeiro vencimento), produtos que ficam sem estoque ou abaixo do mínimo no horizonte, a data prevista de falta e a compra sugerida. É uma estimativa só de consulta: nada é gravado.
- **Decisões da loja ainda pendentes:** quais produtos exigem lote e validade (hoje, por produto, desligado por padrão), se o bloqueio de vencido é o desejado (ligado por padrão, ajustável), alçada por valor para perdas (hoje qualquer quem tem `ESTOQUE_MOVIMENTAR` registra, com auditoria) e se vencidos podem sair com autorização. Lotes não são criados retroativamente: itens recebidos antes desta versão seguem como estoque sem lote. Contagem e carga inicial operam no saldo do produto, sem lote. Fora desta entrega: telas dos clientes e escolha manual de lote no PDV. `packages/contracts` traz `lotes`, `saidaSugerida`, `registrarPerda`, `perdas`, `politicaProduto`, `politicaValidade`, `alertas` e `simulacao` em `clienteEstoque`.

### Abrir caixa e movimentar numerário (CX-01)

Turnos, suprimentos e sangrias ficam em `/api/v1/lojas/{lojaId}/caixa`, sempre filtrados pela loja da sessão. **Abrir turno, suprimento e sangria** exigem `CAIXA_OPERAR` (Operador de Caixa, Gerente, Administrador) e só o operador que abriu o turno movimenta o numerário dele; **autorizar e rejeitar** sangria exigem `CAIXA_AUTORIZAR` (Gerente, Administrador; a migração V6 concede aos perfis padrão já existentes); consultar aceita também `RELATORIO_CONSULTAR`. Tudo é auditado.

- **Abertura e regra de turno:** `POST .../caixa/turnos` com `chaveOperacao`, `terminal` e `fundoInicial` (zero ou mais, 2 casas). O banco garante, inclusive sob aberturas simultâneas, **um turno aberto por terminal** (sem diferenciar maiúsculas) e **um por operador**: o perdedor recebe `409 TERMINAL_COM_TURNO_ABERTO` ou `409 OPERADOR_COM_TURNO_ABERTO`. O fundo vira o primeiro movimento do turno. Reenvio com a mesma chave devolve `200` com o turno original; a mesma chave com outro conteúdo é `409 CHAVE_OPERACAO_REUTILIZADA`.
- **Saldo:** soma dos movimentos **confirmados** (fundo e suprimentos somam, sangrias subtraem), calculada na consulta (`GET .../turnos/{id}` traz `saldo`, `totalSuprimentos`, `totalSangrias` e `sangriasPendentes`). Todo lançamento e toda decisão travam o turno, então o saldo nunca fica negativo (`409 SALDO_CAIXA_INSUFICIENTE`).
- **Suprimento:** `POST .../turnos/{id}/suprimentos` (`chaveOperacao`, `valor` > 0, `motivo` de 3 a 200 caracteres), lançado na hora, com saldo antes e depois. Reenvio seguro pela chave.
- **Sangria e autorização:** `POST .../turnos/{id}/sangrias`, mesmos campos. Até o limite da loja (`CAIXA_LIMITE_SANGRIA`, padrão R$ 200,00; `GET .../caixa/politica`) é lançada na hora (`CONFIRMADO`). Acima dele fica `PENDENTE`, **sem efeito no saldo**, até alguém com `CAIXA_AUTORIZAR` chamar `POST .../caixa/movimentos/{id}/autorizar` (grava `autorizadorId`, `decididoEm` e o impacto: `saldoAntes` e `saldoDepois`, e audita) ou `.../rejeitar` com motivo. Autorizações simultâneas da mesma sangria lançam uma vez só; reenviar a decisão devolve o resultado original. Fila do gerente: `GET .../caixa/movimentos?status=PENDENTE`.
- **Imutabilidade:** movimentos e a abertura do turno não podem ser apagados nem reescritos no banco; só a decisão de uma sangria pendente altera a linha.
- **Decisões da loja ainda pendentes:** o limite sem autorização (valor provisório, por loja), se o autorizador pode ser o próprio solicitante (hoje pode, desde que tenha `CAIXA_AUTORIZAR`; ambos ficam gravados), se um operador pode ter turnos em mais de um terminal (hoje não) e a política de saldo mínimo no caixa. Fora desta entrega: recebimentos de fiado em dinheiro, telas dos clientes e o cadastro de terminais (o terminal é um identificador informado). `packages/contracts` traz `clienteCaixa`.

### PDV Desktop e periféricos do caixa (DESK-02)

O PDV (Web e Desktop) agora abre o turno, conclui a venda, imprime o comprovante e fecha o turno com a mesma API dos demais canais; o Desktop acrescenta impressora térmica, gaveta e balança. Venda: **F2** escolhe o meio e abre o recebimento (dinheiro com troco; cartão e Pix com a referência confirmada); **F9** reimprime a última venda do turno; **F6** lê a balança; **F10** fecha o turno. Falha de impressão não desfaz a venda e a reimpressão não cobra nem baixa estoque de novo. Configuração por terminal, roteiro de homologação em equipamento real e pendências: [docs/homologacao-perifericos.md](docs/homologacao-perifericos.md).

### Fechar turno e conciliar numerário (CX-02)

Em `/api/v1/lojas/{lojaId}/caixa/turnos/{id}`. **Fechar** exige `CAIXA_OPERAR` e ser o operador que abriu o turno; consultar conciliação e fechamento aceita também `CAIXA_AUTORIZAR` e `RELATORIO_CONSULTAR`.

- **Esperado:** `GET .../conciliacao` mostra fundo, vendas em dinheiro (líquidas de troco), suprimentos, sangrias, devoluções e o `esperado` = fundo + vendas + suprimentos - sangrias - devoluções, só com movimentos confirmados. Cartão e Pix aparecem à parte (`totalCartaoDebito`, `totalCartaoCredito`, `totalPix`) para conferir com a maquininha e o extrato; não entram no numerário.
- **Fechar:** `POST .../fechar` com `chaveOperacao`, `valorContado` (zero ou mais, 2 casas) e `justificativa`. A API recalcula o esperado sob a trava do turno, grava esperado, contado, diferença (contado - esperado), justificativa e operador, passa o turno a `FECHADO` e audita (`CAIXA_TURNO_FECHADO`). `201` na primeira vez; reenvio com a mesma chave devolve `200` com o original e a mesma chave com outro conteúdo é `409 CHAVE_OPERACAO_REUTILIZADA`. Consulta: `GET .../fechamento`.
- **Justificativa:** obrigatória (3 a 200 caracteres) quando a diferença, em módulo, excede a tolerância `CAIXA_TOLERANCIA_FECHAMENTO` (padrão R$ 0,00, ou seja, qualquer diferença); sem ela, `422 JUSTIFICATIVA_OBRIGATORIA` e o turno continua aberto.
- **Sangria pendente** impede o fechamento (`409 SANGRIAS_PENDENTES`): o gerente autoriza ou rejeita antes.
- **Bloqueio:** com o turno fechado, venda, suprimento e sangria respondem `409 TURNO_FECHADO`, e um gatilho no banco recusa qualquer novo movimento. O fechamento é imutável. A migração é a `V9` porque a `V8` é da issue #12 (PDV-03): faça o merge da #12 antes.
- **Devolução:** o cálculo já subtrai movimentos `DEVOLUCAO`; eles passam a existir quando a #12 for integrada (a saída de dinheiro da devolução precisa usar o mesmo tipo).
- **Decisões da loja ainda pendentes:** tolerância de diferença sem justificativa (valor provisório), se diferença acima de certo valor exige aprovação do gerente (hoje só a justificativa e a auditoria), se o gerente pode fechar turno de outro operador e como tratar o fiado recebido em outro turno ou terminal e a venda offline (#30), que dependem de recebimentos e da contingência ainda não implementados.

### Carrinho do PDV por teclado (PDV-01)

Tela de venda no Web (`apps/web/src/pdv`), reaproveitada pelo Desktop. Usa só `clienteCatalogo` (busca exata por código e busca por descrição); a baixa de estoque, o pagamento efetivo e o registro no caixa ficam em PDV-02 (#11). Até AUTH-02 (#44) há uma entrada provisória de e-mail e senha (token só em memória). Exige `PDV_OPERAR`; o turno aberto (CX-01) é apenas exibido.

- **Leitor:** o campo de leitura fica sempre em foco; o leitor digita o código e tecla Enter. Leituras seguidas entram em fila e são atendidas na ordem. `3*codigo` define a quantidade antes da leitura.
- **Teclado:** Enter adiciona (ou escolhe na lista de busca); ↑/↓ escolhem a linha (ou o produto da lista); +/− ajustam a quantidade; F4 edita; Delete remove; F2 abre o pagamento (1–4 escolhem, Enter confirma); F8 limpa com confirmação; Esc cancela.
- **Código desconhecido:** o carrinho nunca é alterado. A tela avisa, devolve o código ao campo para corrigir e permite continuar lendo ou buscar pela descrição. Falha de rede também mantém o carrinho; Enter tenta de novo.
- **Valores:** centavos e milésimos inteiros, sem ponto flutuante; a linha arredonda meio centavo para cima (regra para pesáveis ainda a validar em CAT-02, #27). Quantidade inteira para `UN`, `CX` e `PCT`, até 3 casas nas demais.
- **Pendências:** Fiado só fica disponível com a rede, o caixa aberto e um cliente cadastrado (CLI-01, abaixo); a regra de identificação nas demais vendas segue pendente da loja; rascunho do carrinho offline (por operador e loja), Mobile, descontos e promoções ficam fora desta entrega. **A demonstração com leitor real (critério de aceite) ainda precisa ser feita na loja.**

### Finalizar venda com baixa e pagamento (PDV-02)

Vendas ficam em `/api/v1/lojas/{lojaId}/vendas`, sempre filtradas pela loja da sessão. **Finalizar** exige `PDV_OPERAR` e ser o operador do turno aberto informado (`turnoId`); consultar aceita também `RELATORIO_CONSULTAR`. A conclusão é auditada (`VENDA_CONCLUIDA`).

- **Atomicidade:** numa única transação a API grava venda, itens, pagamentos, troco, um movimento de estoque `VENDA` por item (saldo baixado) e o dinheiro líquido (entregue menos troco) como movimento `VENDA` no numerário do turno. Qualquer falha (estoque, preço, pagamento, turno) desfaz tudo, inclusive a numeração do comprovante. Cartão e Pix não entram no numerário físico.
- **Preço e itens:** o preço é o vigente no servidor e fica copiado no item com descrição e unidade, preservado mesmo se o catálogo mudar. O cliente pode enviar `precoEsperado`; se divergir, `409 PRECO_ALTERADO`. Quantidade com até 3 casas (inteira para `UN`, `CX`, `PCT`). Produto inativo ou de outra loja é recusado.
- **Desconto:** por item, em R$, até o valor do item. Quem tem `DESCONTO_APROVAR` (Gerente, Administrador) aprova o próprio desconto. O operador sem a permissão envia `aprovacaoDesconto` (e-mail e senha do gerente ou supervisor presente): a API valida as credenciais, exige a permissão na mesma loja, aplica o bloqueio por senhas erradas e grava o aprovador na venda (`descontoAprovadorId`) e na auditoria (`DESCONTO_APROVADO`); a senha nunca é gravada. Sem aprovação: `403 DESCONTO_NAO_AUTORIZADO`; credencial inválida, conta bloqueada ou sem permissão: `403 APROVACAO_INVALIDA`.
- **Pagamento:** `DINHEIRO`, `CARTAO_DEBITO`, `CARTAO_CREDITO` ou `PIX`, em pagamento misto. Cartão e Pix são registrados já confirmados externamente, com `referenciaExterna` (NSU, autorização ou txid), e somam no máximo o total; só o dinheiro admite troco (`PAGAMENTO_INSUFICIENTE`, `PAGAMENTO_EXCEDE_TOTAL`, `DINHEIRO_EXCEDENTE`). Fiado e cliente identificado: ver CLI-01 (abaixo).
- **Reenvio seguro:** o cliente gera a `chaveOperacao` uma vez por venda e a reutiliza no reenvio. A primeira finalização responde `201`; o reenvio responde `200` com a venda original e **não** cobra, baixa estoque, lança no caixa nem cria novo comprovante, nem sob requisições simultâneas, nem depois de o turno fechar. A mesma chave com outro conteúdo é `409 CHAVE_OPERACAO_REUTILIZADA`.
- **Timeout de cartão ou Pix:** a referência é única por loja e meio. Após o timeout, `GET .../vendas?referenciaPagamento=<referência>` localiza a tentativa original (`clienteVendas.localizarPorReferencia`): com resultado, retome com a mesma chave; lista vazia indica que nada foi registrado e o caso segue para a conciliação (FIN-02, #29). Registrar a mesma transação sob outra chave é `409 REFERENCIA_PAGAMENTO_JA_REGISTRADA`.
- **Última unidade e saldo negativo:** a baixa é uma atualização atômica do saldo, então vendas simultâneas nunca perdem baixa. **Política aprovada para o piloto:** a venda pode deixar o saldo negativo (o saldo e o razão de movimentos registram o negativo). `ESTOQUE_PERMITIR_SALDO_NEGATIVO=false` recusa a venda que passaria do saldo: só vence a que encontra saldo suficiente e as demais recebem `409 ESTOQUE_INSUFICIENTE`.
- **Consulta e reimpressão:** `GET .../vendas/{id}` devolve a venda original (base da reimpressão do comprovante) e `GET .../vendas?turnoId=` lista as do turno. Vendas, itens e pagamentos são imutáveis no banco; cancelamento e devolução são eventos que referenciam a venda (PDV-03, abaixo).
- **Fora desta entrega:** tela de pagamento e comprovante nos clientes (o carrinho do PDV-01 ainda não chama a finalização), contingência offline (PDV-04, #30), documento fiscal (FISC-01, abaixo), devolução e estorno, desconto sobre o total e desconto no total da venda. `packages/contracts` traz `clienteVendas`.

### Cancelar e devolver vendas (PDV-03)

Eventos em `/api/v1/lojas/{lojaId}/vendas/{vendaId}`: `POST /devolucoes` (parcial ou total, por item), `POST /cancelamento` (a venda inteira), `GET /devolucoes` e `GET /elegibilidade-devolucao` (o que ainda pode ser devolvido por item e por meio, e a situação derivada: `CONCLUIDA`, `DEVOLVIDA_PARCIAL`, `DEVOLVIDA`, `CANCELADA`). Registrar exige `ESTORNO_APROVAR` (Gerente e Administrador) e ser o operador do turno aberto informado, de onde sai o dinheiro; consultar aceita também `PDV_OPERAR` e `RELATORIO_CONSULTAR`. A venda original não muda.

- **Elegibilidade:** a quantidade devolvida de cada item, somando todos os eventos, nunca passa da vendida (`409 DEVOLUCAO_ACIMA_DO_ELEGIVEL`, sem efeito algum). A venda é travada durante o evento, então devoluções simultâneas do mesmo item não passam do elegível. Cancelamento só vale para venda sem devolução anterior (`409 VENDA_JA_TEM_DEVOLUCAO`).
- **Valor:** proporcional ao total do item já com desconto; a última unidade leva o resto do arredondamento, então a soma das devoluções de um item é exatamente o total dele.
- **Restituição:** o cliente informa por meio (`DINHEIRO`, `CARTAO_DEBITO`, `CARTAO_CREDITO`, `PIX`) e a soma deve ser o valor devolvido (`400 RESTITUICAO_DIVERGENTE`); por meio, não passa do que foi pago nele e ainda não restituído (`409 RESTITUICAO_ACIMA_DO_PAGO`; o troco não volta). Estorno de cartão ou Pix informa a `referenciaExterna` já confirmada, única por loja e meio (`409 REFERENCIA_RESTITUICAO_JA_REGISTRADA`). Dinheiro entra no numerário como movimento `DEVOLUCAO` (saída) do turno e não deixa o saldo negativo (`409 SALDO_CAIXA_INSUFICIENTE`); cartão e Pix não mexem no caixa físico.
- **Estoque e destino do item:** cada item informa `REVENDA` (volta ao saldo, movimento `DEVOLUCAO_CLIENTE` ligado ao item devolvido) ou `DESCARTE` (avaria ou validade: não volta ao saldo vendável e o destino fica registrado).
- **Auditoria:** motivo (3 a 200 caracteres), aprovador, turno, itens e valores ficam no evento, imutável no banco, e em `VENDA_DEVOLVIDA` ou `VENDA_CANCELADA` na auditoria.
- **Reenvio seguro:** a `chaveOperacao` é gerada uma vez por operação. A primeira resposta é `201`; o reenvio responde `200` com o evento original e não repete estoque, caixa nem restituição, nem sob requisições simultâneas nem com o turno já fechado. A mesma chave com outro conteúdo é `409 CHAVE_OPERACAO_REUTILIZADA`.
- **Pendente (fiado):** devolução e cancelamento de venda com fiado são recusados (`409 DEVOLUCAO_VENDA_FIADO_NAO_SUPORTADA`), então o cenário de devolver R$ 80 de uma venda fiada de R$ 100 com R$ 40 pagos (abater R$ 60 do saldo e tratar os R$ 20 excedentes) **não está implementado**: depende da política de excedente da loja. A restituição só aceita os quatro meios acima. Consulte #24, #33 e #34.
- **Pendente (política da loja):** prazo e quem pode devolver, devolução sem a venda original e aprovação por gerente presente (hoje o próprio aprovador registra no turno dele) seguem para decisão da loja. O cliente compartilhado é `clienteDevolucoes` em `packages/contracts`; a tela do PDV para devolução fica para outra entrega.

### Configurar loja, terminais e políticas (CFG-01)

Tudo em `/api/v1/lojas/{lojaId}/configuracao`, sempre da loja da sessão. **Consultar** (`GET`) vale para quem opera PDV, caixa ou estoque, para os clientes mostrarem as regras vigentes; **alterar** exige `LOJA_CONFIGURAR` (Administrador e Gerente por padrão). Toda alteração é auditada com valor anterior e novo (`LOJA_POLITICA_ALTERADA`, `LOJA_NOME_ALTERADO`, `LOJA_MEIO_PAGAMENTO_ALTERADO`, `LOJA_TERMINAL_CRIADO` e `LOJA_TERMINAL_ALTERADO`).

- **Política (`PUT .../politica`):** `descontoLimitePercentual` (desconto até esse % do subtotal dispensa o gerente), `sangriaLimite` (R$, sangria até o valor sai na hora), `estornoLimite` e `ajusteLimite` (R$; acima deles, só quem tem `ALCADA_SUPERIOR`, que o Administrador recebe por padrão; nulo = sem alçada), `fiadoPrazoDias` (15 ou 30) e `exigirTerminalCadastrado`. Loja sem política gravada usa o padrão (versão 0): todo desconto exige gerente, sangria de `CAIXA_LIMITE_SANGRIA` (R$ 200,00), sem alçada superior, fiado de 15 dias e terminal livre. Cada gravação envia a `versao` lida; versão velha dá `409 VERSAO_DESATUALIZADA`, e o histórico imutável fica em `loja_politica_historico`.
- **Aplicação na API:** o PDV usa o limite de desconto (acima dele, `403 DESCONTO_NAO_AUTORIZADO` sem as credenciais do gerente); o caixa usa o limite de sangria; estorno e ajuste acima da alçada dão `403 ALCADA_SUPERIOR_NECESSARIA`; meio desabilitado dá `409 MEIO_PAGAMENTO_INATIVO` na venda; terminal desativado ou, com a exigência ligada, não cadastrado dá `409 TERMINAL_INATIVO` ou `TERMINAL_NAO_CADASTRADO` ao abrir o turno.
- **Operação em andamento:** a mudança vale para operações futuras. Sangria e ajuste pendentes guardam a exigência de autorização do momento do registro (`exigiuAutorizacao`, `exigeAlcadaSuperior`); turno aberto segue aberto se o terminal for desativado; reenvio de venda já concluída devolve a original mesmo que o meio tenha sido desabilitado depois.
- **Meios de pagamento (`PUT .../meios-pagamento/{meio}`):** todos habilitados por padrão; a loja mantém ao menos um (`409 ULTIMO_MEIO_ATIVO`). **Terminais:** `POST` e `PUT .../terminais`, código único por loja sem diferenciar maiúsculas.
- **Fiado:** o prazo padrão (15 ou 30 dias) é guardado e auditado e vale para os títulos gerados por FIN-03 (abaixo). A referência do vencimento (hoje, a data da venda), os dias sem expediente e o tratamento de títulos já emitidos seguem **pendentes de decisão da loja** (#24, #33, #34).
- **Fora desta entrega:** telas de configuração nos clientes (`packages/contracts` traz `clienteConfiguracao`).

### Relatórios de operação (REL-01)

Em `/api/v1/lojas/{lojaId}/relatorios`, sempre filtrados pela loja da sessão. Tudo exige `RELATORIO_CONSULTAR` (Gerente e Administrador; Operador de Caixa e Estoquista não têm). Os relatórios leem direto os registros imutáveis (vendas, devoluções, restituições, saldos e fechamentos): o total é a soma dos lançamentos.

- **Vendas:** `GET .../vendas?de=AAAA-MM-DD&ate=AAAA-MM-DD` (datas inclusivas, no fuso da loja `RELATORIO_FUSO`, padrão `America/Sao_Paulo`; máximo de 366 dias). Traz o total (vendas, bruto, descontos, vendido, devolvido e **líquido** = vendido - devolvido), o quadro **por meio de pagamento** (recebido, restituído e líquido) e a série **por dia**. O dinheiro recebido já desconta o troco. Venda entra pela data da conclusão; devolução e cancelamento entram pela **data do evento**, não da venda original. `conferencia` mostra que vendido = soma dos meios e devolvido = soma das restituições (ambas as diferenças devem ser 0).
- **Estoque:** `GET .../estoque?q=&incluirInativos=` mostra a **posição atual** por produto (saldo, preço atual e valor a preço de venda), com contagem de produtos sem saldo e com saldo negativo. Não é histórica: o saldo é o do razão agora.
- **Fechamentos:** `GET .../fechamentos?de=&ate=` lista os fechamentos de turno pela data do fechamento (esperado, contado, diferença, justificativa e cartão/Pix para conferência) com os totais. `turnosAbertos` informa turnos ainda sem fechamento, que ficam fora dos totais. Os valores de cartão e Pix de um fechamento são os **recebidos** no turno; restituições aparecem no relatório de vendas.
- **CSV:** `.../vendas/csv?visao=DIA|MEIO`, `.../estoque/csv` e `.../fechamentos/csv` exportam com linha de **TOTAL** igual à do relatório. Formato para abrir direto no Excel em pt-BR: UTF-8 com BOM, separador `;`, vírgula decimal. Texto digitado (descrição, justificativa) que comece com `= + - @` recebe apóstrofo para não virar fórmula. Cada exportação é auditada (`RELATORIO_EXPORTADO`, com relatório, período e número de linhas).
- **Fora desta entrega:** telas dos clientes (Web, Desktop e Mobile ainda não exibem os relatórios), relatórios de fiado e contas a receber (dependem de CLI-01, #34) e de custo e margem (o custo não é guardado no produto), agrupamento por operador ou produto e exportação em outros formatos. Decisões da loja pendentes: separador e decimal do CSV (hoje padrão do Excel pt-BR) e quem além de Gerente e Administrador pode exportar. `packages/contracts` traz `clienteRelatorios`.

### Carrinho do PDV por teclado (PDV-01)

Tela de venda no Web (`apps/web/src/pdv`), reaproveitada pelo Desktop. Usa só `clienteCatalogo` (busca exata por código e busca por descrição); a baixa de estoque, o pagamento efetivo e o registro no caixa ficam em PDV-02 (#11). Até AUTH-02 (#44) há uma entrada provisória de e-mail e senha (token só em memória). Exige `PDV_OPERAR`; o turno aberto (CX-01) é apenas exibido.

- **Leitor:** o campo de leitura fica sempre em foco; o leitor digita o código e tecla Enter. Leituras seguidas entram em fila e são atendidas na ordem. `3*codigo` define a quantidade antes da leitura.
- **Teclado:** Enter adiciona (ou escolhe na lista de busca); ↑/↓ escolhem a linha (ou o produto da lista); +/− ajustam a quantidade; F4 edita; Delete remove; F2 abre o pagamento (1–4 escolhem, Enter confirma); F8 limpa com confirmação; Esc cancela.
- **Código desconhecido:** o carrinho nunca é alterado. A tela avisa, devolve o código ao campo para corrigir e permite continuar lendo ou buscar pela descrição. Falha de rede também mantém o carrinho; Enter tenta de novo.
- **Valores:** centavos e milésimos inteiros, sem ponto flutuante; a linha arredonda meio centavo para cima (regra para pesáveis ainda a validar em CAT-02, #27). Quantidade inteira para `UN`, `CX` e `PCT`, até 3 casas nas demais.
- **Pendências:** Fiado só fica disponível com a rede, o caixa aberto e um cliente cadastrado (CLI-01, abaixo); a regra de identificação nas demais vendas segue pendente da loja; rascunho do carrinho offline (por operador e loja), Mobile, descontos e promoções ficam fora desta entrega. **A demonstração com leitor real (critério de aceite) ainda precisa ser feita na loja.**

### Contingência do caixa offline (PDV-04)

O que a loja ainda não decidiu fica **desligado**: sem política gravada, o PDV não conclui venda sem rede e mostra o motivo. A política fica em `/api/v1/lojas/{lojaId}/contingencia` (migração V19, `packages/contracts`: `clienteContingencia`).

- **Política:** `PUT .../contingencia/politica` (exige `LOJA_CONFIGURAR`) grava `vendaAvulsa`, `cartaoPix` e a lista de terminais autorizados, com versão (`409 VERSAO_DESATUALIZADA`), histórico imutável e auditoria. `GET .../contingencia?terminal=` devolve a situação do terminal para quem opera o PDV; o aparelho a guarda a cada conexão.
- **Venda sem rede:** só avulsa, só nos terminais autorizados e, por padrão, só dinheiro (cartão e Pix só com a política ligada e a referência já confirmada). Fiado, cliente identificado, desconto com aprovação do gerente, abrir turno, sangria, suprimento, devolução e estorno ficam **bloqueados** sem rede, porque dependem de saldo ou de decisão confirmados na API.
- **Fila persistente:** a venda é guardada no aparelho (por loja e usuário) com a `chaveOperacao` gerada uma vez e o horário do terminal. Ao reconectar, o cliente revalida a sessão, atualiza a política e envia em ordem. `POST .../vendas` aceita `contingencia: { realizadaEm }`; a API reconfere política, terminal e meio e grava `origem=CONTINGENCIA`, o horário e a versão da política. Reenvio com a mesma chave devolve a venda original (200), sem nova baixa nem lançamento no caixa, mesmo que a política tenha sido revogada depois.
- **Ocorrências na reconexão:** estoque insuficiente (com saldo negativo desligado), item vencido, preço alterado, turno fechado, referência de cartão/Pix já registrada (pagamento incerto) e rejeição da regra ficam na fila com a mensagem da API e a orientação de tratamento. O operador pode **tentar de novo** (mesma chave); só quem tem `CAIXA_AUTORIZAR` **descarta**, com motivo, e o valor permanece no histórico. Após o envio, o documento fiscal é emitido por `clienteFiscal`; rejeição ou retorno incerto sinaliza a venda sem desfazê-la.
- **Turno:** em contingência o turno **permanece aberto**. O PDV deste aparelho não fecha o turno enquanto houver venda de contingência sem confirmação (a API não enxerga a fila local; vale só no aparelho que a guarda). O fechamento provisório com pendências **não foi implementado**: aguarda a decisão da loja (#30, #34). A API não aceita venda em turno já fechado (`409 TURNO_FECHADO`); a venda segue guardada e visível na aba **Contingência** com o valor, para decisão do gerente.
- **Interface:** a aba **Contingência** lista cada operação como permitida, bloqueada ou pendente (sempre com texto), as vendas guardadas e os totais por situação; o cabeçalho do PDV mostra as pendências.
- **Limite conhecido:** na Web/PWA o token vive só em memória; recarregar a página sem rede exige entrar de novo com rede. O Desktop recupera a última sessão verificada e a revalida antes de enviar.

### Instalar a PWA e tratar conexão instável (PWA-01)

A Web é uma PWA instalável: `apps/web/public` traz o manifesto (`manifest.webmanifest`), os ícones, a tela `offline.html` e o service worker `sw.js`. O build (`vite.config.ts`) preenche no `sw.js` a lista de arquivos do aplicativo e uma versão derivada do conteúdo, então cada publicação renova o cache. O service worker só é registrado em **https (ou localhost) de produção**; no Desktop (Electron, `file://`) e em `npm run dev` não há cache.

- **Instalar:** em Chrome/Edge/Android aparece o botão **Instalar aplicativo**; no iOS, a instrução "Compartilhar → Adicionar à Tela de Início". Para testar com o build: `npm run build -w @mercadinho/web && npm run preview -w @mercadinho/web` e abrir <http://localhost:4173> (o proxy da API continua em `VITE_API_PROXY`).
- **Sem rede:** o aplicativo abre do cache do aparelho. Nenhuma rota `/api/` passa pelo service worker; dados da loja ficam só no armazenamento local (IndexedDB), **separados por loja e usuário**. A conexão conta como perdida quando a API não responde (não só quando o aparelho avisa), com faixa de aviso na tela.
- **PDV:** mostra "Sem conexão" no topo, no rodapé e na escolha do pagamento: venda, pagamento, caixa e fiscal **só são confirmados pelo servidor**; nada é concluído offline (a contingência segue em PDV-04, #30). O carrinho é um **rascunho local** (por operador e loja), restaurado após recarregar. Sem rede, a leitura de produtos usa o catálogo salvo e informa a data dele.
- **Contagem (aba Contagem, permissão `CONTAGEM_REGISTRAR`):** consulta o catálogo salvo, guarda o rascunho a cada alteração e enfileira a contagem com `chaveOperacao` gerada uma vez. Ao recuperar a conexão: valida a sessão (`GET /auth/sessao`), envia as pendências em ordem com a mesma chave (a API devolve `200` com o original, sem duplicar) e só então atualiza o catálogo. Rejeição, falta de permissão (403) e conflito (409) ficam na fila com a mensagem da API, para **tentar de novo ou descartar** por decisão do usuário; sessão revogada (401) interrompe o envio e pede novo login. A tela mostra pendentes, problemas, última sincronização e data do catálogo.
- **Limites desta entrega:** o login exige a API online (o token fica só em memória), então após recarregar offline é preciso reconectar para entrar e retomar rascunhos e fila; a API ainda não filtra o catálogo por alteração, então a atualização traz o catálogo inteiro (a falha no meio preserva o anterior); recebimentos offline, venda/caixa/fiscal em contingência e a escolha de aparelhos ficam para #15, #30 e a definição com a loja. A fila e o armazenamento local da Web foram escritos em `apps/web/src/offline`, espelhando os de `apps/mobile` (#15): unificar em pacote compartilhado depois do merge. **A instalação nos aparelhos do piloto ainda precisa ser demonstrada.**

### App de estoque React Native (MOB-01)

App Expo em `apps/mobile` (Android prioritário no piloto). Perfil e loja vêm da API; o app só reflete as permissões: **Contagem** exige `CONTAGEM_REGISTRAR`, **Recebimento** exige `ESTOQUE_MOVIMENTAR`, e a busca de produto aceita qualquer um dos dois.

- **Login e sessão:** e-mail e senha (e código da loja só para quem tem mais de uma) em `POST /auth/login`. O primeiro acesso exige a API. O token fica no cofre do sistema (`expo-secure-store`). Ao abrir o app a sessão é revalidada em `GET /auth/sessao`: sem rede segue com a sessão já verificada (modo offline); 401 ou vencimento pedem novo login. A fila só envia depois de revalidar. Sair apaga o token e avisa se há pendências. Login provisório até AUTH-02 (#44), que entrega as telas compartilhadas.
- **Busca:** câmera (EAN-13/8, UPC, Code 128/39) ou digitação por código de barras, SKU ou nome. Com rede, a API responde (`/produtos/codigo/{codigo}` e depois `?q=`); sem rede, usa o catálogo salvo no aparelho e mostra a data dele.
- **Contagem e recebimento:** a operação é gravada primeiro na fila do aparelho com uma `chaveOperacao` gerada uma vez, e então enviada a `POST /estoque/ajustes` ou `POST /estoque/recebimentos`. O retorno da API (divergência calculada, recebimento confirmado) aparece na tela e no histórico. Contagem não altera o saldo: a divergência segue para aprovação (EST-02).
- **Offline:** catálogo e fila ficam em `AsyncStorage` sob chaves `loja + usuário`, então outro usuário ou loja no mesmo aparelho não vê nem envia as pendências. A fila sobrevive à reinicialização (operação interrompida no envio volta a pendente e reenvia com a mesma chave, sem duplicar). Sincroniza ao abrir, ao voltar ao primeiro plano, a cada 30 s e no botão. Rede e 5xx mantêm pendente; 401 pausa e pede login; 403 vira *Sem permissão*, 409 `CHAVE_OPERACAO_REUTILIZADA` vira *Conflito* e demais 4xx *Rejeitada*, todos visíveis com a mensagem da API, sem sobrescrever nada (reenfileirar ou descartar é decisão do usuário). A tela mostra pendentes, problemas e a última sincronização.
- **Layout:** uma coluna no celular; a partir de 768 dp (tablet) operação e fila lado a lado.
- **Pendências:** o protocolo de sincronização bidirecional e incremental é de #16 (PWA-01); aqui o catálogo é baixado por inteiro e a fila usa os contratos atuais. **A validação em dispositivo real (câmera, modo avião, reinício com contagem na fila, celular e tablet) ainda precisa ser feita.** Sem recebimento em lote, lote e validade, nem aprovação de ajustes no app.

Testes automatizados da lógica (fila, catálogo, sessão, quantidade) rodam com `npm test -w @mercadinho/mobile`.

### Carga inicial de produtos e saldos (MIG-01)

Importa a planilha de produtos e o inventário inicial em `/api/v1/lojas/{lojaId}/migracao/cargas`. Simular e importar exigem **`CATALOGO_GERENCIAR` e `ESTOQUE_MOVIMENTAR`** (cria produtos e lança saldo); consultar aceita qualquer uma das duas. Sempre filtrado pela loja da sessão.

- **Planilha:** CSV (exportar do Excel/LibreOffice), separador `;`, `,` ou tabulação, com aspas e BOM. O cabeçalho é reconhecido por sinônimos (`sku`/`código`, `descrição`/`produto`, `un`/`unidade`, `preço`/`preço venda`, `saldo`/`estoque`/`qtd`, `ean`/`código de barras`) ou pelo campo `mapeamento` (`{"sku":"Ref"}`). Obrigatórias: SKU, descrição, unidade e preço; saldo e códigos (separados por `|`, `,` ou espaço) são opcionais. Números aceitam `1234.56`, `1234,56` e `1.234,56`. Até 5000 linhas por envio.
- **Simulação (`POST .../simulacao`):** aplica as mesmas regras da importação **sem gravar nada** e devolve, por linha, `NOVO`, `EXISTENTE` ou `ERRO`, o saldo atual, o inventário da planilha, o ajuste que seria lançado e os problemas. Erros (a linha não é importada): campo inválido, SKU ou código repetido na planilha, código ou SKU já usado por outro produto, unidade diferente do catálogo, produto inativo, saldo fracionado em unidade inteira. Avisos (a linha entra): descrição ou preço diferentes do catálogo (o catálogo é mantido), saldo diferente do atual, saldo não informado.
- **Importação (`POST .../cargas`, com `chaveCarga`):** cadastra os produtos novos (preço inicial e códigos pelo catálogo), acrescenta códigos novos aos existentes e lança o saldo como **diferença** entre o inventário e o saldo atual (movimento `CARGA_INICIAL`, só quando a diferença não é zero), com o saldo do produto travado durante o cálculo. Todas as linhas, inclusive as com erro, ficam registradas na carga (`GET .../cargas/{id}`) e a importação é auditada.
- **Reenvio seguro:** a primeira confirmação responde `201`. A mesma `chaveCarga`, ou a mesma planilha com outra chave, responde `200` com a carga original e **não** lança nada de novo; a mesma chave com outra planilha é `409 CHAVE_OPERACAO_REUTILIZADA`. Cargas da mesma loja são serializadas, então envios simultâneos gravam uma só vez. Uma planilha corrigida (outro conteúdo) reconcilia apenas a diferença: o que já entrou não soma de novo.
- **Pendências:** a planilha real da loja e o mapeamento definitivo dependem do inventário do piloto (DISC-01, #1). Não há tela de importação nos clientes; `packages/contracts` traz `clienteMigracao`. Custo e lote iniciais ficam fora (entram por recebimento) e a política de saldo negativo segue pendente de decisão da loja.

### Auditoria, observabilidade e recuperação (OPS-01)

- **Consulta da auditoria:** `GET /api/v1/lojas/{lojaId}/auditoria` (permissão `AUDITORIA_CONSULTAR`) devolve, por registro, **usuário** (`operadorId`, `operadorNome`, `operadorEmail`), **loja** (`lojaId`), **horário** (`criadaEm`), a ação, o alvo e o `requisicaoId`. Filtros opcionais: `operadorId`, `acao`, `de` (inclusivo) e `ate` (exclusivo) em ISO-8601, além de `limite` (até 200). Sempre restrita à loja da sessão; a trilha é imutável no banco.
- **Logs estruturados:** no Docker a API escreve JSON (ECS; mude com `LOG_FORMATO=logstash|gelf`). Cada requisição recebe um `X-Request-Id` (o do cliente, se for um identificador seguro de 8 a 64 caracteres; senão um UUID), devolvido no cabeçalho da resposta e presente em todas as linhas de log (`requisicaoId`, `lojaId`, `usuarioId`) e na auditoria, o que permite seguir uma operação do log até o registro. A linha de acesso traz método, rota, status e duração; nunca query string, corpo, token nem dados pessoais.
- **Backup e restauração:** backups criptografados do PostgreSQL com cópia isolada, retenção e alertas (perfil `ops` do Compose). O procedimento, as metas de RPO e RTO e os ensaios registrados estão em [ops/RUNBOOK-RECUPERACAO.md](ops/RUNBOOK-RECUPERACAO.md) e [ops/registro-restauracoes.md](ops/registro-restauracoes.md). Para ensaiar: `./ops/ensaio-restauracao.ps1` (precisa de `BACKUP_PASSPHRASE` no `.env`).
- **Pendente:** ensaio em homologação (o registro atual é local), definição final das metas de RPO e RTO com a operação e destino real da cópia isolada.

### Homologação e piloto assistido (QA-01)

[docs/homologacao-piloto.md](docs/homologacao-piloto.md) traz a matriz de fluxos críticos, o roteiro nos equipamentos, o registro de aceite por área, as pendências impeditivas e os passos de entrada e retorno de operação. Com a API no ar, `.\ops\smoke-piloto.ps1` percorre pela API permissões, isolamento por loja, recebimento, venda, caixa, reenvio idempotente, revogação e auditoria com dados sintéticos (só em ambiente local ou de homologação). Aceite, equipamentos reais e decisões da loja ficam **pendentes** até os responsáveis registrarem.

### Aceite de cenários críticos e entrada em produção (QA-02)

[docs/aceite-producao.md](docs/aceite-producao.md) consolida o aceite sobre o QA-01: o estado das dependências, o cenário automatizado do pedido de compra ao fechamento (`PilotoPontaAPontaIntegracaoTest`, com recebimento parcial, contas a pagar, vendas e reenvios simultâneos, devolução, fechamento e acesso), os cenários que a loja executa, o aceite financeiro, o roteiro do fiado e a autorização de entrada. Cartão parcelado e fiado (#33) têm a API entregue e clientes e venda a prazo no PDV (#34) estão entregues, com homologação na loja pendente; fechamento financeiro (#35), privacidade (#38) e migração de saldos (#39) **ainda não foram entregues** e bloqueiam a entrada; nenhum aceite está registrado.

### Implantação, atualização e retorno de versão (OPS-02)

[docs/implantacao.md](docs/implantacao.md) traz o plano de implantação, as regras de migração, os gatilhos e o plano de retorno por camada, o roteiro de treinamento dos operadores e as pendências. O procedimento é automatizado e ensaiado em ambiente descartável:

- `.\ops\implantar.ps1 -Imagem mercadinho-api:<versão>` faz o backup, sobe a versão nova sem reconstruir, confere saúde, esquema e dados (vendas, estoque, caixa) e **volta sozinho** à versão anterior se algo falhar.
- `.\ops\retornar-versao.ps1 -Para mercadinho-api:<versão>` é o retorno manual, também com backup e conferência dos dados.
- `.\ops\ensaio-virada.ps1` simula a virada completa (migração que falha, retorno automático, fila de sincronização reenviada, migração aditiva, retorno com esquema avançado, restauração do backup pré-implantação e Web publicada). `-Manter` deixa o ambiente de ensaio no ar para treinar os operadores. Resultados em [ops/registro-ensaios-virada.md](ops/registro-ensaios-virada.md).
- `.\ops\verificar-migracoes.ps1` (no CI dos PRs) bloqueia migração que quebraria o retorno de versão: o retorno volta só a aplicação, então cada versão só acrescenta ao esquema.
- A API usa `API_IMAGE` e a Web/PWA publicada (nginx com proxy de `/api`), `docker compose --profile web up -d --build web`, usa `WEB_IMAGE`; em implantação use sempre etiquetas exatas, nunca `latest`.
- **Pendente (humano):** treinamento e simulação de virada com a equipe, responsáveis, onde hospedar, TLS, canal de distribuição do Mobile e reinstalação do Desktop anterior em terminal limpo (docs/implantacao.md, seção 11).

### Conciliação de cartão e Pix (FIN-02)

Compara o extrato da adquirente ou do PSP com os pagamentos e estornos do PDV, em `/api/v1/lojas/{lojaId}/conciliacao`. **Importar, reprocessar e resolver** exigem `CONCILIACAO_GERENCIAR` (Administrador e Gerente, por padrão); **consultar** aceita também `RELATORIO_CONSULTAR`. Sempre na loja da sessão.

- **Arquivo (`POST .../arquivos`):** JSON `{ adquirente, nomeArquivo?, csv }`, com cabeçalho `tipo;meio;referencia;data;data_credito;bruto;taxa;liquido` (ordem livre; `data_credito` opcional; informe `taxa` ou `liquido`, e `liquido = bruto - taxa`). `tipo` é `VENDA` ou `ESTORNO`; `meio`, `CARTAO_DEBITO`, `CARTAO_CREDITO` ou `PIX`; valores com vírgula ou ponto; datas `aaaa-mm-dd` ou `dd/mm/aaaa`; até 5.000 transações. O arquivo é aceito inteiro ou recusado inteiro (`400 ARQUIVO_INVALIDO`, com os erros por linha).
- **Sem duplicar:** o conteúdo (normalizado) tem impressão SHA-256 única por loja, então reimportar o mesmo arquivo, mesmo com outro nome, devolve `200` com o original e `repetido: true`. Cada transação (loja, tipo, meio, referência) existe uma só vez também entre arquivos que se sobrepõem; as repetidas são ignoradas e as de valor diferente voltam em `referenciasConflitantes`.
- **Comparação:** por loja, meio e referência externa (NSU, autorização, txid), vendas contra `venda_pagamento` e estornos contra as restituições de devolução e cancelamento. Estados: `CONCILIADA`; `PENDENTE` com divergência `SEM_REGISTRO` ou `VALOR_DIFERENTE` (traz o `valorSistema`); `RESOLVIDA`.
- **Resumo (`GET .../resumo?de&ate`):** bruto, taxas, estornos e **recebimento líquido** (vendas líquidas menos estornos líquidos, por data da transação), totais por meio, contagem por estado e os `pagamentosSemRetorno`: pagamentos de cartão ou Pix do PDV que o extrato não trouxe. Transações com filtros em `GET .../transacoes`.
- **Resolução auditada (`POST .../transacoes/{id}/resolucao`):** ação (`ACEITAR_DIVERGENCIA`, ou `ESTORNADA_EXTERNAMENTE` só para `SEM_REGISTRO`) e motivo obrigatório. Gravam operador, data, divergência e valor de sistema numa tabela imutável e na auditoria (`CONCILIACAO_DIVERGENCIA_RESOLVIDA`).
- **Venda incerta após timeout:** consulte `GET .../vendas?referenciaPagamento=` (`clienteVendas.localizarPorReferencia`). Se vier vazia e o PSP confirmou, a transação fica `PENDENTE / SEM_REGISTRO`, visível na lista e no resumo. Registre a venda pelo PDV com a chave de operação original e a mesma referência (a finalização é idempotente e a referência é única por loja e meio) e rode `POST .../reprocessamento`, que a concilia. A conciliação **só lê o PDV**: não cobra, não baixa estoque e não cria venda, e reprocessar ou reenviar não duplica nada (coberto em `ConciliacaoIntegracaoTest`).
- **Pendências e fora desta entrega:** integração direta com API de adquirente ou PSP (só arquivo), formato real do extrato da adquirente da loja (o layout acima é o contrato inicial e depende do arquivo real do piloto), lançamento da taxa e da data de crédito no fluxo de caixa de FIN-01 (#28), tratamento de chargeback e telas dos clientes. A migração é a `V18`. `packages/contracts` traz `clienteConciliacao`.

### API fora do Docker (desenvolvimento)

Suba só o banco (`docker compose up -d db`) e rode:

```powershell
cd apps/api; ./mvnw spring-boot:run
```

### Contas a receber e agenda de liquidação (FIN-03)

Títulos, parcelas, baixas, estornos e divergências ficam em `/api/v1/lojas/{lojaId}/financeiro`, sempre filtrados pela loja da sessão. Permissão nova: `RECEBIVEL_RECEBER` (registrar recebimentos), dada por padrão a Administrador, Gerente e Operador de Caixa. **Gerar título de cartão ou Pix** e **registrar divergência** exigem `FINANCEIRO_GERENCIAR`; **gerar o fiado**, `PDV_OPERAR` ou `FINANCEIRO_GERENCIAR`; **receber**, `RECEBIVEL_RECEBER` ou `FINANCEIRO_GERENCIAR`; **estornar**, `ESTORNO_APROVAR`; **consultar**, `FINANCEIRO_CONSULTAR`, `RELATORIO_CONSULTAR` ou as de gerar e receber. Tudo é auditado. Migração `V20`.

- **Cartão e Pix (`POST .../contas-receber/pagamentos`):** um **pagamento** de cartão ou Pix da venda gera um único título (`201`; reenvio com a mesma `chaveOperacao` devolve `200` com o original; outra chave para o mesmo pagamento é `409 TITULO_JA_GERADO`). A agenda tem de 1 a 24 parcelas só no crédito (débito e Pix, uma), cada uma com **bruto, taxa e líquido** (`líquido = bruto - taxa`) e vencimento; a soma do bruto tem de bater com o pagamento (`422 TOTAL_DIVERGENTE_DO_PAGAMENTO`). O intermediário (adquirente ou PSP) fica no título. Pagamento em dinheiro entra no caixa e não gera título (`422 PAGAMENTO_EM_DINHEIRO`); venda cancelada também não (`409 VENDA_CANCELADA`).
- **À vista liquidada:** com `liquidado: true` (e `dataLiquidacao`, padrão hoje) as parcelas nascem baixadas pelo líquido: o título registra bruto, taxa e líquido, mas **não deixa saldo em aberto** (nem na agenda, nem nas faixas de atraso).
- **Saldo e atraso:** o saldo é medido no líquido. `GET .../contas-receber` filtra por situação, origem (`CARTAO`, `PIX`, `FIADO`), cliente, venda e vencimento; `GET .../contas-receber/{id}` traz parcelas (saldo, `emAtraso`, `diasAtraso`), baixas, estornos e divergências; `GET .../contas-receber/faixas-atraso` soma o saldo a vencer e em atraso de 1 a 30, 31 a 60, 61 a 90 e acima de 90 dias.
- **Recebimento (`POST .../contas-receber/{id}/parcelas/{parcelaId}/baixas`):** parcial ou total, com `chaveOperacao`, `valor`, `meio` (`DINHEIRO`, `PIX`, `TRANSFERENCIA`, `CARTAO_DEBITO`, `CARTAO_CREDITO`, `OUTRO`) e **comprovante numerado por loja** (`GET .../baixas/{baixaId}/comprovante`). Valor acima do saldo é `422 VALOR_ACIMA_DO_SALDO`; as baixas e os estornos do mesmo título são serializados pelo bloqueio da linha do título, então baixas simultâneas não passam do saldo e o reenvio (inclusive em paralelo) vale uma vez. A baixa e a parcela são imutáveis no banco, e só o valor recebido da parcela muda, pela API.
- **Caixa:** só o **dinheiro** mexe no numerário, e entra no **turno do operador que recebe** (`turnoId`, obrigatório, o turno aberto da própria sessão) na **data da baixa**, como movimento `RECEBIMENTO`: não é venda, não cria venda nova e não baixa estoque. O fechamento mostra a linha **recebimentos** (líquida de estornos) dentro do esperado, na conciliação do turno, no relatório e no CSV de fechamentos. Receber em outro turno ou terminal que o da venda funciona do mesmo jeito. **Pix e cartão** ficam no meio correto, exigem `referenciaExterna` (única por loja e meio: repetir é `409 REFERENCIA_JA_UTILIZADA`, para reconciliar pela referência original antes de repetir uma operação em timeout) e nunca tocam o numerário. A liquidação de um título de cartão ou Pix também não altera o numerário nem os totais de cartão e Pix do turno, que seguem como conferência da venda original: **a venda e a liquidação não são somadas como duas entradas**.
- **Estorno (`POST .../contas-receber/{id}/baixas/{baixaId}/estornos`):** cria um lançamento ligado à baixa original (que permanece) e **recompõe o saldo** da parcela; cada baixa é estornada uma vez (`409 BAIXA_JA_ESTORNADA`) e um estorno não é estornável. Se o recebimento foi em dinheiro, informe o `turnoId` aberto do operador da sessão: o valor sai do numerário desse turno (`ESTORNO_RECEB`, sem deixar o saldo do turno negativo).
- **Conciliação (FIN-02, #29):** a baixa aceita `conciliacaoTransacaoId`, a transação de venda **já conciliada** da mesma venda que confirma o recebimento; transação pendente (`422 TRANSACAO_NAO_CONCILIADA`), de outra venda (`422 TRANSACAO_DE_OUTRA_VENDA`) ou que passaria do líquido do extrato (`422 VALOR_ACIMA_DA_TRANSACAO`) é recusada. O mesmo vínculo é copiado ao estorno, que devolve o líquido à transação.
- **Divergências:** `POST .../parcelas/{parcelaId}/divergencias` registra o esperado (saldo em aberto da parcela) contra o valor realmente recebido e o motivo, sem alterar o saldo; `POST .../divergencias/{id}/resolucao` a encerra com a decisão. As duas são auditadas e a divergência registrada é imutável.
- **Projeção de caixa (`GET .../projecao-caixa?de&ate`, #28):** por dia, as **entradas** (recebimentos menos estornos na data efetiva, e o previsto pelo saldo em aberto por vencimento) contra as **saídas** de contas a pagar (FIN-01), com os saldos realizado e projetado e o vencido antes do período. A venda em dinheiro fica no numerário do turno; a de cartão e Pix só entra aqui quando liquidada, uma vez.
- **Fiado (P0):** `POST .../contas-receber/fiado` gera **um título por venda**, ligado à venda e ao cliente (`clienteId`), com uma parcela vencendo em **15 ou 30 dias** (`prazoDias`; padrão, o da política da loja) contados da **data da venda**, referência provisória até a decisão da loja (#24). O valor não passa do total da venda (`422 VALOR_ACIMA_DA_VENDA`) e a parcela fiada não compõe o dinheiro recebido na venda. Reenvio não duplica o título e uma segunda chave para a mesma venda é `409 FIADO_JA_GERADO`. **Saldo em aberto bloqueia** novo fiado do cliente (`409 CLIENTE_BLOQUEADO_FIADO`; `GET .../fiado/clientes/{clienteId}` mostra saldo, vencido e `bloqueado`): a baixa parcial mantém o bloqueio, a quitação integral libera e o estorno que reabre o saldo o restabelece. A validação roda sob um bloqueio por cliente que também protege os estornos, então compra e estorno simultâneos não passam pelo bloqueio (`ContaReceberService.exigirFiadoLiberado` é o ponto que o PDV chama na mesma transação da venda, CLI-01). O fiado exige cliente com cadastro válido e ativo (`409 CLIENTE_INVALIDO`).
- **Pendências de negócio (a confirmar com a loja):** a referência do vencimento do fiado e os dias sem expediente (#24); o tratamento dos R$ 20 excedentes na **devolução de fiado parcialmente pago** (devolver R$ 80 de uma dívida de R$ 100 com R$ 40 pagos abate R$ 60 do saldo): o abatimento **não foi implementado**, porque depende da política aprovada pela loja e da integração com a devolução (#12); prazos e taxas reais de cada adquirente (a agenda é informada, não calculada).
- **Fora desta entrega:** geração automática do título para cartão e Pix na finalização da venda (o título de fiado nasce na venda, CLI-01), importação do repasse da adquirente, chargeback, migração de saldos antigos (#39) e telas dos clientes. `packages/contracts` traz `clienteContasReceber`.

### Clientes e venda a prazo (CLI-01)

Cadastro em `/api/v1/lojas/{lojaId}/clientes`, sempre da loja da sessão; migração `V21`. Permissões novas: `CLIENTE_CADASTRAR` (cadastrar, consultar e alterar contato; Administrador, Gerente e Operador de Caixa) e `CLIENTE_GERENCIAR` (documento completo e contato, trocar documento, inativar e histórico; Administrador e Gerente). Quem opera o PDV também consulta. Tudo é auditado.

- **Dados mínimos:** nome e CPF ou CNPJ **válido** (dígitos verificadores conferidos; com ou sem pontuação, guardado só com dígitos); telefone (10 a 15 dígitos) e e-mail são opcionais.
- **Duplicidade (`409 CLIENTE_DUPLICADO`, informa o cadastro existente):** mesmo documento na loja, ou mesmo nome (sem acento e caixa) com o mesmo telefone. O banco garante isso sob cadastros simultâneos; a mesma pessoa pode existir em outra loja.
- **Privacidade:** sem `CLIENTE_GERENCIAR` o documento vem mascarado (`***.***.***-25`) e não há telefone nem e-mail; a auditoria nunca guarda o documento inteiro. `GET .../clientes/{id}/historico` (vendas identificadas e títulos de fiado) exige `CLIENTE_GERENCIAR` ou `FINANCEIRO_CONSULTAR` e a consulta é auditada. Buscas: `GET .../clientes?q=` (nome, documento ou telefone; só ativos por padrão), `GET .../clientes/documento/{doc}` e `GET .../clientes/{id}/fiado` (saldo e bloqueio).
- **Inativar:** exige `CLIENTE_GERENCIAR` e é recusado com fiado em aberto (`409 CLIENTE_COM_FIADO_ABERTO`). Cliente inativo não é identificado em venda (`409 CLIENTE_INATIVO`).
- **Venda (`POST .../vendas`):** `clienteId` identifica um cliente cadastrado e ativo da loja (`409 CLIENTE_INVALIDO`: sem cadastro válido não há identificação nem fiado). **Qualquer saldo de fiado em aberto bloqueia a venda ao cliente identificado, em qualquer meio** (`409 CLIENTE_BLOQUEADO_FIADO`); baixa parcial mantém, quitação integral libera e estorno que reabre saldo bloqueia de novo. `fiado: {valor, prazoDias}` (15 ou 30; omitido usa o padrão da loja) deixa essa parte do total a prazo e gera o título **na mesma transação** da venda; cartão, Pix e dinheiro cobrem o resto, e `pagamentos` pode ficar vazio quando o fiado cobre tudo. O fiado **não entra no caixa nem em `venda_pagamento`**; o recebimento é a baixa do título (FIN-03), no turno e meio corretos. A validação roda sob o bloqueio por cliente (antes do turno, a mesma ordem do estorno), então vendas simultâneas ao mesmo cliente autorizam uma só; o reenvio com a mesma `chaveOperacao` devolve a venda original mesmo com o cliente já bloqueado. `POST .../contas-receber/fiado` também passou a exigir cliente com cadastro válido.
- **Sem rede:** o PDV não identifica cliente nem vende a prazo, porque o saldo não pode ser verificado; a API recusa `clienteId` e `fiado` na venda de contingência (`409 CONTINGENCIA_CLIENTE_NAO_PERMITIDO`).
- **PDV Web e Desktop:** no pagamento (F2) há a busca do cliente (nome, CPF/CNPJ ou telefone) com o saldo de fiado, e a opção **5 · Fiado**, liberada só com a rede, cliente escolhido e sem saldo em aberto; o prazo (15 ou 30) é escolhido ali e o comprovante mostra a parte a prazo e o cliente. `packages/contracts` traz `clienteClientes` e os campos `clienteId` e `fiado` da venda.
- **Devolução de venda com fiado:** devolução e cancelamento são recusados (`409 DEVOLUCAO_VENDA_FIADO_NAO_SUPORTADA`) até a loja aprovar o abatimento do saldo e o tratamento do excedente (#12, #33); assim nada é restituído em dinheiro pelo que o cliente ainda não pagou.
- **Decisão pendente da loja (identificação):** quando a identificação é obrigatória fora do fiado, se a venda avulsa é permitida e como impedir que ela contorne o bloqueio. **Hoje a venda sem cliente continua permitida e não é bloqueada**: o bloqueio só alcança o cliente identificado. Registrar e homologar a regra aprovada no PDV online e offline (#30) antes da produção.
- **Fora desta entrega:** telas de cadastro e de histórico (a API e o contrato estão prontos; o PDV só busca e identifica), importação de clientes e saldos antigos (#39), Mobile, consentimento e retenção de dados pessoais (#38).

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

### Desktop (DESK-01)

O renderer carrega a interface empacotada pelo esquema próprio `mercadinho-app://interface` (nunca `file:` nem `http:`), com política de conteúdo restrita (`connect-src 'self'`). As chamadas `/api/...` do renderer são encaminhadas pelo processo principal para a API configurada, sem CORS; só caminhos `/api/` seguem e o destino é sempre a origem da API. O preload expõe apenas `consultarSaude` e `sessao.ler/guardar/limpar`; o processo principal só atende o quadro principal da interface empacotada e valida o formato do que recebe. O executável sai com os fuses do Electron endurecidos (`runAsNode` e inspeção por linha de comando desligados, só carrega do `asar` com verificação de integridade) e aceita uma única instância por terminal.

- **URL da API do terminal:** variável `MERCADINHO_API_URL` ou `apiUrl` em `%APPDATA%\Sistema Mercadinho\config.json` (ex.: `{ "apiUrl": "https://api.minhaloja.com.br" }`). Padrão: `http://localhost:8080`. Só aceita http(s).
- **Sessão do operador:** depois do login o token é guardado cifrado pelo Windows (`safeStorage`/DPAPI, perfil do usuário) em `sessao.bin`, um único registro por terminal. Ao reabrir, o app só libera o acesso depois que a API revalida a sessão (`GET /api/v1/auth/sessao`): 401 (expirada ou revogada) apaga o registro e pede nova entrada; sem rede ou API fora do ar, nenhum acesso é liberado e o app revalida sozinho ao reconectar. Sem cifra do sistema, nada é gravado. A duração da sessão é a da API (`mercadinho.seguranca.sessao-horas`, 12 h).
- **Logout e troca de operador:** apagam o registro local, voltam à entrada e revogam a sessão na API (sem rede, ela só deixa de valer ao expirar). Catálogo e fila de contagens ficam isolados por usuário e loja.
- **Escopo:** a entrada de e-mail e senha ainda é a provisória do Web; telas, seleção de loja e demais estados de AUTH-02 (#44) serão integrados quando entregues. O isolamento entre lojas continua sendo imposto pela API (testes de `AcessoIntegracaoTest`).

### Sincronização online e offline do Desktop (DESK-03)

O Desktop reaproveita o protocolo de #16 (`apps/web/src/offline`): catálogo, fila de contagens e rascunhos (contagem e carrinho do PDV) ficam no armazenamento do renderer, que o Electron mantém no perfil do usuário do Windows (`%APPDATA%\Sistema Mercadinho`), sob chaves `loja + operador`; outro operador ou loja no mesmo terminal não vê nem envia as pendências.

- **Reabertura sem rede:** o login guarda, junto do token cifrado (`sessao.bin`), o instantâneo da última resposta de `GET /auth/sessao` aceita pela API (operador, loja, perfil, permissões). Se a API não responde ao reabrir, o terminal entra com esse instantâneo até a validade do token e mostra "Terminal reaberto sem rede". Catálogo salvo e contagens funcionam; venda, pagamento, caixa e fiscal continuam exigindo a API (nada é concluído offline). Sessão guardada por versão anterior (sem instantâneo) segue exigindo a API. 401 ao reabrir apaga o registro e pede nova entrada.
- **Reconexão:** ao voltar a rede, a sessão é revalidada antes de qualquer envio; as permissões atuais da API substituem as do instantâneo (perda de permissão some da interface na hora e o instantâneo é regravado); 401 pausa o envio e pede nova entrada. A fila reenvia com a mesma `chaveOperacao`, então a API não duplica o movimento. Rejeição, conflito e falta de permissão ficam visíveis na fila, sem sobrescrever nada.
- **Pendências e conflitos:** faixa de conexão, contador de contagens pendentes e com problema em todas as áreas, última sincronização e data do catálogo na tela de contagem.
- **Decisão pendente (#30):** a política de contingência de venda, caixa, pagamento e fiscal ainda não foi definida com a loja, então **nenhuma venda é feita offline**; o PDV bloqueia a finalização sem a API. O critério "venda offline, fechamento com operação pendente e sincronização tardia no turno original" fica para depois dessa decisão. **Também precisa de decisão da loja:** reabrir o terminal sem rede com a última sessão verificada permite operar o catálogo e as contagens locais até a reconexão, mesmo que a sessão tenha sido revogada nesse intervalo (a API nega os envios com 401/403 na reconexão).
- **Homologação no terminal Windows (queda de rede e falha de periférico) ainda precisa ser feita na loja.** O ensaio automatizado abaixo cobre queda, reinício offline, reconexão e idempotência no Electron real.

Ensaio ponta a ponta no Electron real contra uma API simulada (Windows; precisa do build do Web e do Desktop e do binário do Electron):

```powershell
npm run build -w @mercadinho/web; npm run build -w @mercadinho/desktop
npm run e2e -w @mercadinho/desktop                    # usa o Electron do repositório
node apps/desktop/e2e/smoke.mjs "C:\caminho\Sistema Mercadinho.exe"   # ou um executável empacotado/instalado
node apps/desktop/e2e/offline.mjs                     # DESK-03: queda, reinício offline, reconexão e idempotência
```

### Instalador Windows

```powershell
npm run build -w @mercadinho/web; npm run dist -w @mercadinho/desktop   # gera apps/desktop/release/*.exe
```

O instalador (NSIS, por usuário, sem assinatura de código por enquanto) é gerado no job `instalador-windows` do pipeline, que o instala em silêncio num runner limpo e roda o ensaio acima no aplicativo instalado. Assinatura de código, ícone da loja e atualização automática ficam pendentes.

## Verificações (as mesmas do pipeline)

```powershell
npm run verify                  # lint, tipos, testes e build de Web, Desktop, Mobile e contratos
cd apps/api; ./mvnw verify      # testes de integração com PostgreSQL isolado (Testcontainers; requer Docker)
```
