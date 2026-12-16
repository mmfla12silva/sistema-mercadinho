# Plano: conferência de compras e obrigações com documento de compra (issue #125)

Branch: `issue/125-conferencia-compras-obrigacoes`.

## Problema

A conferência `COMPRAS_OBRIGACOES` compara o valor das entregas recebidas (`recebimento_item`) com as obrigações de origem `COMPRA`.
O documento de compra **sem pedido** gerava a obrigação como `DESPESA` (`ContaPagarService.gerarDespesa`). Efeitos:

1. A conferência não fechava: a entrega conferida pelo documento entrava em "compras recebidas", e a obrigação ficava de fora.
2. A obrigação de uma compra de mercadoria entrava nas **despesas** do resultado e na pendência "classifique as categorias de despesa",
   o que duplica o custo (a mercadoria já vai ao custo pela venda) se a loja a classificar como despesa.
3. A tela A pagar mostrava "Despesa" para uma compra e o filtro "Compra" não a achava.

Mesmo com a origem certa, comparar entrega com obrigação por valor não fecha para o documento: o total do documento pode ter frete, a entrega
pode ser menor que o documento e a devolução ao fornecedor muda o saldo. Essas diferenças já são conferidas e justificadas no próprio
documento (divergência de entrega e de total, com justificativa obrigatória).

## Decisão adotada (recomendação padrão; a loja pode pedir mudança)

| Ponto | Padrão |
|---|---|
| Origem da obrigação de documento sem pedido | `COMPRA` (com ou sem pedido, compra é compra). Fica fora das despesas. |
| Conferência de pedidos | `COMPRAS_OBRIGACOES` passa a comparar só entregas e obrigações **fora de documentos**. |
| Conferência de documentos | Nova `DOCUMENTOS_OBRIGACOES`: total dos documentos conferidos no período contra as obrigações geradas por eles. A diferença aponta documento conferido **sem obrigação gerada**. Frete, entrega menor e devolução continuam justificados no documento. |

## Mudanças

- Migração `V32`: a regra de `conta_pagar` deixa de exigir pedido para `COMPRA`; continua valendo que pedido só existe em `COMPRA`.
  A regra só afrouxa a anterior (marca `retorno-compativel`). **Não reescreve obrigações já gravadas** (a tabela é imutável por gatilho de auditoria).
- `ContaPagarService.gerarDeDocumento`: obrigação `COMPRA` sem pedido. `DocumentoCompraService.gerarObrigacao` usa esse método quando o documento não tem pedido.
- `ApuracaoFinanceiraService`: as duas conferências acima; despesas e conferência de pedidos ignoram as obrigações ligadas a documento por
  `documento_compra.conta_pagar_id`, o que também cobre as obrigações antigas gravadas como `DESPESA`.

## Fora do escopo / observações

- Obrigações de documento já gravadas como `DESPESA` continuam com essa origem na lista de A pagar (sem reescrita). O piloto ainda não começou;
  só bases de teste têm esse dado.
- Numeração da migração: a branch `issue/24-calendario-expediente-identificacao-valor` (não publicada) usa `V31`. Esta usa `V32`. Se a `V32`
  for aplicada antes da `V31`, o Flyway recusa a `V31` em bases já atualizadas: publicar a `V31` primeiro, ou renumerar.

## Verificação planejada

- Integração: documento sem pedido gera obrigação `COMPRA`; filtro "Compra" a lista; despesas do período não a incluem; as duas conferências fecham
  (documento com frete e entrega menor, e pedido com entrega) e `DOCUMENTOS_OBRIGACOES` acusa documento conferido sem obrigação.
- Suíte completa da API (Testcontainers) e migração com dados existentes.
- Navegador com a API real em pilha isolada: Painel sem aviso de conferência nos dois caminhos.
