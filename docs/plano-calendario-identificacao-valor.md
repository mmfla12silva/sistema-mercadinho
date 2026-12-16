# Plano: calendário de expediente da loja e identificação por valor (#24)

Branch: `issue/24-calendario-expediente-identificacao-valor`. Fecha as pendências deixadas em `docs/plano-decisoes-padrao-itens-abertos.md`.

| Pendência | Entrega |
|---|---|
| Ramo sem uso `CRITERIO_CUSTO_NAO_DEFINIDO` | Removido da API (dashboard), do contrato TypeScript e do teste. |
| Feriados municipais e outros dias sem expediente | `GET/PUT /configuracao/calendario-expediente`: datas avulsas e dias da semana (1 = segunda a 6 = sábado), somados a domingo e feriados nacionais. Exige `LOJA_CONFIGURAR`, mantém um dia da semana aberto e é auditado. Vale para títulos novos; os emitidos mantêm o vencimento. |
| Identificação obrigatória por valor | `GET/PUT /configuracao/politica-identificacao`: venda com total igual ou acima do valor exige cliente (400 `CLIENTE_OBRIGATORIO_POR_VALOR`). Sem valor gravado, continua opcional fora do fiado (padrão aprovado). Auditado. |

Tela Web: aba **Expediente** (grupo Sistema, permissão `LOJA_CONFIGURAR`) em `apps/web/src/configuracao/Expediente.tsx`: dias da semana, datas avulsas e valor mínimo de identificação; só consulta sem permissão ou sem rede.

Migração: `V31__calendario_expediente_identificacao_valor.sql` (três tabelas novas, sem alterar as existentes).

## Fora do escopo

- Venda em contingência acima do valor: o ramo existe, mas a contingência já é recusada antes quando a política não a permite; sem teste próprio.
- Cosméticos do PDV: sem lista definida.
