# Plano: refazer o PDF do guia do cliente

Branch: `docs/guia-cliente-pdf`. O guia anterior (`docs/plano-trabalho-guia-cliente.pdf`, de 12 páginas) foi escrito antes das telas de Clientes,
A receber, Conciliação, Ajustes, Compras, A pagar e documentos de compra, e antes dos padrões aprovados para os itens em aberto
(`docs/plano-decisoes-padrao-loja.md` e `docs/plano-decisoes-padrao-itens-abertos.md`). O script que o gerava não estava no repositório.

## O que muda

| Parte | Mudança |
|---|---|
| Capa | Lista do que mudou desde a versão anterior. |
| 1 · Situação e plano | Tabela do que foi verificado inclui as telas novas; fase 3 (telas da Web) concluída; fase 2 com os padrões aprovados. |
| 2 · Guia de uso | Seções novas: Clientes, Receber o fiado, Ajustes (aprovação), Compras, Contas a pagar, Conciliação. Atualizadas: sessão no F5, fechamento às cegas, vencimento do fiado, excedente da devolução, Financeiro e Painel com custo médio. |
| 3 · Decisões | Troca "o que precisamos que a loja decida" por "padrão adotado" (9 itens) e "o que ainda depende da loja". |

## Como é gerado

- `docs/guia-cliente/gerar_guia.py` (ReportLab) monta o PDF; roda com `python docs/guia-cliente/gerar_guia.py` na raiz do repositório.
- `docs/guia-cliente/figuras/` guarda as 37 capturas (JPEG) do sistema de teste, tiradas com a API real e dados fictícios em pilha isolada
  (`docker compose -p mercadinho-revisao`), já encerrada. Para atualizar uma tela, troque o arquivo da figura e gere de novo.
- Sem alteração de código da aplicação.

## Verificação

- PDF gerado sem erro (18 páginas, 37 figuras); páginas conferidas renderizadas (texto, setas, tabelas e figuras legíveis).
- Valores citados conferidos com a captura: fechamento de turno com esperado R$ 228,00 = fundo 100,00 + vendas em dinheiro 77,00 + recebimentos 60,00
  − devolução 9,00; contado R$ 225,00, diferença −R$ 3,00.
- Os textos de Compras, A pagar e Conciliação seguem o que as telas mostram (rótulos e mensagens); a validação com dados da loja continua nas fases 4 a 6.

## Ponto levantado na demonstração (fora do escopo deste PR)

Com dados de demonstração, o Painel apontou diferença na conferência `COMPRAS_OBRIGACOES` ("compras recebidas contra as obrigações a pagar geradas")
quando a obrigação nasceu de um documento de compra: a conferência soma `recebimento_item` e as obrigações com `origem = 'COMPRA'`, e a conta
gerada pelo documento apareceu na lista como "Despesa". O guia registra o ponto como pendente de análise; a correção ficaria em issue própria.
