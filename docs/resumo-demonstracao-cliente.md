# Sistema Mercadinho: demonstração da versão Web/PWA

**Rascunho para envio ao cliente.** Este material apresenta o que já funciona para você avaliar. Ele **não** é uma entrega final nem uma autorização de produção.

## O que você vai ver

A versão Web/PWA (navegador no computador ou no celular), conectada a um sistema de teste com dados fictícios. O percurso que foi executado de ponta a ponta, com o sistema completo no ar (API, banco de dados e tela):

1. Entrar no sistema com um usuário administrador.
2. Cadastrar um produto, com preço e código de barras.
3. Abrir o caixa com um fundo inicial.
4. Vender pelo leitor de código de barras (por exemplo, `2*código` para duas unidades) e receber em dinheiro, com cálculo de troco.
5. Fechar o turno: o operador conta o dinheiro **sem ver o esperado**, informa o valor, e o sistema mostra esperado e diferença ao fechar, **exigindo justificativa quando há diferença**.
6. Consultar o resultado nas telas **Financeiro** e **Painel gerencial**, que mostram os mesmos números (entradas de caixa, vendas, tíquete médio).

Depois disso, também foram percorridos com o sistema real:

7. **Venda a prazo (fiado):** identificar a cliente, escolher prazo de 15 ou 30 dias e concluir. Nada entra no caixa na hora. A cliente com saldo em aberto fica **bloqueada** para novas vendas, na tela e na API. Recebimento parcial mantém o bloqueio, a quitação libera e o estorno reabre o saldo e restabelece o bloqueio.
8. **Devolução:** devolver itens de uma venda com motivo e destino (volta ao estoque ou descarte), com restituição em dinheiro que sai do caixa do turno. Devolver de novo o que já foi devolvido é recusado. Na venda a prazo, a devolução abate primeiro o saldo em aberto.
9. **Contagem de estoque:** registrar a quantidade contada. O sistema calcula a divergência e a deixa **aguardando aprovação**. Depois de aprovada, o saldo passa a ser o contado.
10. **Caixa e Painel:** o dinheiro esperado do turno, o Painel e o Financeiro seguem os mesmos números depois de venda, fiado, recebimento e devolução. As conferências automáticas entre as fontes fecham com diferença zero.

As demais telas (contingência do caixa, cadastro de produtos, gestão de usuários e perfis, aparência) foram revisadas visualmente, mas não operadas de ponta a ponta.

## Como usar no celular

O PDV, o cabeçalho e o menu inferior foram ajustados para telas de 360 a 375 px (celulares comuns). O menu inferior rola para os lados quando há mais áreas do que cabem na tela.

## O que ainda NÃO foi validado

| Item | Situação |
|---|---|
| Aplicativo Mobile (estoque) | Não avaliado nesta demonstração |
| Aplicativo Desktop com periféricos (leitor, impressora, balança, gaveta) | Não testado com os equipamentos reais da loja |
| Maquininha de cartão e Pix | Não integrado; no teste só dinheiro foi exercitado |
| Emissão fiscal | Depende da homologação do cenário fiscal da loja |
| Telas de cadastro de cliente, contas a receber (baixa e estorno) e aprovação de ajuste de estoque | A regra foi validada pela API, mas **ainda não há tela** na versão Web para essas ações |
| Compras, entrada de mercadoria e contas a pagar | Não percorridos; também sem tela na Web |
| Devolução de venda a prazo com valor acima do saldo em aberto | Passa a restituir o excedente ao cliente (decisão padrão aprovada); falta repetir no navegador com a loja |
| Venda sem rede (contingência do caixa) | Não repetida com queda real; só a contagem de estoque foi validada sem rede (veja a observação abaixo) |
| Piloto assistido na loja | Ainda não realizado |
| Margem e lucro | Passam a usar o custo médio (decisão padrão aprovada); ficam "indisponíveis" só quando há produto vendido sem custo conhecido |

### Observação sobre o uso sem rede

Numa queda real da API, o sistema passou para "Sem conexão (modo offline)" na hora, buscou o produto no catálogo salvo no aparelho e guardou a contagem numa fila local, com aviso de pendência na barra e no menu. Ao voltar a API, a contagem foi enviada sozinha, uma única vez, e o sistema calculou a divergência para aprovação. A volta ao normal levou até cerca de 20 segundos depois do retorno da API.

Este teste de queda foi feito só na contagem de estoque. A venda sem rede (contingência do caixa) e o fechamento de turno com pendências não foram repetidos neste teste.

## Decisões da loja (todas com a recomendação padrão aprovada)

### Decisões já aprovadas (recomendação padrão)

| Tema | Regra aprovada |
|---|---|
| Vencimento do fiado | Dias corridos a partir da data da venda, prazo de 15 ou 30 dias |
| Dias sem expediente | Domingos e feriados nacionais; o vencimento que cai neles passa para o próximo dia com expediente |
| Excedente na devolução de fiado | Restituir ao cliente pelos meios em que ele pagou |
| Identificação do cliente fora do fiado | Opcional; obrigatória só no fiado. Venda avulsa é permitida |
| Critério de custo | Custo médio ponderado |
| Sessão ao recarregar a página (F5) | Mantém a sessão na aba; fechar a aba encerra |
| Contagem do dinheiro no fechamento | Às cegas: campo vazio e valor esperado oculto até fechar |
| Limite de sangria | R$ 200,00 sem autorização (a loja ajusta) |
| Saldo negativo de estoque | Permitido; a divergência vai para contagem e ajuste |
| Aprovação do próprio pedido de ajuste | Quem pediu não aprova; só quem tem alçada superior |

A loja pode pedir mudança depois; ela vale para vendas futuras e preserva títulos e fechamentos já emitidos.

## Como dar retorno

Anote, durante o uso, o que foi difícil de entender, o que faltou e o que não combina com a rotina da loja. Prints e a descrição do que você estava tentando fazer ajudam bastante.

---

*Dados de teste são fictícios. Nenhum dado real da loja foi usado nesta demonstração.*
