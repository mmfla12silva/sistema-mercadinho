# Sistema para Mercadinho

## Escopo e hipóteses

O MVP cobre a operação interna de uma loja piloto, do recebimento ao fechamento de caixa. Cada movimentação já nasce vinculada à loja, para permitir expansão futura. Confirmar com proprietário, operador e contador quais processos existentes precisam ser preservados. Venda ao consumidor pela internet, delivery, fidelidade e integrações automáticas de pagamento entram em evolução mediante validação. Se a emissão fiscal for necessária para operar o piloto, sua homologação é condição de entrada em produção.

| Perfil | Objetivo | Canal principal |
|---|---|---|
| Operador de caixa | Vender, registrar pagamentos, abrir e fechar turno | Desktop Electron ou Web/PWA em terminal com teclado e leitor |
| Estoquista | Receber mercadorias, contar estoque e consultar produtos | React Native ou PWA no celular |
| Gerente | Aprovar ajustes, descontos e estornos, acompanhar operação | Web e PWA |
| Administrador | Configurar loja, usuários, permissões e integrações | Web |

## Levantamento em campo

| Tema | Perguntas a validar | Evidência esperada |
|---|---|---|
| Operação | Quantas lojas, terminais e operadores simultâneos? Qual o volume de pico? | Observação de abertura, venda e fechamento, com tempos e exceções |
| Cadastro | Há produtos pesáveis, códigos múltiplos, importação e venda por embalagem? | Amostra de catálogo, etiquetas, fatores de conversão e preços |
| Estoque | É permitido saldo negativo? Quais produtos exigem lote e validade? | Simulação de entrada, perda e contagem |
| Caixa | Há pagamento misto, desconto, devolução parcial e sangria com aprovação? | Exemplos de comprovantes e política de autorização |
| Fiscal e periféricos | Qual UF, regime, emissor e equipamento? Há balanças, impressoras ou TEF? | Decisão com contador e inventário de hardware |
| Conectividade | Quanto tempo as quedas duram e quais ações precisam continuar? | Teste no local e decisão de contingência |
| Migração | Quais cadastros e saldos existentes serão carregados? | Arquivos de exemplo, contagem inicial e plano de virada |

## Fluxos e regras

1. **Produto e preço.** Buscar por descrição, SKU ou código de barras. Manter unidades, preço vigente e histórico de alterações. Preservar o preço aplicado nas vendas concluídas. Usar decimais para quantidades e valores, com regra de arredondamento validada para produtos pesáveis.
2. **Estoque.** Recebimento, venda, devolução, perda e ajuste geram lançamentos com origem e responsável. A contagem mostra divergências e aplica ajustes após aprovação. A política de saldo negativo, lote e validade deve ser confirmada no piloto.
3. **Caixa e venda.** Operador abre turno, identifica itens, registra desconto autorizado e recebe pagamento. O sistema valida a soma dos meios de pagamento, dá troco sobre dinheiro e registra comprovante. Alterações de vendas concluídas ocorrem por eventos de cancelamento ou devolução com motivo.
4. **Consistência.** A API confirma a venda, a baixa e os lançamentos de caixa na mesma transação. A chave de idempotência impede duplicação após repetição da requisição. Controlar concorrência por produto e loja quando duas vendas disputam o último item.
5. **Pagamento e fiscal.** No MVP, propor o registro de cartão ou Pix já confirmado por equipamento ou canal externo. Integrações futuras terão estados explícitos e conciliação, com reprocessamento idempotente. A descoberta fiscal definirá emissor, homologação, contingência, cancelamento e tratamento de rejeições.
6. **Fechamento.** Calcular saldo esperado a partir do fundo inicial, recebimentos em dinheiro, suprimentos, sangrias e estornos. Exibir diferença por turno, exigir justificativa conforme política e preservar a trilha de auditoria.

## Arquitetura proposta

- **Web e PWA.** React e TypeScript na mesma aplicação responsiva. A PWA instala a mesma aplicação, com manifesto, service worker e tela de indisponibilidade. Aplicar mobile-first e layouts responsivos para celular, tablet e desktop. Usar armazenamento persistente para catálogo e fila de contagem offline. A política de contingência de PDV, pagamento e fiscal será definida com a loja no piloto.
- **Mobile.** React Native com TypeScript para Android e iOS, com Android primeiro no piloto a confirmar. Priorizar leitura de código de barras por câmera, recebimento, contagem e alertas. Compartilhar contratos e validações adequadas entre os clientes.
- **Desktop.** React e TypeScript no Electron, com Windows como primeira plataforma proposta para o piloto. Reaproveitar componentes do PDV e contratos da API. Empacotar a interface localmente, isolar o renderer e expor integrações nativas por IPC restrito e validado. O servidor aplica permissões e regras de venda, caixa e estoque para todos os canais.
- **Backend.** Java Spring Boot em monólito modular, PostgreSQL, migrações Flyway e API REST documentada em OpenAPI. Módulos de identidade, catálogo, estoque, vendas, caixa e relatórios. Docker para desenvolvimento e homologação. Este backend é uma proposta.
- **Dados.** Loja, usuário, perfil, produto, código de barras, unidade, preço, fornecedor, recebimento, movimento de estoque, contagem, turno, venda, item, pagamento e auditoria. Vincular dados operacionais à loja. Definir chaves únicas para SKU/código e turno ativo conforme as regras de negócio.
- **Dependências externas.** Adaptadores fiscais e de pagamento usam identificadores de correlação e reconciliação. Validar drivers e interfaces de periféricos nos terminais reais antes de comprometer a implantação.
- **Operação.** Ambientes separados, pipeline para build e testes, logs estruturados com identificador de requisição, trilha de auditoria, backups e restauração ensaiada.

## Requisitos obrigatórios de acesso, continuidade e interface

| Requisito | Critério de aceite | GitHub |
|---|---|---|
| Controle e perfis de acesso | Administrador autorizado configura perfis e vínculos por loja. A API valida cada ação, impede acesso entre lojas e registra concessão, revogação e operações sensíveis. | [#5](https://github.com/mmfla12silva/sistema-mercadinho/issues/5) |
| Backup e restauração | Backups automáticos criptografados com cópia isolada, retenção e alertas. Restauração em ambiente isolado verifica integridade e mede RPO e RTO. | [#18](https://github.com/mmfla12silva/sistema-mercadinho/issues/18) |
| Sincronização online e offline | PWA, React Native e Electron consultam o catálogo já sincronizado e guardam contagens em fila por usuário e loja. A fila sobrevive ao reinício, envia pendências ao reconectar e recebe alterações do servidor. Reenvios não duplicam movimentos. Conflitos e rejeições ficam visíveis. | [#15](https://github.com/mmfla12silva/sistema-mercadinho/issues/15), [#16](https://github.com/mmfla12silva/sistema-mercadinho/issues/16) |
| Mobile-first e responsividade | Validar os fluxos começando pelo celular e adaptando para tablet e desktop. Preservar teclado e leitor no PDV, foco visível no Web e ações acessíveis em telas pequenas. | [#3](https://github.com/mmfla12silva/sistema-mercadinho/issues/3) |
| Homologação | Demonstrar todos os requisitos obrigatórios nos canais e equipamentos do piloto. | [#20](https://github.com/mmfla12silva/sistema-mercadinho/issues/20) |

Dados locais e pendências ficam segregados por usuário e loja. A reconexão revalida a sessão e a API confere a autorização de cada envio. A primeira entrega offline cobre catálogo em cache e contagem. Venda, pagamento, caixa e fiscal seguem as regras de contingência a validar com a operação.

## UI e critérios transversais

| Área | Comportamento esperado |
|---|---|
| PDV | Foco automático na leitura, operação por teclado, itens e total sempre visíveis, ações sensíveis com confirmação |
| Mobile | Fluxo em etapas, câmera e entrada manual, ações alcançáveis com uma mão, indicação de rascunho e envio |
| Gestão | Filtros por período e loja, tabelas paginadas, estados vazios e de erro, feedback após alterações |
| Acessibilidade | Navegação por teclado no Web, foco visível, rótulos acessíveis e status que não dependem apenas de cor |
| Segurança | Permissão validada na API por ação e loja, sessão segura por canal, segredo fora do código, dados sensíveis excluídos de logs |
| Desempenho | Meta inicial para validar no piloto de p95 até 500 ms na busca de produtos em homologação com catálogo e carga representativos |
| Recuperação | Meta inicial para validação de RPO até 24 h e RTO até 4 h, demonstrados por teste de restauração |
| Homologação | Testar caixa com leitor, celular com câmera, queda de rede, requisição repetida, última unidade, estorno e diferença de caixa |

## Roadmap

1. Descoberta operacional, validação de periféricos/fiscal e fundação técnica.
2. Cadastro, entrada de mercadorias, estoque, caixa e venda ponta a ponta.
3. React Native de estoque, PWA instalável, Desktop Electron para o PDV, relatórios e ensaio da implantação.
4. Piloto assistido. Liberar após validação fiscal aplicável, restauração demonstrada e aprovação dos fluxos críticos pelos operadores.

## Backlog para GitHub Issues

Prioridade P0 indica caminho crítico ou card que decide uma condição do piloto. P1 indica entrega planejada para o MVP que pode avançar em paralelo. As dependências usam IDs estáveis para vinculação após publicar as issues.

### [DISC-01] Mapear a operação do piloto

#### Escopo

Entrevistar proprietário, operador e estoquista e observar um turno completo.

#### Critérios de aceite

- [ ] Fluxo atual, exceções, loja piloto, volume e decisões de escopo ficam registrados e revisados com os responsáveis.

#### Planejamento

- Prioridade P0
- Área requisitos
- Dependências Nenhuma

<!-- mercadinho-card:DISC-01 -->

### [DISC-02] Validar cenário fiscal e equipamentos

#### Escopo

Levantar UF, regime, emissor, contingência, leitor, impressora, balança e pagamentos com os responsáveis.

#### Critérios de aceite

- [ ] Matriz descreve equipamento testado, módulos obrigatórios na virada e roteiro de homologação.

#### Planejamento

- Prioridade P0
- Área fiscal
- Dependências DISC-01

<!-- mercadinho-card:DISC-02 -->

### [UX-01] Prototipar PDV e operação de estoque

#### Escopo

Projetar venda por teclado e contagem por câmera com estados de erro e conectividade.

#### Critérios de aceite

- [ ] Operador conclui uma venda e estoquista registra uma divergência em teste moderado. Ajustes ficam registrados.

#### Planejamento

- Prioridade P0
- Área frontend
- Dependências DISC-01

<!-- mercadinho-card:UX-01 -->

### [BASE-01] Estruturar Web, Mobile, API e pipeline

#### Escopo

Criar aplicações React, React Native e Spring Boot, banco PostgreSQL, migrações e pipeline de validação.

#### Critérios de aceite

- [ ] Pipeline faz build e executa verificações. Ambiente local sobe com banco e API acessíveis.

#### Planejamento

- Prioridade P0
- Área devops
- Dependências Nenhuma

<!-- mercadinho-card:BASE-01 -->

### [AUTH-01] Implementar acesso por perfil e loja

#### Escopo

Configurar login, sessão, perfis e isolamento de acesso na API e interfaces.

#### Critérios de aceite

- [ ] Operador acessa funções permitidas e recebe acesso negado ao tentar aprovar ajuste ou acessar outra loja.

#### Planejamento

- Prioridade P0
- Área backend
- Dependências BASE-01

<!-- mercadinho-card:AUTH-01 -->

### [CAT-01] Cadastrar produtos, unidades, códigos e preços

#### Escopo

Entregar CRUD, busca, histórico de preços e cadastro de múltiplos códigos.

#### Critérios de aceite

- [ ] Código duplicado é recusado. Busca por código retorna o produto correto. Preço anterior permanece no histórico.

#### Planejamento

- Prioridade P0
- Área fullstack
- Dependências AUTH-01

<!-- mercadinho-card:CAT-01 -->

### [EST-01] Registrar recebimentos e movimentos de estoque

#### Escopo

Registrar fornecedor, itens, quantidades, custo e lote quando aplicável. Atualizar saldo transacionalmente.

#### Critérios de aceite

- [ ] Recebimento confirmado cria movimentos e saldo consultável. Reenvio da operação mantém uma única entrada.

#### Planejamento

- Prioridade P0
- Área fullstack
- Dependências CAT-01

<!-- mercadinho-card:EST-01 -->

### [EST-02] Contar mercadoria e aprovar divergências

#### Escopo

Registrar contagem, perdas e ajustes com motivo e aprovação.

#### Critérios de aceite

- [ ] Aprovação gera um movimento rastreável. A concorrência com vendas é tratada e demonstrada.

#### Planejamento

- Prioridade P0
- Área fullstack
- Dependências EST-01

<!-- mercadinho-card:EST-02 -->

### [CX-01] Abrir caixa e movimentar numerário

#### Escopo

Implementar turno por terminal, fundo inicial, suprimentos e sangrias com regra de autorização.

#### Critérios de aceite

- [ ] Abertura simultânea respeita a regra de turno. Sangria registra operador, autorização e impacto no saldo.

#### Planejamento

- Prioridade P0
- Área fullstack
- Dependências AUTH-01

<!-- mercadinho-card:CX-01 -->

### [PDV-01] Construir carrinho e operação por teclado

#### Escopo

Implementar busca, leitor, edição de quantidade, remoção, cálculo visível e seleção de pagamento.

#### Critérios de aceite

- [ ] Fluxo completo por teclado demonstrado com leitor real. Código desconhecido tem recuperação sem perder carrinho.

#### Planejamento

- Prioridade P0
- Área frontend
- Dependências CAT-01, CX-01, UX-01

<!-- mercadinho-card:PDV-01 -->

### [PDV-02] Finalizar venda com baixa e pagamento

#### Escopo

Persistir venda, itens, desconto, troco, pagamentos, caixa e estoque atomicamente.

#### Critérios de aceite

- [ ] Falha reverte alterações. Reenvio retorna a mesma venda. Venda simultânea respeita a política da última unidade.

#### Planejamento

- Prioridade P0
- Área backend
- Dependências PDV-01, EST-01

<!-- mercadinho-card:PDV-02 -->

### [PDV-03] Cancelar e devolver vendas

#### Escopo

Registrar motivo, permissão, referência à venda, impacto em estoque, pagamento e caixa.

#### Critérios de aceite

- [ ] Devolução acima da quantidade elegível é recusada. Evento autorizado ajusta os registros e permanece auditável.

#### Planejamento

- Prioridade P0
- Área fullstack
- Dependências PDV-02, DISC-02

<!-- mercadinho-card:PDV-03 -->

### [CX-02] Fechar turno e conciliar numerário

#### Escopo

Calcular esperado, registrar valor contado e exigir justificativa conforme política.

#### Critérios de aceite

- [ ] Venda, sangria e devolução aparecem corretamente. Fechamento bloqueia novas vendas no turno.

#### Planejamento

- Prioridade P0
- Área fullstack
- Dependências PDV-03

<!-- mercadinho-card:CX-02 -->

### [FISC-01] Homologar emissão fiscal quando aplicável

#### Escopo

Detalhar e implementar o fluxo definido na descoberta, incluindo contingência quando exigida.

#### Critérios de aceite

- [ ] Homologação cobre emissão, rejeição, retorno incerto e cancelamento, ou decisão documentada de que o card é inaplicável.

#### Planejamento

- Prioridade P0
- Área integração
- Dependências DISC-02, PDV-02

<!-- mercadinho-card:FISC-01 -->

### [MOB-01] Entregar app React Native para estoque

#### Escopo

Implementar login, busca por câmera, recebimento e contagem em dispositivo real.

#### Critérios de aceite

- [ ] Câmera e digitação localizam o produto. Usuário autorizado envia contagem e recebe retorno da API.

#### Planejamento

- Prioridade P1
- Área mobile
- Dependências EST-02, UX-01

<!-- mercadinho-card:MOB-01 -->

### [PWA-01] Instalar a PWA e tratar conexão instável

#### Escopo

Entregar manifesto, service worker e estados offline. Integrar com o React Native para sincronizar catálogo e contagens com fila persistente, reenvio idempotente e tratamento de conflitos.

#### Critérios de aceite

- [ ] Instalação demonstrada em dispositivos do piloto. Rascunho sobrevive a recarga e o PDV indica quando a confirmação depende da rede.

#### Planejamento

- Prioridade P1
- Área pwa
- Dependências BASE-01, UX-01, EST-02, PDV-02

<!-- mercadinho-card:PWA-01 -->

### [REL-01] Entregar relatórios de operação

#### Escopo

Exibir vendas por período e meio, posição de estoque e fechamentos, com exportação CSV.

#### Critérios de aceite

- [ ] Total do relatório bate com vendas, devoluções e fechamentos da massa de homologação.

#### Planejamento

- Prioridade P1
- Área fullstack
- Dependências CX-02

<!-- mercadinho-card:REL-01 -->

### [OPS-01] Configurar auditoria, observabilidade e recuperação

#### Escopo

Registrar ações sensíveis e configurar logs, backup e runbook de restauração.

#### Critérios de aceite

- [ ] Consulta liga ação a usuário, loja e horário. Restauração em homologação registra RPO e RTO medidos.

#### Planejamento

- Prioridade P0
- Área devops
- Dependências BASE-01, AUTH-01

<!-- mercadinho-card:OPS-01 -->

### [MIG-01] Preparar carga inicial de produtos e saldos

#### Escopo

Mapear planilha, validar duplicidades, registrar erros e reconciliar saldos com o inventário.

#### Critérios de aceite

- [ ] Simulação mostra divergências antes de importar. Reenvio da mesma carga não duplica saldos.

#### Planejamento

- Prioridade P1
- Área dados
- Dependências DISC-01, EST-01

<!-- mercadinho-card:MIG-01 -->

### [QA-01] Homologar e executar piloto assistido

#### Escopo

Testar fluxos críticos nos equipamentos reais, conciliar resultados e documentar entrada e retorno de operação.

#### Critérios de aceite

- [ ] Responsáveis registram aceite de vendas, estoque, caixa, canais, fiscal aplicável e recuperação. Pendências impeditivas ficam resolvidas.

#### Planejamento

- Prioridade P0
- Área qualidade
- Dependências CX-02, FISC-01, MOB-01, PWA-01, REL-01, OPS-01, MIG-01

<!-- mercadinho-card:QA-01 -->

### [DESK-01] Estruturar o aplicativo Desktop em React + Electron

Criar aplicativo instalável para Windows, plataforma inicial proposta. Reutilizar componentes React, contratos e validações. Integrar o instalador ao pipeline e aplicar a política de perfis por loja. Usar interface local, isolamento de contexto, renderer sem Node e IPC limitado a operações validadas.

- [ ] Instala em terminal limpo, inicia, permite login, troca de operador e logout. A API restringe ações por perfil e loja. O pipeline gera o instalador.
- Prioridade P0. Dependências #3, #4 e #5. [Issue #21](https://github.com/mmfla12silva/sistema-mercadinho/issues/21)

<!-- mercadinho-card:DESK-01 -->

### [DESK-02] Operar o PDV Desktop e integrar periféricos do caixa

Integrar abertura, venda, pagamento, impressão e fechamento de turno à API comum. Homologar teclado, leitor e impressora térmica. Validar balança e gaveta quando fizerem parte do piloto.

- [ ] Operador completa um turno nos equipamentos reais. Falha de impressão preserva a venda e permite reimpressão sem cobrar ou baixar estoque novamente. Totais e estoque batem com o Web.
- Prioridade P0. Dependências #2, #9, #10, #11, #13 e #21. [Issue #22](https://github.com/mmfla12silva/sistema-mercadinho/issues/22)

<!-- mercadinho-card:DESK-02 -->

### [DESK-03] Sincronizar o Desktop online e offline

Integrar o Electron ao protocolo de sincronização. Persistir catálogo, fila de contagens e rascunhos do carrinho por operador e loja. Exibir pendências, erros e conflitos. Venda, pagamento, caixa e fiscal seguem a política de contingência validada com a loja.

- [ ] Reinício mantém a fila e os rascunhos. Ao reconectar, a sessão é revalidada e a sincronização retoma sem duplicar movimentos. Homologar queda de rede, conflitos e falha de periférico no terminal do piloto.
- Prioridade P0. Dependências #16, #18 e #22. [Issue #23](https://github.com/mmfla12silva/sistema-mercadinho/issues/23)

<!-- mercadinho-card:DESK-03 -->

## Lacunas para operação e entrada em produção

| Card | Prioridade | Entrega e principal critério de aceite |
|---|---|---|
| [#24 · CFG-01](https://github.com/mmfla12silva/sistema-mercadinho/issues/24) | P0 | Configurar loja, terminais e alçadas. A API aplica as permissões e audita alterações. |
| [#25 · COM-01](https://github.com/mmfla12silva/sistema-mercadinho/issues/25) | P0 | Gerenciar fornecedores e pedidos de compra. Recebimentos parciais conciliam com o pedido e reenvios preservam saldo único. |
| [#26 · EST-03](https://github.com/mmfla12silva/sistema-mercadinho/issues/26) | P0 | Rastrear lote e validade, registrar perdas e sinalizar reposição. Validar os movimentos e alertas com dados do piloto. |
| [#27 · CAT-02](https://github.com/mmfla12silva/sistema-mercadinho/issues/27) | P0 | Vender produtos pesáveis e converter embalagens. Validar preço e saldo com etiqueta real, venda fracionada e devolução. |
| [#28 · FIN-01](https://github.com/mmfla12silva/sistema-mercadinho/issues/28) | P1 | Gerenciar contas a pagar e fluxo de caixa. Testar compra a prazo, baixa parcial e estorno. |
| [#29 · FIN-02](https://github.com/mmfla12silva/sistema-mercadinho/issues/29) | P1 | Conciliar cartão e Pix com extratos. Identificar taxas e divergências e demonstrar importação idempotente. |
| [#30 · PDV-04](https://github.com/mmfla12silva/sistema-mercadinho/issues/30) | P0 | Homologar contingência por operação e terminal. Testar queda, reinício, reconexão, pagamento incerto e rejeição fiscal em homologação. |
| [#31 · OPS-02](https://github.com/mmfla12silva/sistema-mercadinho/issues/31) | P0 | Ensaiar implantação, treinamento e retorno de versão, preservando vendas e pendências de sincronização. |
| [#32 · QA-02](https://github.com/mmfla12silva/sistema-mercadinho/issues/32) | P0 | Executar o fluxo da compra ao fechamento, validar os quatro canais e registrar aceite com as pendências impeditivas resolvidas. |

O marco de prontidão é o aceite da loja piloto, com recuperação e implantação demonstradas nos cenários aplicáveis. A loja deve confirmar se contas a pagar e conciliação financeira precisam entrar na virada. Integrações de pagamento em tempo real, fidelidade, delivery e expansão para várias lojas dependem de validação de escopo.

## Revisão financeira e operação de produção

A issue #28 cobre obrigações e a #29 cobre conciliação com adquirentes e PSPs. A agenda de recebíveis, com saldo por parcela, baixa e estorno, está na #33. A loja confirmou o fiado e seus recebíveis como obrigatórios na virada. Os demais fluxos financeiros seguem suas prioridades.

| Origem | Contas a receber | Caixa e conciliação |
|---|---|---|
| Dinheiro ou Pix já liquidado | Sem título em aberto após confirmação | Registrar entrada realizada uma vez. Conciliar Pix quando houver extrato aplicável. |
| Cartão com liquidação futura | Agenda por parcela, com bruto, taxas, líquido e vencimento | Reconhecer recebimento de caixa na liquidação e reconciliar com #29. |
| Venda a prazo própria, se habilitada | Título vinculado ao cliente, vencimento e saldo em aberto | Baixa total ou parcial, estorno, atraso e auditoria. |

Venda, parcela a receber, movimento de caixa e conciliação referenciam a mesma origem. Uma baixa parcial reduz o saldo. Um estorno recompõe o saldo conforme o evento de origem. Reenvios idempotentes e validação sob concorrência impedem duplicação e baixas acima do saldo. Exemplo de homologação proposto, uma venda de R$ 300 em três parcelas de R$ 100 gera três vencimentos. Com taxa total hipotética de R$ 9 rateada igualmente, prevê-se R$ 97 líquidos por parcela. A primeira liquidação reduz o saldo bruto em R$ 100, realiza R$ 97 de caixa e deixa R$ 194 líquidos previstos.

| Card | Prioridade | Lacuna e validação |
|---|---|---|
| [#33 · FIN-03](https://github.com/mmfla12silva/sistema-mercadinho/issues/33) | P0 para fiado e P1 para demais origens | Contas a receber e agenda de liquidação. Testar venda à vista, parcelamento, baixa parcial, concorrência e estorno. |
| [#34 · CLI-01](https://github.com/mmfla12silva/sistema-mercadinho/issues/34) | P0 | Cadastro de clientes e venda fiada obrigatória no piloto. Testar prazo, saldo, bloqueio e liberação. |
| [#35 · FIN-04](https://github.com/mmfla12silva/sistema-mercadinho/issues/35) | P1 | Fechamento financeiro, custo da mercadoria e margem gerencial. Reconciliar lançamentos, caixa e títulos. |
| [#36 · COM-02](https://github.com/mmfla12silva/sistema-mercadinho/issues/36) | P1 | Conferência documental de compras e devolução ao fornecedor. Testar importação repetida e ajuste de estoque e obrigação. |
| [#37 · CAT-03](https://github.com/mmfla12silva/sistema-mercadinho/issues/37) | P1 | Promoções por vigência, prioridade e loja. Preservar a regra de preço aplicada na venda e devolução. |
| [#38 · SEC-01](https://github.com/mmfla12silva/sistema-mercadinho/issues/38) | P0 | Privacidade operacional. Validar revogação, segregação por loja e usuário, exportações e cache offline. |
| [#39 · MIG-02](https://github.com/mmfla12silva/sistema-mercadinho/issues/39) | P1 | Migração de recebíveis e demais saldos iniciais se houver operação anterior. Reconciliar por loja, pessoa e vencimento. |

O aceite #32 inclui privacidade e o fluxo de fiado antes da produção. Os demais cenários financeiros entram conforme aplicabilidade. A gestão de múltiplas lojas, canais de venda ao consumidor e integrações de pagamento em tempo real continuam decisões de expansão.

## Política de fiado confirmada para o piloto

- **Vencimento.** O cliente deve ser identificado no PDV. Parametrizar 15 ou 30 dias por loja. A referência do vencimento será validada com a loja. As alternativas são contar a partir da venda ou usar um calendário fixo de acerto. Preservar no título o prazo originalmente aplicado.
- **Bloqueio.** A regra adotada bloqueia qualquer nova venda para o cliente identificado enquanto houver saldo de fiado em aberto, inclusive antes do vencimento e mesmo em nova compra à vista. A baixa parcial mantém o bloqueio. Após a quitação integral confirmada, liberar a venda. Um estorno que reabre saldo restabelece o bloqueio.
- **Caixa.** A venda fiada gera o recebível. A entrada de dinheiro ocorre na baixa. Um reenvio não duplica título, baixa ou movimento de caixa.
- **Concorrência e contingência.** Validar saldo na API, na finalização, em transação que impeça aprovações concorrentes para o mesmo cliente e loja. Sem confirmação do saldo, não finalizar venda fiada nem venda para cliente identificado cuja elegibilidade não pode ser verificada.
- **Homologação.** Testar os dois prazos, bloqueio antes e após o vencimento, baixa parcial, quitação, estorno, concorrência entre terminais e queda de rede. Migrar saldos antigos se existirem.

Cards atualizados. [#24 — Configuração](https://github.com/mmfla12silva/sistema-mercadinho/issues/24), [#30 — Contingência](https://github.com/mmfla12silva/sistema-mercadinho/issues/30), [#32 — Aceite](https://github.com/mmfla12silva/sistema-mercadinho/issues/32), [#33 — Recebíveis](https://github.com/mmfla12silva/sistema-mercadinho/issues/33) e [#34 — Clientes e fiado](https://github.com/mmfla12silva/sistema-mercadinho/issues/34).

## Revisão do piloto e critérios de aceite adicionais

### Decisões pendentes de validação com a loja

- **Identificação no PDV.** O fiado exige cadastro válido. A loja definirá quando a identificação será obrigatória nas demais vendas, se aceitará vendas avulsas e como aplicar a política de bloqueio sem permitir que a venda avulsa contorne a regra. Validar online e offline. [#34](https://github.com/mmfla12silva/sistema-mercadinho/issues/34) · [#30](https://github.com/mmfla12silva/sistema-mercadinho/issues/30)
- **Regra de vencimento.** Os prazos de 15 e 30 dias seguem parametrizáveis. A loja validará a referência do cálculo, o calendário de acerto se aplicável, como o prazo é atribuído e o tratamento de dias sem expediente. Registrar exemplos aprovados e preservar as condições dos títulos emitidos. [#24](https://github.com/mmfla12silva/sistema-mercadinho/issues/24) · [#33](https://github.com/mmfla12silva/sistema-mercadinho/issues/33)

### Cenários de homologação

| Cenário | Critério de aceite | Cards |
|---|---|---|
| Devolução de fiado parcialmente pago | Numa venda de R$ 100 com R$ 40 pagos, devolver R$ 80 abate R$ 60 em aberto. Tratar R$ 20 excedentes segundo política aprovada pela loja. Conferir saldo, bloqueio, restituição ou crédito, destino do item e reprocessamento sem duplicidade. | [#12](https://github.com/mmfla12silva/sistema-mercadinho/issues/12) · [#33](https://github.com/mmfla12silva/sistema-mercadinho/issues/33) |
| Recebimento em outro turno ou terminal | Dinheiro compõe o numerário do turno receptor. Pix confirmado aparece no meio de pagamento correto. Comprovante indica dívida, operador, valor e saldo. | [#13](https://github.com/mmfla12silva/sistema-mercadinho/issues/13) · [#33](https://github.com/mmfla12silva/sistema-mercadinho/issues/33) |
| Pagamento confirmado e retorno incerto | Simular cartão ou Pix confirmado seguido de timeout. Recuperar pela referência original e retomar ou conciliar, sem cobrar, dar baixa no estoque ou emitir comprovante em duplicidade. | [#11](https://github.com/mmfla12silva/sistema-mercadinho/issues/11) · [#29](https://github.com/mmfla12silva/sistema-mercadinho/issues/29) · [#30](https://github.com/mmfla12silva/sistema-mercadinho/issues/30) |
| Fechamento com sincronização pendente, se houver venda offline | A loja define turno aberto ou fechamento provisório. Na reconexão, preservar vínculo ao turno original, mostrar a diferença e impedir lançamento silencioso no turno seguinte. Testar também no Electron. | [#13](https://github.com/mmfla12silva/sistema-mercadinho/issues/13) · [#23](https://github.com/mmfla12silva/sistema-mercadinho/issues/23) · [#30](https://github.com/mmfla12silva/sistema-mercadinho/issues/30) |
| Migração, se houver fiado antigo | Conciliar os saldos da caderneta por loja, cliente e vencimento. Encaminhar dívidas sem vínculo e divergências para revisão. Testar o bloqueio na primeira venda aplicável após a virada. | [#39](https://github.com/mmfla12silva/sistema-mercadinho/issues/39) |
| Ciclo fiscal, quando aplicável | Vincular venda, documento e status. Simular rejeição, retorno incerto com consulta antes de reenviar, cancelamento ou devolução e reprocessamento sem duplicar documento. O responsável fiscal valida os cenários aplicáveis. | [#14](https://github.com/mmfla12silva/sistema-mercadinho/issues/14) |

O [#32 — Aceite da loja piloto](https://github.com/mmfla12silva/sistema-mercadinho/issues/32) consolida os cenários e exige o registro das duas decisões da loja antes de homologar as regras correspondentes.
