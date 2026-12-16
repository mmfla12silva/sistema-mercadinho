# Plano de trabalho: documentos de compra, conferência e devolução ao fornecedor (fase 3)

Continuação do `docs/plano-compras-contas-pagar.md` (itens que ficaram fora do escopo).

## 1. Análise (API existente, COM-02)

- **Registrar documento** (COMPRA_GERENCIAR): fornecedor, número (zeros à esquerda não criam outro), série, chave de acesso de 44 dígitos opcional, emissão, total e itens; pedido de origem opcional. Duplicidade recusada (`DOCUMENTO_DUPLICADO`). Reenvio idempotente.
- **Conferir** (ESTOQUE_MOVIMENTAR): informa o que de fato chegou por item (zero se não chegou), lote e validade; lança a entrada no estoque uma única vez. Divergência exige justificativa (`JUSTIFICATIVA_OBRIGATORIA`); total diferente da soma dos itens exige `justificativaTotal`; todos os itens devem constar (`CONFERENCIA_INCOMPLETA`).
- **Gerar obrigação** (FINANCEIRO_GERENCIAR): só de documento conferido; soma das parcelas igual ao total (`PARCELAS_DIVERGEM_DO_DOCUMENTO`); uma obrigação por documento (`OBRIGACAO_JA_GERADA`). Vira conta em A pagar.
- **Devolver ao fornecedor** (COMPRA_GERENCIAR e ESTOQUE_MOVIMENTAR): itens e quantidade até o recebido, motivo; baixa o estoque e lança crédito com o fornecedor; chave de operação idempotente.
- **Leitura:** COMPRA_GERENCIAR, COMPRA_APROVAR, ESTOQUE_MOVIMENTAR ou RELATORIO_CONSULTAR. Crédito do fornecedor com a mesma regra.

## 2. Entrega

Aba **Documentos** em Compras (e crédito do fornecedor na aba Fornecedores):
- Lista com filtros (situação, só com divergência) e total.
- Registrar documento (itens por busca de produto; pedido de origem do fornecedor; total padrão = soma dos itens).
- Detalhe: itens, divergências, vínculo com a obrigação.
- Conferir (quantidade entregue, lote, validade, justificativas; aviso de total diferente).
- Gerar obrigação (parcelas mensais, soma igual ao total).
- Devolver ao fornecedor (itens, motivo) e histórico de devoluções do documento.
- Crédito do fornecedor: saldo e lançamentos.
- Quem só consulta vê sem botões; cada ação respeita sua permissão. O serviço de documentos é opcional na tela (sem ele a aba não aparece).

## 3. Fora do escopo
- Importação de XML da NF-e (origem XML existe no contrato, sem fluxo de tela).
- Uso do crédito do fornecedor para abater pagamento.

## 4. Verificação
lint, typecheck (Web, Desktop, Mobile), testes, build; navegador com API real: registrar documento, conferir com divergência, gerar obrigação (conta aparece em A pagar), devolver, crédito do fornecedor, perfil de consulta.

## 5. Resultado da verificação (API real, pilha isolada)

- Documento 000321 registrado (a API normalizou para 321), total R$ 110,00 contra itens R$ 100,00.
- Conferência: 8 de 10 entregues. A tela bloqueou sem justificativa do total; com as duas justificativas o documento ficou "Conferido" com 2 divergências (entrega difere do documento; total difere da soma dos itens).
- Obrigação em 2 parcelas (R$ 110,00): aparece em A pagar. Observação: a API a classifica como origem "Despesa" porque o documento não veio de pedido.
- Devolução de 2 unidades por avaria (R$ 20,00): item mostra "entregue 8 · devolvido 2", histórico da devolução no documento e crédito de R$ 20,00 na tela do fornecedor.
- Perfil só de consulta: vê a aba Documentos, a lista e o detalhe, sem nenhum botão de ação.

**Não verificado no navegador:** pedido de origem no registro, chave de acesso de 44 dígitos, erros específicos da API (duplicidade, soma das parcelas), parcelas com divergência de centavos; cobertos por testes automatizados com serviço simulado.
