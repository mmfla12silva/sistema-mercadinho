# Plano de trabalho: complemento da tela A receber (issue #33)

Contexto: o PR #114 entregou a tela A receber (lista, faixas de atraso, recebimento, estorno e comprovante). Ficaram de fora três fluxos que a API já oferece e uma lacuna de verificação. Este plano cobre os quatro pontos.

## 1. Análise

| Ponto | API | Situação na tela | Decisão |
|---|---|---|---|
| Gerar título de cartão ou Pix | `POST /financeiro/contas-receber/pagamentos` (FINANCEIRO_GERENCIAR). Um pagamento gera um título; soma do bruto das parcelas igual ao pagamento; débito e Pix em 1 parcela; crédito de 1 a 12; reenvio idempotente por chave; `liquidado` cria o título já quitado. | Sem tela. | Janela "Novo título de cartão ou Pix". O pagamento é localizado pela referência (NSU, autorização ou txid) da venda. |
| Divergência de liquidação | `POST .../parcelas/{id}/divergencias` e `.../divergencias/{id}/resolucao` (FINANCEIRO_GERENCIAR). Não altera saldo; fica aberta até resolvida com texto. | O detalhe do título não lista divergências. | Listar no detalhe, registrar por parcela (valor recebido e motivo) e resolver com a decisão tomada. |
| Baixa por conciliação | `receber` aceita `conciliacaoTransacaoId`: só transação de venda CONCILIADA, da mesma venda, com líquido ainda sem destino. | O formulário de recebimento não oferece. | Em Pix e cartão, lista opcional das transações conciliadas da venda; ao escolher, preenche referência e valor. Sem permissão de consulta à conciliação, o campo não aparece. |
| Verificação no navegador | Já existe. | Pix, quitação integral e perfil só de consulta só tinham teste automatizado. | Verificado com a API real (ver a seção 4). |

Regras mantidas: a API valida permissão, loja, saldo e duplicidade; a tela só orienta. Chaves de operação por tentativa, reaproveitadas no reenvio. Não há mudança de contrato de API, só uso de rotas existentes.

## 2. Passos

1. Serviço: ampliar `ServicoContasReceber` com `vendasPorReferencia`, `gerarDePagamento`, `registrarDivergencia`, `resolverDivergencia` e `transacoesConciliadas` (`transacoesConciliadas` é opcional: só existe com permissão de consulta à conciliação).
2. Tela: janela de novo título, bloco de divergências no detalhe, seletor de transação conciliada no recebimento.
3. Permissões: `gerenciar` (FINANCEIRO_GERENCIAR) separado de `receber` e `estornar`.
4. Testes automatizados para cada fluxo e para as validações no cliente.
5. Validação: lint, typecheck (Web, Desktop, Mobile), testes, build, `git diff --check`.
6. Verificação com a pilha isolada: venda com Pix, título de Pix, recebimento em Pix, quitação integral com liberação do cliente, divergência registrada e resolvida, perfil só de consulta.
7. PR empilhado sobre o #114, com a evidência e o que ficar sem verificar.

## 3. Fora do escopo

- Importar extrato e resolver pendências da conciliação (outra tela, FIN-02).
- Decisões da loja ainda abertas: referência de vencimento do fiado e política do excedente na devolução.

## 4. Resultado da verificação (API real, pilha isolada)

- Título de Pix gerado pela referência da venda (taxa de R$ 0,30, líquido R$ 29,70).
- Extrato importado e conciliado; recebimento em Pix vinculado à transação preencheu referência e valor e quitou o título.
- Divergência registrada na parcela do fiado (saldo inalterado) e resolvida com a decisão.
- Quitação integral do fiado em dinheiro; a cliente voltou a poder comprar a prazo.
- Perfil só com FINANCEIRO_CONSULTAR: lista e detalhe visíveis, sem botões de recebimento, divergência ou novo título. O nome do cliente aparece como "Cliente" (o cadastro exige outra permissão; a API responde 403 nessa consulta).
- Pendente na época: título de cartão de crédito parcelado e baixa por conciliação com valor menor que o líquido. Fechado na seção 5.

## 5. Verificação complementar (API real, pilha isolada, 16/12/2026)

Pilha `docker compose -p mercadinho-revisao` com dados sintéticos, já encerrada. Duas vendas no crédito (R$ 100,00 e R$ 20,00).

- **Cartão de crédito parcelado.** Título gerado pela referência da venda de R$ 100,00, em 3 parcelas, taxa total R$ 3,01, primeiro vencimento em 15/01/2027. O quadro mostrou "A receber R$ 96,99 · 3 parcela(s)" e o detalhe, três parcelas de R$ 32,33 vencendo em 15/01, 15/02 e 15/03/2027, líquido R$ 96,99 e saldo igual, com "Receber" e "Divergência" por parcela.
- **Baixa por conciliação menor que o líquido.** Título de R$ 20,00 com taxa de R$ 0,01 (líquido R$ 19,99). Extrato importado pela tela de Conciliação (1 linha, 1 conciliada, líquido R$ 19,20). No recebimento em cartão de crédito, o seletor "Transação conciliada" listou "NSU-CN · líquido R$ 19,20"; ao escolhê-la a tela preencheu valor R$ 19,20 e referência NSU-CN. Resultado: "Recebimento 1 · R$ 19,20 · Cartão de crédito (NSU-CN)", título "Parcialmente recebida" com saldo R$ 0,79.
- **Defeito encontrado e corrigido.** A janela "Novo título" respondia "Taxa inválida" para taxa 0 (`0` ou `0,00`), embora a API aceite título sem taxa. A tela agora aceita zero; vazio, texto e negativo continuam recusados. Teste novo em `ContasReceber.test.tsx`.
- **Não verificado no navegador:** tentativa de receber além do líquido da transação (`VALOR_ACIMA_DA_TRANSACAO`, coberta por `ContaReceberIntegracaoTest`) e a homologação com a loja (baixa em outro turno ou terminal real, Pix no meio correto).
