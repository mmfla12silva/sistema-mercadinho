# Plano de trabalho: telas de Compras e Contas a pagar (fase 3)

## 1. Análise

A API e o contrato (`clienteCompras`, `clienteFinanceiro`) já existem; falta a interface Web.

**Contas a pagar** (`/financeiro/contas-pagar`): ler com FINANCEIRO_GERENCIAR, FINANCEIRO_CONSULTAR ou RELATORIO_CONSULTAR; gerar despesa e pagar com FINANCEIRO_GERENCIAR; estornar com ESTORNO_APROVAR. Pagamento por parcela, valor até o saldo, data não futura (`DATA_FUTURA`), chave de operação idempotente, estorno referenciando a baixa original (nunca altera a baixa). Despesa em período fechado é recusada (`PERIODO_FECHADO`). Obrigação de compra nasce do documento de compra.

**Compras** (`/compras/pedidos`, `/fornecedores`): ler com COMPRA_GERENCIAR, COMPRA_APROVAR, ESTOQUE_MOVIMENTAR ou RELATORIO_CONSULTAR; criar/editar/cancelar COMPRA_GERENCIAR; aprovar COMPRA_APROVAR; receber ESTOQUE_MOVIMENTAR. Rascunho → aprovado → recebido parcial/total ou cancelado. Recebimento exige justificativa se a quantidade passa do pendente ou o custo difere do pedido (422 `JUSTIFICATIVA_OBRIGATORIA`); reenvio com a mesma chave não duplica a entrada.

## 2. Entregas (no mesmo PR, em commits separados por área)

### Entrega A: Contas a pagar (menu Gestão, "A pagar")
- Lista com filtros (situação, origem, vencimento), totais em aberto e vencido, e destaque de parcelas em atraso.
- Detalhe da conta: parcelas, baixas e estornos.
- Pagar parcela (valor, data, meio, observação) com chave idempotente; erro da API na tela.
- Estornar baixa com motivo (só com ESTORNO_APROVAR).
- Nova despesa (fornecedor opcional, descrição, categoria, nº de parcelas e vencimentos; soma = total).
- Quem só consulta não vê os botões.

### Entrega B: Compras (menu Gestão, "Compras")
- Fornecedores: lista, cadastro, edição, ativar/inativar.
- Pedidos: lista por situação; novo pedido em rascunho (fornecedor, previsão, itens com produto/quantidade/custo); editar rascunho; aprovar; cancelar com motivo.
- Receber entrega: itens, quantidade, custo, lote/validade, justificativa quando a API exigir; documento de referência.

## 3. Fora do escopo (próximo passo)
- Documentos de compra (registro, conferência, divergências, geração de obrigação a partir do documento) e devolução ao fornecedor.
- Fluxo de caixa (já existe no Financeiro e no Painel).

## 4. Verificação
lint, typecheck (Web, Desktop, Mobile), testes, build; no navegador com a API real em pilha isolada: pagar parcial/total, estornar, despesa parcelada, perfil só de consulta; pedido de ponta a ponta (criar, aprovar, receber com e sem justificativa, cancelar) e saldo do estoque atualizado.

## 5. Resultado da verificação (API real, pilha isolada)

**A pagar:** lista com totais (a pagar R$ 100,00, vencido R$ 0,00); pagamento parcial de R$ 20,00 (saldo 80,00, parcela parcialmente paga); estorno com motivo (saldo volta a 100,00, pagamento marcado "Estornado", estorno listado); despesa de R$ 100,00 em 3 parcelas lançada (total a pagar passou a R$ 200,00).

**Compras:** menu Compras com pedidos e fornecedores; entrega parcial do pedido aprovado (8 de 20, custo 11,50 contra 11,00): sem justificativa a tela bloqueou, com justificativa o estoque recebeu e o pedido ficou "Recebido em parte" com pendente 12; novo pedido de Feijão (30 × 5,20 = R$ 156,00) salvo como rascunho.

**Perfil só de consulta (RELATORIO_CONSULTAR):** vê Compras e a lista de pedidos, sem "Novo pedido" e sem nenhum botão de ação no detalhe.

**Não verificado no navegador:** aprovar o rascunho (feito só por teste automatizado; o administrador do teste seguiu para outras ações), cancelar pedido/saldo, edição de rascunho, cadastro e inativação de fornecedor, pagamento em atraso e erros específicos da API (cobertos com erro simulado).
