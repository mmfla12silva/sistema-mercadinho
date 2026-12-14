# Teste moderado de PDV e estoque (UX-01, issue #3)

Roteiro e registro do teste moderado que fecha o critério de aceite da #3: *"Operador conclui uma venda e estoquista
registra uma divergência em teste moderado. Ajustes ficam registrados."*

O teste exige **pessoas da loja** (um operador de caixa e um estoquista) e um moderador. Isso não é executável pelo
desenvolvimento. Esta página traz o que foi preparado e deixa os campos de registro **em branco (pendente)**. Nada
aqui é aceite: aceite é a data, o nome e o resultado escritos por quem moderou.

## 1. Estado da dependência e do protótipo

| Item | Situação (conferido em 2026-12-14) |
|---|---|
| #1 DISC-01 (mapear a operação do piloto) | Issue aberta, sem entrega. O roteiro usa os fluxos do README e da especificação; ajuste as tarefas se o mapeamento da loja divergir |
| Venda por teclado | Já existe como tela navegável: `apps/web` (aba PDV) e `apps/desktop`. Atalhos: Enter, `3*código`, F4, F2, F8, F9, Esc |
| Contagem por câmera | Já existe: `apps/mobile` (aba Contagem, botão "Ler código com a câmera"). No Web, a contagem é por digitação ou leitor, sem câmera |
| Estados de erro e conectividade | Já existem nas duas telas (ver seção 2) |

Como as telas já estão implementadas, o teste roda **sobre o produto real em homologação**, e não sobre um desenho
estático. Use dados sintéticos e uma loja de teste; nunca a loja em produção.

## 2. Estados que o teste deve exercitar

| Estado | Como provocar | O que o participante deve ver |
|---|---|---|
| Sem conexão no PDV | Desligar a rede do aparelho | Aviso `⚠ Sem conexão`; carrinho preservado; venda avulsa segue em contingência quando permitida (#30) |
| Código desconhecido | Ler um código inexistente | Mensagem de erro; o carrinho não muda |
| Turno fechado | Tentar vender sem abrir o caixa | `⚠ Nenhum turno aberto` |
| Cliente com fiado em aberto | Selecionar cliente com saldo | `✖ Fiado em aberto` e venda bloqueada |
| Comprovante não impresso | Desconectar a impressora (Desktop) | Venda registrada e opção de reimprimir com F9, sem cobrar de novo |
| Contagem offline | Contar com a rede desligada | Operação na fila, rótulo de pendente; envio ao reconectar |
| Câmera sem permissão | Negar a permissão de câmera (Mobile) | Texto "A câmera é necessária…" com os botões Permitir câmera e Digitar o código |
| Conflito ou rejeição na sincronização | Contagem de produto alterado por outra pessoa | `⚠ Conflito` ou `✖ Rejeitada`, com "Tentar de novo" e "Descartar" |
| Perfil sem permissão | Entrar com perfil sem contagem | Mensagem pedindo acesso a um gerente |

Os estados usam texto e ícone, não só cor. Confirme na sessão se o participante percebeu o estado sem apoio do moderador.

## 3. Preparação

1. Ambiente de homologação com dados sintéticos (`ops/smoke-piloto.ps1` cria produtos com prefixo `SMK`).
2. Dois usuários de teste: operador de caixa e estoquista, cada um com seu perfil.
3. Produtos com código de barras impresso ou exibido em tela, um deles com saldo conhecido (anote o saldo).
4. Turno **fechado** no início; quem abre é o estoquista ou gerente, para a tarefa A1.
5. Aparelhos: um computador com leitor (ou teclado), um celular Android com a app Mobile e câmera.
6. Gravação de tela ou anotação do moderador. Pedir consentimento; não gravar rosto nem dados reais.

## 4. Tarefas

Peça ao participante que pense em voz alta. O moderador não ajuda antes de 60 segundos de impasse; registre cada ajuda dada.

### Operador de caixa (venda por teclado)

| # | Tarefa | Sucesso |
|---|---|---|
| V1 | Adicionar 3 itens lendo o código | Carrinho com 3 itens e total correto |
| V2 | Alterar a quantidade de um item (`3*código` ou F4) | Quantidade e total atualizados |
| V3 | Remover um item e conferir o total | Item removido; total corrigido |
| V4 | Tentar um código desconhecido | Percebe o erro sem perder o carrinho |
| V5 | Abrir o pagamento (F2), pagar em dinheiro e concluir | Venda concluída com número e troco |
| V6 | Repetir uma venda curta com a rede desligada | Entende que a venda só vale depois de enviada |

### Estoquista (contagem e divergência)

| # | Tarefa | Sucesso |
|---|---|---|
| E1 | Localizar o produto lendo o código com a câmera | Produto identificado |
| E2 | Informar quantidade contada diferente do saldo e registrar motivo | Divergência registrada |
| E3 | Conferir que o ajuste aparece na fila e no resumo | Reconhece o estado pendente ou enviado |
| E4 | Repetir uma contagem sem rede e depois reconectar | Operação enviada sem duplicar |
| E5 | Moderador aprova o ajuste com perfil autorizado (pela API; não há tela de aprovação nos clientes) | Saldo final coerente com a contagem |

## 5. Critério de sucesso e registro dos ajustes

O critério da issue fica atendido quando, no mesmo teste moderado:

- o operador conclui V5 e
- o estoquista registra a divergência em E2 e
- o ajuste fica **registrado** no sistema (auditoria e ajuste de estoque consultáveis, com operador, loja, motivo e referência) e
- as dificuldades observadas ficam anotadas abaixo, com a decisão de ajuste de tela.

Como conferir o registro depois da sessão:

- Venda: relatórios (REL-01) ou consulta da venda pelo número, na API.
- Ajuste: `ajustes` e `ajuste` da API de estoque (contrato `clienteEstoque`) e movimentos do produto; o saldo final deve refletir a aprovação.
- Auditoria: consulta de auditoria da API, por loja, com o operador do teste.
- Web e Mobile mostram só a fila de contagens do aparelho; o registro central se confere pela API.

## 6. Registro da sessão (preencher)

| Campo | Valor |
|---|---|
| Data e local | _pendente_ |
| Moderador | _pendente_ |
| Operador de caixa (nome ou perfil) | _pendente_ |
| Estoquista (nome ou perfil) | _pendente_ |
| Aparelhos e versão testada | _pendente_ |
| Evidência (gravação ou prints, sem dados reais) | _pendente_ |

| Tarefa | Concluiu? (S/N) | Tempo | Ajuda dada | Erros e observações |
|---|---|---|---|---|
| V1 a V6 | _pendente_ | _pendente_ | _pendente_ | _pendente_ |
| E1 a E5 | _pendente_ | _pendente_ | _pendente_ | _pendente_ |

### Ajustes decididos depois do teste

| # | Problema observado | Gravidade (bloqueia / atrapalha / sugestão) | Decisão | Onde corrigir |
|---|---|---|---|---|
| _pendente_ | _pendente_ | _pendente_ | _pendente_ | _pendente_ |

## 7. Pendências conhecidas

- Sessão com a loja não realizada: depende de operador, estoquista e aparelhos reais.
- Dependência #1 sem entrega: confirmar com o mapeamento se os papéis e fluxos acima refletem a operação.
- Não há tela de aprovação de ajuste nem de auditoria nos clientes. Se a loja quiser telas, é decisão nova.
- Câmera só existe no Mobile. Se a loja quiser contar por câmera no Web ou PWA, é decisão nova, fora desta página.
- Os critérios de mobile-first (smartphone, tablet e desktop, sem rolagem horizontal) têm registro próprio em
  [identidade-visual.md](identidade-visual.md) e devem ser demonstrados na mesma sessão.
