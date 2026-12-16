# Plano: padrão recomendado para os itens em aberto

Branch: `issue/decisoes-padrao-itens-abertos`. Continuação de `docs/plano-decisoes-padrao-loja.md`: cada item que dependia de resposta da loja
passa a seguir a **recomendação padrão**. A loja pode pedir mudança depois; ela vale para o futuro e preserva o que já foi registrado.

| Item | Padrão recomendado | Situação antes | Mudança |
|---|---|---|---|
| Limite de sangria | **R$ 200,00** sem autorização; acima disso exige autorização. A loja ajusta o valor em configuração. | Já era o valor inicial (`limite-sangria-sem-autorizacao`), mas constava como pendente. | Só registro. |
| Saldo negativo | **Permitido** (a venda não é travada por falta de saldo no sistema; a divergência vai para contagem e ajuste). | Já era o padrão (`permitir-saldo-negativo=true`). | Só registro. |
| Aprovação do próprio pedido de ajuste | **Quem pediu não aprova.** Exceção: quem tem alçada superior (dono) pode, e a aprovação fica auditada como autoaprovação. | Qualquer aprovador podia aprovar o próprio pedido. | API recusa com 403 `APROVACAO_PROPRIA_PROIBIDA`; tela Ajustes desabilita o botão e explica. |
| Sessão ao recarregar a página (F5) | **Mantém a sessão na aba**: F5 não pede nova entrada. Fechar a aba encerra a sessão. A API revalida o token a cada reabertura; expirado ou revogado volta à entrada. | O token só vivia em memória: F5 deslogava. | Cofre de sessão da Web guarda o instantâneo em `sessionStorage` (no Desktop continua o cofre cifrado). |
| Valor contado no fechamento | **Contagem às cegas**: o campo vem vazio e o dinheiro esperado fica oculto até o fechamento; depois mostra esperado, contado e diferença. | Campo pré-preenchido com o esperado. | Tela de fechamento de turno. A API já exige justificativa quando há diferença. |
| Pendência `CRITERIO_CUSTO_NAO_DEFINIDO` | Remover: com o custo médio como padrão ela não acontece mais. | Ramo sem uso. | Limpeza na API. |

## Fora do escopo

- **Script gerador do PDF do guia:** não existe no repositório, e o conteúdo está em Markdown. Não foi recriado nesta entrega.
- **Cosméticos do PDV:** não há lista definida; ficam para quando a loja apontar os itens.
- Autoaprovação configurável por loja (hoje a regra é fixa).

## Verificação planejada

Testes de integração (autoaprovação recusada, permitida com alçada superior e auditada), testes Web (sessão restaurada no F5, expirada
limpa, fechamento às cegas, botão de aprovar), suíte completa e verificação no navegador com a API real em pilha isolada.

## Resultado da verificação

- Navegador com a API real (pilha isolada):
  - Login, F5 e a sessão continuou (guardada só na aba; nada no `localStorage`). "Sair" apagou a sessão.
  - Tela Ajustes: o pedido feito pelo próprio usuário mostrou "Você pediu este ajuste: outra pessoa precisa aprová-lo" com Aprovar desabilitado; o pedido de outra pessoa foi aprovado.
  - Fechamento de turno: campo vazio e esperado oculto; contado R$ 95,00 contra R$ 100,00 exigiu justificativa; depois do fechamento a tela mostrou esperado, contado e diferença (-R$ 5,00).
- A recusa da API à autoaprovação (403) e a autoaprovação auditada com alçada superior têm teste de integração.
- Limite de sangria e saldo negativo: sem mudança de comportamento (já eram esses os padrões).
- Não verificado no navegador: F5 com token expirado ou revogado (teste automatizado) e sessão no Desktop (continua no cofre cifrado, sem alteração).
