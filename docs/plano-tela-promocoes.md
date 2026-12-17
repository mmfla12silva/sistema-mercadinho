# Plano de trabalho: tela de promoções (issue #37)

Contexto: o PR #75 entregou a API de promoções (vigência, prioridade, acúmulo, preço aplicado em venda e devolução) e o PDV já usa as promoções, online e offline. Falta o **cadastro**: hoje só dá para criar, editar e encerrar promoção por chamada direta à API. A issue #37 está fechada; este plano cobre só a tela de gestão que ficou de fora.

## 1. Análise

| Necessidade | API (já existe) | Situação na tela |
|---|---|---|
| Listar por situação | `GET /promocoes?situacao=` (AGENDADA, VIGENTE, ENCERRADA, CANCELADA) | Ausente |
| Criar | `POST /promocoes` (CATALOGO_GERENCIAR): nome 3 a 80, tipo PERCENTUAL (0 a 100, exclusivo) ou PRECO_FIXO, quantidade mínima, prioridade 1 a 999, acúmulo, início e fim, 1 a 200 produtos | Ausente |
| Editar | `PUT /promocoes/{id}`, só antes do início (`PROMOCAO_JA_INICIADA`) | Ausente |
| Encerrar ou cancelar | `POST /promocoes/{id}/encerramento` com motivo de 3 a 200 caracteres; vendas e devoluções já feitas não mudam | Ausente |

Regras mantidas: a API valida permissão, loja, vigência (início não pode ser anterior a agora) e produtos; a tela só orienta, com as mesmas faixas de valor. Sem mudança de contrato nem de API.

## 2. Decisões

- Novo item **Promoções** em Cadastros, visível com CATALOGO_GERENCIAR (a mesma permissão de Produtos e Balança). Só online.
- Lista com filtro de situação. Cada promoção mostra regra, vigência, prioridade, acúmulo e produtos pelo nome (SKU e descrição).
- Editar só aparece para promoção **agendada**; encerrar para **vigente** (encerra agora) e **agendada** (cancela), sempre com motivo.
- Escolha de produtos por busca (nome, SKU ou código) com lista de itens escolhidos, no máximo 200.
- Datas em horário local do navegador, enviadas em UTC; o texto explica que o fim é exclusivo.

## 3. Passos

1. Serviço `ServicoPromocoes` (listar, criar, atualizar, encerrar e buscar produtos) ligado a `clientePromocoes` e `clienteCatalogo` em `App.tsx`.
2. Tela `Promocoes`: lista, formulário de criação e edição, encerramento.
3. Testes automatizados dos fluxos, das validações e dos erros da API.
4. Validação: lint, typecheck (Web, Desktop, Mobile), testes, build e `git diff --check`.
5. Verificação com a pilha isolada no navegador: criar, ver agendada, editar, encerrar, e conferir no PDV que a promoção vigente se aplica.
6. PR com a evidência e o que ficar sem verificar.

## 4. Fora do escopo

- Promoções por cliente, cupom ou combo (a API não oferece).
- Mudar o cálculo do motor de promoções.

## 5. Resultado da verificação (API real, pilha isolada, 16/12/2026)

Pilha `docker compose -p mercadinho-revisao` com dados sintéticos (Arroz 5 kg a R$ 25,00 e Feijão 1 kg a R$ 9,00, turno aberto), já encerrada.

- **Criar:** "Arroz 20% agora" (percentual, início no minuto atual, fim em 24 horas) ficou **Vigente**; "Feijão a 7,99 amanhã" (preço fixo, quantidade mínima 2, prioridade 50, acumulável, começa em 24 horas) ficou **Agendada**. A lista mostra regra, vigência, prioridade, acúmulo e o produto pelo nome.
- **Editar:** a agendada abriu com os dados atuais e o produto já escolhido; o preço mudou de R$ 7,99 para R$ 7,49 e a lista refletiu. A vigente não oferece "Editar".
- **PDV:** com a promoção vigente, 2 unidades de arroz (R$ 50,00) fecharam em R$ 40,00, com a linha "Arroz 20% agora: −R$ 10,00" e "Promoções aplicadas: −R$ 10,00".
- **Encerrar e cancelar:** motivo exigido (a tela recusa em branco). A vigente passou a **Encerrada** e a agendada a **Cancelada**, ambas com o motivo na lista. Depois disso o PDV vendeu o arroz sem desconto (R$ 25,00 por unidade).

Sem verificação no navegador: promoção acumulável combinada com outra, concorrência entre duas promoções do mesmo produto (prioridade), erro de início no passado vindo da API, devolução de item vendido em promoção e a promoção em contingência sem rede. Esses fluxos têm teste de API ou de PDV; a tela só cadastra.

## 6. Verificação dos itens que ficaram sem evidência no navegador

Verificados no navegador com a API real, em pilha isolada e dados sintéticos:

| Item | Resultado |
|---|---|
| Acúmulo entre promoções | Sabão R$ 20,00 com "10% acumulável" + "preço fixo R$ 17,00 acumulável": a tela mostrou R$ 17,00 e as duas regras na linha; 3 unidades fecharam em R$ 51,00 (desconto R$ 9,00 gravado na venda). |
| Concorrência por prioridade | Café R$ 30,00 com "20% prioridade 1" e "50% prioridade 9", ambas não acumuláveis: venceu a de prioridade 1 (R$ 24,00). |
| Devolução de item vendido em promoção | Com as promoções do café e do sabão já encerradas, devolver 1 café e 1 sabão restituiu R$ 41,00 (R$ 24,00 + R$ 17,00), o preço efetivamente pago. |
| Venda em contingência (sem rede) | Com a API parada e a política da loja habilitada para o terminal, a venda foi guardada com o preço promocional, enviada ao reconectar e aceita pela API (desconto promocional gravado, origem CONTINGENCIA). |

Defeito achado na verificação: `carregarPromocoes` não aceitava a resposta 500 de um proxy com a API parada como
falta de rede (o catálogo aceita quando o app já está offline). Sem rede, a lista de promoções salva era descartada e o
PDV deixava de mostrar e enviar o desconto esperado. Corrigido passando `jaOffline` (teste em `promocoes.test.ts`).

Sem evidência no navegador: erro de início no passado vindo da API (a tela valida antes de enviar).

## 7. Verificação complementar dos quatro fluxos (API real, pilha isolada, 16/12/2026)

Pilha isolada (Postgres e API em Docker, dados sintéticos, já encerrada). Arroz 5 kg a R$ 25,00 com duas promoções acumuláveis ("Arroz 10%", prioridade 10, e "Arroz a 22", preço fixo, prioridade 20) e Feijão 1 kg a R$ 10,00 com duas não acumuláveis ("Feijão 20%", prioridade 50, e "Feijão 5%", prioridade 5).

| Fluxo | Resultado no navegador |
|---|---|
| Acúmulo | 2 arroz: R$ 50,00 viraram R$ 44,00, com "Arroz 10% + Arroz a 22: −R$ 6,00" (a segunda incide sobre o valor já reduzido). |
| Prioridade | 2 feijões: venceu a prioridade 5 (5%), não a de maior desconto (20%): R$ 19,00. A venda fechou em R$ 63,00 e a API aceitou o desconto exibido. |
| Devolução | A tela agora mostra, por item, o preço de tabela e a promoção aplicada na venda. Devolver 1 arroz e 1 feijão deu R$ 31,50 (22,00 + 9,50, proporcional ao total já descontado), e não R$ 35,00. |
| Contingência | Com a política da loja já recebida e a API fora do ar, a venda de 2 arroz fechou em R$ 44,00 com as promoções do aparelho, ficou guardada e foi enviada ao voltar a rede: venda 2, desconto promocional R$ 6,00, origem `CONTINGENCIA`, sem conflito. |

Defeitos encontrados e corrigidos nesta verificação:

- **Promoções sumiam ao cair a conexão.** O `App` recarregava a lista a cada mudança de `online`. Com a API fora, o proxy responde 5xx, e isso contava como "erro da API": a lista era zerada e o carrinho voltava ao preço de tabela. Agora, com a conexão perdida, o PDV lê a lista salva no aparelho (`carregarPromocoes` com `jaOffline`), e um erro da API não apaga a lista já carregada.
- **Aviso de conexão em fonte gigante** no quadro do total: a regra do valor total (`.pdv__total strong`) também pegava o aviso. Seletor específico para o aviso.
- **Devolução sem origem promocional:** a tela calculava certo, mas não explicava ao operador por que o valor era menor que o preço de tabela.

## 8. Contingência com cartão ou Pix e conflito de preço (API real, pilha isolada, 16/12/2026)

Mesma pilha isolada, com a política de contingência da loja gravada pela API (terminal CAIXA-01) e recebida pelo aparelho enquanto havia rede.

| Fluxo | Resultado no navegador |
|---|---|
| Cartão sem rede, loja só com dinheiro | O diálogo de pagamento já avisa "Só dinheiro", mas ainda deixava escolher crédito e pedir a referência; só ao concluir recusava ("Sem rede a loja só aceita dinheiro"), sem guardar a venda e mantendo o carrinho. **Melhoria feita:** cartão e Pix ficam desabilitados ("sem rede só dinheiro") e a tecla 2, 3 ou 4 mostra o aviso na hora. |
| Cartão sem rede, loja aceitando cartão e Pix | Política v2: crédito com NSU `NSU-CONT-0001` guardado no aparelho ("contingência nº 1") e enviado ao voltar a rede: venda 1, R$ 10,00, origem `CONTINGENCIA`, pagamento `CARTAO_CREDITO` com a referência gravada; "Tudo sincronizado". |
| Conflito de preço | As duas promoções do arroz foram encerradas na API sem o aparelho saber. Sem rede, o PDV ainda aplicou R$ 22,00 (lista antiga) e guardou a venda. Ao reconectar a API **recusou e não gravou nada** (só a venda 1 existe): a tela mostrou "1 com problema (R$ 22,00)", "Conflito: precisa de decisão — A promoção de ARROZ não é mais a que o PDV aplicou: o desconto promocional agora é 0.00", e o fechamento do turno ficou bloqueado. "Tentar de novo" voltou 409 sem duplicar. "Descartar com motivo" registrou o motivo, a venda passou a "Descartada" e o fechamento foi liberado. |

Observação: a venda guardada leva o desconto esperado de quando foi feita, então "Tentar de novo" só tem sucesso se a promoção voltar a valer; na prática o caminho é descartar com motivo e refazer a venda no caixa com o preço atual, como a própria tela orienta. O texto da API ("Atualize as promoções e confirme de novo") é genérico e vale para a venda online; na contingência o texto "Como tratar" da tela é o que orienta.

Sem verificação no navegador: a API recusando, ao reconectar, uma venda de cartão cuja política mudou para só dinheiro no meio tempo (tem teste de API).
