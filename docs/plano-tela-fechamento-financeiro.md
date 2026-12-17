# Plano de trabalho: tela de fechamento financeiro e margem (issue #35)

Contexto: o PR #73 entregou a API do fechamento (apuração, conferências, fechar, reabrir, ajustes, critério de custo e classificação de despesas) e o PR #97 a tela Financeiro, que só **lê** a apuração. Hoje não há como fechar nem reabrir um período, lançar ajuste, classificar despesa ou escolher o critério de custo pela interface. Este plano cobre essa tela.

## 1. Análise

| Critério da issue | API (já existe) | Situação na tela |
|---|---|---|
| Período reconcilia com caixa e títulos | `GET /financeiro/apuracao` devolve `conferencias` (esperado × apurado × diferença) e `pendencias` | Mostra competência, caixa e pendências; **não mostra as conferências** |
| Margem usa custo histórico definido | `PUT /financeiro/politica-custo` (FECHAMENTO_FINANCEIRO); padrão aprovado da loja: custo médio | Sem tela para definir ou ver o critério |
| Fechamento exige permissão e justificativa | `POST /financeiro/fechamentos` (FECHAMENTO_FINANCEIRO), justificativa de 10 a 300 caracteres, `aceitarDivergencias` quando há diferença | Ausente |
| Reabertura exige permissão e justificativa | `POST /financeiro/fechamentos/{id}/reabertura` (FECHAMENTO_REABRIR), só o mais recente | Ausente |
| Fechamento recebe ajustes auditados | `POST /financeiro/fechamentos/{id}/ajustes` | Ausente |
| Classificar despesas | `GET/PUT /financeiro/classificacao-despesas` (FINANCEIRO_GERENCIAR); categoria sem classe impede o fechamento | Ausente |

Regras mantidas: a API valida permissão, loja, período e duplicidade; a tela só orienta. Chave de operação por tentativa, reaproveitada no reenvio (`useChavePorConteudo`). Sem mudança de contrato nem de API.

## 2. Decisões

- A tela vive dentro de **Financeiro** (mesmo período já escolhido), em um componente novo `Fechamento`, em vez de um item de menu novo. A aba continua visível com FINANCEIRO_CONSULTAR, RELATORIO_CONSULTAR ou FECHAMENTO_FINANCEIRO; cada ação aparece conforme a permissão (FECHAMENTO_FINANCEIRO, FECHAMENTO_REABRIR, FINANCEIRO_GERENCIAR).
- Fechar fica desabilitado enquanto houver pendência (nenhuma justificativa supera). Com diferença nas conferências, só fecha marcando "Aceitar as divergências" e com justificativa.
- Reabrir só é oferecido no fechamento mais recente com situação FECHADO.
- A classificação de despesa usa campo livre de categoria (vazio vale para "sem categoria") e seletor de classe, porque a API não lista as categorias sem classe de forma estruturada; a mensagem da pendência já nomeia as categorias.

## 3. Passos

1. Serviço: `ServicoFechamento` (apurar já existe) com política de custo, classificação, fechar, listar, detalhar, reabrir e ajustar, ligado a `clienteFechamento` em `App.tsx`.
2. Tela: conferências do período, critério de custo, classificação de despesas, fechar período, histórico com detalhe, reabertura e ajustes.
3. Testes automatizados de cada fluxo, das permissões e dos erros da API.
4. Validação: lint, typecheck (Web, Desktop, Mobile), testes, build e `git diff --check`.
5. Verificação com a pilha isolada no navegador: definir critério, classificar despesa, fechar com e sem divergência, ajuste, reabrir e conferir o bloqueio de lançamento em período fechado.
6. PR com a evidência e o que ficar sem verificar.

## 4. Fora do escopo

- Exportação do fechamento e relatórios de margem por produto além do que a apuração já devolve.
- Decisões de negócio ainda abertas da loja (o padrão aprovado de custo médio é mantido).

## 5. Resultado da verificação (API real, pilha isolada, 16/12/2026)

Pilha `docker compose -p mercadinho-revisao` com dados sintéticos (duas despesas de novembro: Energia R$ 120,00 e Aluguel R$ 800,00), já encerrada. Período de 01/11 a 30/11/2026.

- **Conferências:** as 12 conferências aparecem com esperado, apurado e diferença; "Todas as conferências fecham (diferença zero)".
- **Pendência bloqueia:** com as duas categorias sem classe, a apuração trazia a pendência de despesas não classificadas e "Fechar período" ficava desabilitado.
- **Classificar:** Energia como operacional e Aluguel como administrativa; a pendência sumiu e "Despesas por categoria" passou a mostrar R$ 800,00 e R$ 120,00.
- **Fechar:** justificativa curta recusada pela tela; com texto válido o período fechou ("fechamento 1") e entrou no histórico.
- **Ajuste:** ajuste de despesa operacional de R$ 50,00 lançado no fechamento 1. Ele entra na apuração do dia do lançamento (dezembro mostrou despesas de R$ 50,00 e resultado de -R$ 110,00, somando as perdas ajustadas); a fotografia de novembro não mudou.
- **Reabrir:** justificativa exigida; o fechamento 1 passou a "Reaberto", com a justificativa visível. Fechado de novo, virou o fechamento 2 (o 2 fechado e o 1 reaberto no histórico).
- **Período fechado:** despesa com competência em 20/11 recusada pela API com `PERIODO_FECHADO`.
- **Período em curso:** dezembro (inclui hoje) mostrou a pendência "só se fecha depois do último dia" e o botão desabilitado.
- **Defeito encontrado e corrigido na verificação:** depois de qualquer ação, a tela recarregava a apuração e desmontava o bloco de fechamento, fechando o detalhe aberto e apagando o aviso. A recarga agora é silenciosa; há teste para isso.

Sem verificação no navegador: fechamento com divergência aceita (coberto por teste de tela e pelo teste de API `FechamentoFinanceiroIntegracaoTest`), perfil só de consulta (coberto por teste de tela), custo e margem com vendas reais (a pilha não tinha vendas) e a escolha do critério de custo "última compra".
