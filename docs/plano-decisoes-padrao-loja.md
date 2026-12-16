# Plano: decisões da loja com a recomendação padrão aprovada (#24, #33, #34, #35)

Branch: `issue/24-decisoes-padrao-loja` (a partir da `main` atualizada). A loja aprovou a **recomendação padrão** para as quatro decisões que
estavam pendentes. Este plano registra o que cada decisão passa a ser e o que muda no sistema. A loja pode alterar depois; mudanças valem
para vendas futuras e preservam títulos e fechamentos já emitidos.

## Decisões registradas

| Decisão | Recomendação padrão aprovada | Situação no sistema antes | Mudança |
|---|---|---|---|
| Referência de vencimento do fiado | **Dias corridos a partir da data da venda** (prazo de 15 ou 30 dias, padrão da loja 15). | Já contava da data da venda, sem tratar dia sem expediente. | Sem alteração na contagem. |
| Dias sem expediente | **Domingos e feriados nacionais** (Confraternização, Sexta-feira Santa, Tiradentes, Trabalho, Independência, Nossa Senhora Aparecida, Finados, Proclamação da República, Consciência Negra e Natal). Vencimento que cai neles **passa para o próximo dia com expediente**. | Não tratado: o vencimento podia cair em domingo ou feriado. | Novo cálculo do vencimento na geração do título. O prazo aplicado (15 ou 30) continua gravado no título; o vencimento já gravado nunca é recalculado. |
| Excedente na devolução de fiado | **Restituir ao cliente** pelos meios em que ele pagou (R$ 20 no exemplo de R$ 80 devolvidos de dívida de R$ 100 com R$ 40 pagos). | Sem política gravada, a API recusava a devolução que gerava excedente. | `RESTITUIR` passa a ser o valor padrão quando a loja não gravou outro. A tela deixa de bloquear. |
| Quando identificar o cliente fora do fiado | **Identificação opcional**: obrigatória só no fiado. Venda avulsa é permitida sem identificação. O bloqueio por saldo vale para o cliente identificado; o PDV continua oferecendo a identificação. Sem conexão, vale a regra existente: a venda identificada ou fiada não é concluída. | Já era assim. | Nenhuma alteração de código; regra registrada e coberta por teste que mostra venda avulsa concluindo. |
| Critério de custo | **Custo médio ponderado** (`CUSTO_MEDIO`). | Sem critério gravado, custo, lucro e resultado ficavam "indisponíveis". | `CUSTO_MEDIO` passa a ser o padrão quando a loja não gravou outro; margem e lucro aparecem. Fechamentos já feitos guardam o critério que usaram. |

## Fora do escopo

- Cadastro de feriados municipais ou dias de folga específicos da loja, e escolha de outros dias da semana sem expediente (hoje só domingo).
- Identificação obrigatória acima de valor ou sempre. A configuração exigiria uma nova política; fica para quando a loja pedir.
- Recalcular títulos de fiado já emitidos.

## Entrega

1. API: calendário de expediente e vencimento ajustado; padrões `RESTITUIR` e `CUSTO_MEDIO`.
2. Testes de integração atualizados e novos (vencimento em domingo e feriado, excedente sem política gravada, margem sem critério gravado, venda avulsa).
3. Web: ajustar mensagens e testes que supunham a política não aprovada; texto do PDV sobre o vencimento.
4. Documentos: resumo da demonstração, aceite de produção e homologação do piloto refletem as decisões.
5. Verificação no navegador com a API real (pilha isolada).

## Resultado da verificação

- API real em pilha isolada, **sem gravar nenhuma política**: venda fiada de R$ 100 (4 unidades), R$ 40 recebidos, devolução de 3 unidades (R$ 75) pela tela. A tela mostrou abatimento de R$ 60 e restituição de R$ 15 em dinheiro, e a devolução foi registrada sem bloqueio.
- Tela Financeiro: custo R$ 10,00, lucro bruto R$ 15,00 e resultado R$ 15,00, com o critério padrão (custo médio).
- Vencimento: título de 15 dias gerado em 16/12 venceu em 31/12 (quinta-feira, sem ajuste). O deslocamento de domingo e feriado é coberto por teste unitário (`CalendarioExpedienteTest`), pois não foi possível alterar a data do sistema no navegador.
- Não verificado no navegador: vencimento deslocado por domingo ou feriado; venda avulsa (coberta pelo teste de integração existente).
