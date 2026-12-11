# Sistema Mercadinho

Repositório GitHub: `mmfla12silva/sistema-mercadinho`. O piloto atende uma loja, com dados operacionais vinculados à loja. O produto cobre PDV, compras, estoque, caixa, cadastro de clientes, fiado, contas a receber, financeiro e relatórios.

Leia a issue, o README e a documentação relevante antes de alterar código. Use a especificação de requisitos para as regras de negócio e a issue para o escopo e os critérios de aceite. Se houver conflito que altere o comportamento do produto, registre-o e peça decisão para o trecho afetado. Continue o trabalho independente. Use PT-BR na interface e na comunicação do projeto. Siga as convenções de código existentes.

## Stack e arquitetura

| Área | Stack e diretriz |
|---|---|
| Web e PWA | React com TypeScript, interface responsiva mobile-first. A PWA compartilha a aplicação Web, com manifesto, service worker e suporte offline nos fluxos definidos. |
| Mobile | React Native com TypeScript. Android e iOS. Prioridade de Android no piloto a validar. |
| Desktop | React com TypeScript no Electron. Windows como plataforma inicial proposta. Interface empacotada localmente, isolamento de contexto, Node desativado no renderer e IPC restrito e validado. |
| Backend | Java com Spring Boot, monólito modular e API REST documentada em OpenAPI. |
| Dados | PostgreSQL e migrações Flyway. |
| Operação | Git, GitHub Issues e Projects, Docker e pipeline de build e testes. Ambientes de desenvolvimento, homologação e produção separados. |

Use as versões, gerenciadores de dependências e comandos registrados no repositório. Descubra a estrutura pelos arquivos existentes antes de criar diretórios ou escolher ferramentas. Mantenha as regras de negócio na API, com módulos de identidade, catálogo, estoque, compras, vendas, caixa, financeiro e relatórios conforme o escopo implementado. Reaproveite contratos e componentes entre canais quando isso preservar o comportamento. Integre periféricos e serviços externos por adaptadores. Quando mudar um contrato, confira os clientes Web, PWA, Mobile e Desktop afetados.

## Fluxo para desenvolver qualquer issue

Quando eu disser **Inicie a issue #N** ou informar a URL da issue, siga o fluxo abaixo. N é o número informado naquela sessão.

1. **Conferir o contexto.** Execute `git status --short --branch` e `git remote -v`. Confirme o repositório, a branch e o remoto antes de fazer alterações. Consulte a issue com `gh issue view N --repo mmfla12silva/sistema-mercadinho --comments` ou pela URL fornecida. Confira descrição, critérios de aceite, dependências, responsáveis e decisões pendentes. Se a issue for de outro repositório, use as instruções daquele projeto. Se o acesso falhar, informe o erro e avance somente nas etapas que puder verificar.
2. **Identificar trabalho existente.** Procure branch e PR associados à issue, incluindo PRs em rascunho. Reaproveite a branch correspondente quando o trabalho for seu ou houver autorização para continuá-lo. Se já houver um PR de outra pessoa, verifique o escopo antes de iniciar trabalho paralelo.
3. **Atualizar a base e preparar a branch.** Para atividade nova, com árvore de trabalho limpa, atualize a `main` usando `git switch main` e `git pull --ff-only origin main`. Crie a branch a partir da base atualizada. Use o padrão do repositório ou, na ausência dele, `issue/N-descricao-curta`. Se houver alterações locais que possam interferir, preserve-as e use um worktree isolado a partir de `origin/main` atualizada quando viável. Se houver divergência, preserve os commits e informe o estado. Evite reset destrutivo, stash automático, rebase de branch compartilhada e force-push.
4. **Implementar.** Identifique os fluxos afetados, reutilize o código existente e mantenha o diff dentro do escopo. Para dependência pendente ou regra ainda não aprovada, registre o impacto e implemente o que puder ser validado sem assumir uma decisão de negócio.
5. **Validar.** Confira cada critério de aceite e rode build, lint e testes aplicáveis usando os comandos do projeto. Revise o diff e use `git diff --check`. Teste regressões prováveis e registre o que foi executado, os resultados e as validações pendentes, incluindo hardware quando necessário.
6. **Entregar.** Informe branch, mudanças, testes e pendências. Se a tarefa autorizar publicação ou o fluxo do repositório a prever, faça commit e push na branch de trabalho e abra ou atualize o PR para `main`. No PR, referencie a issue, descreva as verificações e acrescente evidências visuais se houver mudança de interface. Use `Closes #N` somente para entrega completa cuja issue deva fechar no merge. Se o fluxo autorizado usar o quadro, mova para **In Progress** ao iniciar e para a etapa de revisão configurada ao entregar. Preserve o merge e o fechamento final para o fluxo de revisão do projeto.

## Regras de domínio

- **Acesso.** Valide papel, permissão e loja na API em cada operação protegida. Audite concessões, revogações e ações sensíveis com operador, loja e referência. Trate menus e botões como feedback da permissão.
- **PDV, compras e estoque.** Use os estados e transações do domínio. Garanta consistência de venda, pagamento, estoque e caixa sob concorrência e reenvio. Preserve valores e preços históricos. Use aritmética decimal para valores e quantidades e aplique arredondamento conforme a regra de negócio. Devoluções e estornos referenciam a origem e produzem lançamentos auditáveis.
- **Fiado.** É obrigatório no piloto e exige cadastro válido. Saldo de fiado em aberto bloqueia nova venda ao cliente identificado. Baixa parcial mantém o bloqueio e quitação integral libera. Estorno que reabre saldo restabelece o bloqueio. Valide a elegibilidade na API com proteção contra compras e baixas concorrentes. Os prazos de 15 e 30 dias são parametrizáveis. A loja ainda precisa definir a referência de vencimento, dias sem expediente e quando exigir identificação nas demais vendas, inclusive avulsas. Consulte #24, #33 e #34.
- **Financeiro.** Diferencie venda de recebimento. O fiado gera título e entra no caixa quando recebido, no turno e meio corretos. Preserve vínculo com a venda original e evite duplicidade em parcelas, baixas, movimentações e conciliação. Em timeout de cartão ou Pix, consulte e reconcilie pela referência original antes de repetir a operação. Na devolução de fiado parcialmente pago, trate eventual excedente conforme a política aprovada pela loja.
- **Offline.** Preserve catálogo e fila de contagens em armazenamento segregado por usuário e loja. A fila sobrevive à reinicialização. Revalide sessão e autorização ao reconectar, reenvie de forma idempotente e apresente conflitos e pendências. Sem confirmação do saldo, o PDV não conclui fiado nem venda de cliente identificado cuja elegibilidade não pôde ser verificada. Consulte #30 antes de implementar contingência de venda ou fechamento com pendências. Preserve o vínculo com o turno original.
- **Fiscal e periféricos.** Siga o cenário homologado para a loja. Preserve o vínculo entre venda e documento fiscal. Consulte o estado após retorno incerto antes de reenviar. Teste leitor, impressora, balança ou gaveta nos modelos usados quando a issue depender deles. Reimpressão preserva a venda original.

## Interface e acessibilidade

Use identidade visual compartilhada e ajuste navegação e densidade a cada canal. Siga a issue #40 para layout, logotipo, cabeçalho e barra inferior fixos, tema por loja com prévia e armazenamento da última configuração válida. Aplique o tema a botões, links e itens selecionados e preserve contraste e estados de erro, sucesso e sincronização com texto ou ícones. Respeite foco visível, teclado, áreas seguras e preferência por movimento reduzido. No PDV, preserve leitura contínua e acesso ao total e pagamento. Teste interfaces responsivas nas dimensões e dispositivos relevantes.

## Banco, segurança e operação

- Valide migrações com dados existentes e banco de teste isolado. Crie nova migração para mudanças em esquemas já implantados. Avalie compatibilidade entre banco e versões da aplicação durante atualização e retorno.
- Mantenha credenciais fora do Git, logs, exemplos e evidências. Use dados sintéticos nos testes. Restrinja exportações, cache offline e dados em dispositivos compartilhados conforme permissões e escopo da loja.
- Use logs estruturados com correlação entre requisição e operação e registro de erros sem dados pessoais desnecessários. Preserve rastreabilidade do PDV à sincronização e à conciliação.
- Para mudanças que afetam recuperação, confira o procedimento de backup criptografado, cópia isolada, alertas e restauração verificável em homologação. Consulte #18 e #31 antes de alterações de implantação ou recuperação.

## Verificação por tipo de mudança

| Mudança | Verificações aplicáveis |
|---|---|
| Regra de negócio ou dados | Caminho principal, permissões por loja, erro, duplicidade, concorrência e migração relevante. |
| PDV, fiado ou financeiro | Venda até o fechamento, baixa parcial, quitação, estorno, timeout, conciliação e operação em outro turno conforme a issue. |
| Offline | Queda, reinício, reconexão, sessão revogada, reenvio e conflito. |
| UI ou periférico | Teclado, leitor, toque, tamanhos suportados, estados de erro e dispositivo real quando necessário. |
| Implantação | Build, migração, verificação após deploy e retorno de versão conforme a issue. |

Antes de concluir, compare a entrega com os critérios da issue e reporte o que ficou sem evidência. Use #32 como referência para homologação integrada do piloto.
