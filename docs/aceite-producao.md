# Aceite de cenários críticos e entrada em produção (QA-02, #32)

Consolida o aceite do piloto sobre o [plano de homologação (QA-01)](homologacao-piloto.md). O que a API garante é
comprovado por testes automatizados. O que depende de **pessoas, equipamento ou decisão da loja** não é executável por
código: fica aqui com campos de registro **em branco (pendente)**. Nada nesta página é aceite: aceite é a data, o nome e
o resultado escritos por quem executou. **Enquanto houver linha pendente impeditiva, a entrada em produção não está autorizada.**

## 1. Estado das dependências (conferido em 2026-12-13)

| Card | Entrega | Situação |
|---|---|---|
| #20 QA-01 | Plano de homologação e piloto assistido | Documento e roteiro integrados; execução no piloto pendente |
| #24 CFG-01 | Configuração da loja | Aberto; vencimento e dias sem expediente seguem a recomendação padrão aprovada (`docs/plano-decisoes-padrao-loja.md`), a homologar na loja |
| #25 COM-01, #26 EST-03, #28 FIN-01 | Compras, validade e perdas, contas a pagar | Entregues e fechados |
| #27 CAT-02 | Pesáveis e embalagens | PR integrado, card aberto |
| #30 PDV-04 | Contingência do caixa offline | Integrado na `main` (PR #68); homologação na loja pendente |
| #31 OPS-02 | Implantação, atualização e retorno | Integrado na `main` (PR #69); ensaio em homologação pendente |
| #29 FIN-02 | Conciliação de cartão e Pix | Integrado na `main` (PR #67); validação com extrato real pendente |
| #33 FIN-03 | Contas a receber e agenda de liquidação (cartão, Pix e fiado) | API entregue (`ContaReceberIntegracaoTest`); homologação na loja, decisão de vencimento (#24) e política de devolução de fiado pendentes; PDV a prazo depende de #34 |
| #34 CLI-01 | Cadastro de clientes e venda a prazo no PDV | API e PDV Web/Desktop entregues (`ClienteFiadoIntegracaoTest`, `Pdv.cliente.test.tsx`); homologação na loja, decisão de identificação e política de devolução de fiado pendentes |
| #38 SEC-01 | Privacidade e segurança operacional | API, clientes (Web/PWA/Mobile) e ensaio entregues (`PrivacidadeIntegracaoTest`, `IsolamentoPorLojaIntegracaoTest`, `privacidade.test.ts`); demonstração em homologação e validação jurídica dos prazos pendentes ([docs/privacidade-seguranca.md](privacidade-seguranca.md)) |
| #35, #36, #37 | Fechamento financeiro, documentos de compra, promoções | **Não entregues** |
| #39 | Migração de saldos de abertura (MIG-02) | API entregue; ensaio com os dados reais da loja pendente |

Consequência: os cenários de migração de saldos e privacidade e o fiado de ponta a ponta no PDV (seções 3 e 4) **não podem
ser testados ainda** e ficam como bloqueio de entrada, não como "não se aplica". Cartão parcelado e as regras do fiado
na API (#33) e a venda a prazo no PDV com cadastro de clientes (#34) têm teste automatizado, sem homologação na loja. Cada cenário só muda
de situação quando o card correspondente for integrado e o teste correspondente existir.

## 2. Cenário automatizado: do pedido de compra ao fechamento

Teste `PilotoPontaAPontaIntegracaoTest` (API, PostgreSQL isolado com as migrações reais):

```powershell
cd apps/api
./mvnw -B -Dtest=PilotoPontaAPontaIntegracaoTest test
```

| Etapa | O que o teste demonstra |
|---|---|
| Pedido | Estoquista cria o pedido e não o aprova; gerente aprova |
| Recebimento parcial | Entrega de 60 de 100, reenviada com a mesma chave: um só movimento; pendente continua 40 |
| Contas a pagar | Obrigação nasce uma vez (reenvio `200`, outra chave `409`); pagamento parcial e estorno devolvem o saldo; sem baixa a situação volta a `ABERTA` |
| Concorrência | 6 reenvios simultâneos da mesma venda geram 1 venda; 8 vendas diferentes simultâneas baixam o estoque 8 vezes, sem perda |
| Estorno | Devolução parcial restitui o dinheiro no turno de quem devolve, volta ao saldo e o reenvio não duplica |
| Fechamento | Esperado = fundo + dinheiro das vendas; diferença zero; reenvio idempotente; venda em turno fechado recusada (`TURNO_FECHADO`) |
| Invariantes | Saldo do estoque = soma dos movimentos; outra loja não acessa pedido nem venda; devolução auditada |
| Acesso | Operador de caixa sem acesso a financeiro, compras e auditoria; acesso revogado derruba a sessão na hora |

Cobertura que já existia e continua valendo: `AcessoIntegracaoTest`, `CompraIntegracaoTest`, `ContaPagarIntegracaoTest`,
`VendaIntegracaoTest`, `DevolucaoIntegracaoTest`, `CaixaIntegracaoTest`, `FiscalIntegracaoTest` e o roteiro
`ops/smoke-piloto.ps1`.

## 3. Cenários que a loja precisa executar

Preencha só depois de executar. "Bloqueio" indica o card que precisa existir antes.

| # | Cenário | Evidência automática | Execução humana | Bloqueio | Responsável | Data | Resultado |
|---|---|---|---|---|---|---|---|
| 1 | Pedido de compra ao fechamento nos quatro canais | Seção 2 (API) | Web, PWA, Mobile e Desktop nos aparelhos do piloto | Desktop (#21 a #23) | _pendente_ | _pendente_ | _pendente_ |
| 2 | Reconexão: queda no meio de venda e de contagem, fila após reinício, conflito entre aparelhos | Testes de fila e conexão (Web, Mobile) | Desligar a rede, reconectar e conferir pendências e ausência de duplicidade | Homologação de #30 na loja | _pendente_ | _pendente_ | _pendente_ |
| 3 | Falha de periférico: leitor, impressora, gaveta e balança | Nenhuma | Desligar o aparelho no meio da venda e reimprimir; venda original preservada | Equipamento do piloto | _pendente_ | _pendente_ | _pendente_ |
| 4 | Restauração de backup no ambiente de homologação, com RPO e RTO medidos | `ops/ensaio-restauracao.ps1` (local) | Repetir em homologação e comparar com as metas | Ambiente de homologação separado (#31) | _pendente_ | _pendente_ | _pendente_ |
| 5 | Migração com dados existentes e retorno de versão | Flyway aplicado nos testes | Ensaio em cópia de homologação, incluindo volta de versão | Ensaio com #31 e com a carga de #39 | _pendente_ | _pendente_ | _pendente_ |
| 6 | Volumes observados (itens por venda, vendas por hora, produtos) | Nenhuma | Medir no piloto e comparar com o dimensionamento | Piloto assistido | _pendente_ | _pendente_ | _pendente_ |
| 7 | Autorização por perfil e loja em cada canal | Seção 2 e `AcessoIntegracaoTest` | Perfil sem permissão tenta a ação em cada canal | Login nos clientes (#44) | _pendente_ | _pendente_ | _pendente_ |

## 4. Aceite financeiro, crédito e proteção de dados

| Critério da issue | Situação | Responsável | Data | Resultado |
|---|---|---|---|---|
| Demonstrar privacidade e segurança (#38) antes da produção | Implementado e testado; **falta** rodar `ops/ensaio-privacidade.ps1` em homologação, os roteiros manuais da seção 8 de [privacidade-seguranca.md](privacidade-seguranca.md) e validar prazos com contador e jurídico | _pendente_ | _pendente_ | _pendente_ |
| Se financeiro e crédito entrarem na virada: #28, #29, #33, #34, #35, #39 com compra a prazo, cartão parcelado, baixa parcial, estorno, migração e fechamento | #28 testado (seção 2); #29 integrado, sem validação real; #33 e #34 com API e PDV testados, sem homologação; #35 e #39 **bloqueados** | _pendente_ | _pendente_ | _pendente_ |
| Validar #36 e #37 se os fluxos forem adotados | A loja decide a aplicabilidade | _pendente_ | _pendente_ | _pendente_ |

### Fiado obrigatório no piloto

A política exige fiado e recebíveis. Roteiro a executar com #33 e #34, cada item com teste automatizado e conferência da
loja. Cobertura atual da API (#33, `ContaReceberIntegracaoTest`): itens 2 a 6 (saldo, bloqueio, baixa parcial, quitação,
estorno, tentativas simultâneas); o item 1 cobre prazo de 15 e 30 dias, mas a referência do vencimento segue pendente da
loja (#24). Com #34, o bloqueio da venda a cliente identificado (inclusive à vista) e a recusa sem rede estão cobertos por `ClienteFiadoIntegracaoTest` e `Pdv.cliente.test.tsx`; falta a homologação na loja:

1. Compra com vencimento de 15 e de 30 dias; mudança de fuso ou data da loja quando aplicável.
2. Saldo em aberto antes e depois do vencimento.
3. Bloqueio de nova venda ao cliente identificado, mesmo à vista.
4. Baixa parcial mantém o bloqueio; quitação integral libera.
5. Estorno que reabre saldo restabelece o bloqueio.
6. Tentativa simultânea de compra e baixa; queda de conexão.
7. Migração de saldos antigos (#39), se existirem.

| Roteiro | Responsável | Data | Resultado |
|---|---|---|---|
| Itens 1 a 7 | _pendente_ | _pendente_ | _pendente_ |

## 5. Revisão do piloto: decisões e validações

| Item | Depende de | Situação |
|---|---|---|
| Identificação do cliente (#34): obrigatória só no fiado; venda avulsa permitida; o bloqueio vale para o cliente identificado | Aprovada (padrão); homologar online e offline (#30) | implementado |
| Referência de vencimento do fiado e dias sem expediente (#24): dias corridos da venda; domingo e feriado nacional passam para o próximo dia com expediente | Aprovada (padrão); homologar na loja | implementado |
| Devolução de fiado parcialmente pago (#12, #33) | Abatimento do saldo (R$ 60) e restituição do excedente (R$ 20) **implementados e testados** (`ClienteFiadoIntegracaoTest`); `RESTITUIR` é o padrão aprovado pela loja | implementado; homologar na loja |
| Recebimento em outro turno (#13, #33) | API entregue (dinheiro no numerário do turno receptor, Pix no meio correto); falta homologar na loja | pendente |
| Pagamento confirmado com retorno incerto (#11, #29) | #29 integrado; falta validar com extrato real | pendente |
| Fechamento com pendências, se houver venda offline (#13, #23, #30) | #23 não entregue; #30 integrado | bloqueado |
| Saldo antigo, se houver migração (#39) | #39 | API entregue; ensaio e conciliação com a caderneta real pendentes |
| Ciclo fiscal aplicável (#14) | Decisão fiscal (#2); emissor real | _pendente_ |

## 6. Autorização de entrada em produção

Entrada só com **todas** as condições: linhas impeditivas das seções 3 a 5 com resultado registrado, pendências
impeditivas de [homologacao-piloto.md](homologacao-piloto.md) (seção 6) resolvidas, restauração em homologação feita nos
últimos 7 dias, senha inicial trocada e `.env` fora do Git.

| Aceite | Nome | Data | Decisão (liberar ou não liberar) |
|---|---|---|---|
| Dono da loja | _pendente_ | _pendente_ | _pendente_ |
| Responsável técnico | _pendente_ | _pendente_ | _pendente_ |
| Responsável fiscal (se aplicável) | _pendente_ | _pendente_ | _pendente_ |

A entrada fica vinculada ao fechamento das pendências impeditivas: a decisão acima só vale com a seção 6 de
`homologacao-piloto.md` sem item impeditivo aberto.
