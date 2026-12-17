# Plano: tela de saldos de abertura (MIG-02, issue #39)

## 1. Situação

A API da #39 está mesclada (PR #77): simulação, importação idempotente, consulta de cargas, lista de segregados e
conciliação por tipo, pessoa e vencimento, com total de controle (422 se não fecha). O PR registrou "sem tela de
importação". Hoje quem migra a caderneta depende de chamar a API na mão. Esta entrega é a **tela**, para o operador
financeiro simular, conferir e importar a planilha antes da virada.

Continua fora (depende da loja e dos dados reais): ensaio com a caderneta da loja (DISC-01, #1), referência do
vencimento (#24, #33) e cliente sem CPF/CNPJ (segregado). Por isso o PR usa `Refs #39`.

## 2. Escopo

Item **Saldos de abertura** no menu (grupo Gestão), só online, com:

1. **Nova carga**: data de corte (não futura), origem dos dados (3 a 120 caracteres), planilha CSV (arquivo ou colado),
   totais de controle opcionais (a receber, a pagar, crédito). O cabeçalho é reconhecido pelos sinônimos da API;
   o mapeamento explícito de colunas fica para quando houver planilha que precise dele.
   - **Simular** (não grava nada): resumo (linhas, importáveis, registradas, já existentes, segregadas, com erro),
     conciliação por tipo com diferença contra o controle, divergências e pendências, e as linhas com problema.
   - **Importar**: só depois de simular a mesma planilha; fica bloqueado se ela mudou desde a simulação ou se a simulação
     já aponta divergência do total de controle. Pede confirmação
     quando há linhas segregadas ou com erro. A chave da carga é reaproveitada no reenvio do mesmo conteúdo, então
     repetir não duplica título. Avisa que o valor importado não vira receita nem despesa do período.
2. **Cargas anteriores**: lista com contagens e detalhe da carga (itens e conciliação contra o financeiro).
3. **Segregados**: linhas que aguardam revisão (sem cliente ou fornecedor, valor divergente).

Permissões (a API decide): simular e importar com `FINANCEIRO_GERENCIAR`; consultar também com `FINANCEIRO_CONSULTAR`.
Quem só consulta vê cargas e segregados, sem o formulário.

## 3. Mudanças

- `apps/web/src/migracao/SaldosAbertura.tsx` e `SaldosAbertura.test.tsx`.
- `apps/web/src/App.tsx`: aba `abertura`, permissões e serviço (`clienteSaldosAbertura`, que já existe).
- Sem mudança de API nem de contrato.

## 4. Verificação prevista

- `lint`, `typecheck` (Web, Desktop, Mobile), testes e `build` do Web, `git diff --check`.
- Navegador com a API real em pilha isolada e dados sintéticos: simular com divergência de controle, simular com
  segregado, importar, reenviar o mesmo conteúdo (sem duplicar), ver a carga conciliada com o financeiro e o saldo no
  fiado do cliente; perfil só de consulta sem o formulário.

## 5. Resultado da verificação

Navegador com a API real (pilha isolada, dados sintéticos, administrador de teste), planilha de 4 linhas: dois clientes
cadastrados (saldos de R$ 60,00 e R$ 30,00), uma dívida sem documento e uma parcela já quitada.

- **Simulação com total de controle errado** (R$ 999,00 contra R$ 140,00): mostra a divergência de R$ 859,00 e a tela
  **bloqueia a importação** até corrigir.
- **Linha sem documento do cliente**: aparece segregada, com a orientação da API, e não vira título.
- **Importação** com o controle certo (R$ 140,00): 2 títulos, 1 só registrado, 1 segregado; a importação pediu
  confirmação por causa da linha segregada.
- **Reenvio do mesmo conteúdo**: devolveu a carga original; no banco continuam 2 títulos (R$ 90,00) e 1 carga.
- **Cargas anteriores**: a conciliação contra o financeiro fecha (planilha R$ 140,00; a importar R$ 90,00; segregado
  R$ 50,00; no financeiro R$ 90,00; diferença zero) e lista os itens por situação.
- **Primeira venda após a virada**: com o saldo importado, a venda identificada para a cliente foi recusada
  (`CLIENTE_BLOQUEADO_FIADO`, saldo de R$ 60,00); a venda sem cliente identificado passou.

Sem evidência no navegador: envio por arquivo no navegador (só pela área de texto; a leitura do arquivo tem teste de tela), contas a
pagar e crédito de fornecedor (só fiado foi exercitado; a API tem teste), perfil só de consulta (teste de tela) e a
caderneta real da loja. Seguem fora do código: ensaio com os dados reais (DISC-01, #1), referência do vencimento (#24,
#33) e cliente sem CPF/CNPJ.

## 6. Verificação dos itens que ficaram sem evidência

Navegador com a API real (pilha isolada, dados sintéticos), com uma planilha parecida com uma caderneta de papel
digitada: arquivo com BOM, separador `;`, cabeçalhos "Natureza, Nome, CPF/CNPJ, Nota, Vencimento, Valor Total, Valor
Pago, Saldo em Aberto", datas dd/mm/aaaa, milhar com ponto, documentos com pontuação e tipo "Crédito" com acento.

- **Envio por arquivo**: o arquivo foi lido, o texto apareceu na área da planilha e a simulação reconheceu as colunas, as
  datas, os valores e os tipos sem mapeamento explícito. Os totais de controle (a receber R$ 1.030,00, a pagar
  R$ 900,00, crédito R$ 120,00) fecharam.
- **Contas a pagar**: a obrigação com fornecedor cadastrado virou conta (R$ 800,00); a de fornecedor sem cadastro ficou
  segregada, com a orientação de cadastrar e reenviar. **Defeito achado**: a conta importada tem origem `ABERTURA`, que o
  contrato e a tela de contas a pagar não conheciam; o cartão aparecia com a origem em branco e não havia filtro.
  Corrigido (`OrigemContaPagar` ganhou `ABERTURA`, rótulo "Saldo de abertura" e opção no filtro), com teste.
- **Crédito de fornecedor**: só registrado, sem virar conta (R$ 0,00 a importar), como a regra pede.
- **Perfil só de consulta** (`FINANCEIRO_CONSULTAR`): vê Saldos de abertura sem a aba "Nova carga", lista as cargas e abre a
  conciliação; simular e importar na API respondem 403.
- **Reenvio corrigido**: depois de cadastrar o fornecedor e completar o documento na planilha, o reenvio importou só a
  linha nova (5 já existentes) e não duplicou títulos.

Sem evidência: a caderneta real da loja (o ensaio com os dados reais segue pendente, DISC-01, #1).
