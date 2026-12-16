# Plano de trabalho: pendências do PR #115 e tela de Conciliação (issues #33 e FIN-02)

Origem: lista de pendências deixada na entrega do #115.

## 1. Análise

| Pendência | Causa | Decisão |
|---|---|---|
| Nome do cliente aparece como "Cliente" para o perfil só de consulta, com 403 no console | O cadastro de clientes exige CLIENTE_CADASTRAR, CLIENTE_GERENCIAR ou PDV_OPERAR. O perfil de consulta financeira não tem nenhuma delas. A API de contas a receber devolve só o `clienteId`. | Na Web, buscar o nome apenas quando o perfil pode ler o cadastro. Sem essa permissão, mostrar "Cliente cadastrado" sem chamar a API. Incluir o nome na resposta da API fica como alternativa futura (mudança de contrato). |
| Crédito parcelado e baixa por conciliação com valor menor que o líquido sem verificação no navegador | Só havia teste automatizado. | Verificar com a API real: título de crédito em 3 parcelas e recebimento parcial vinculado a transação conciliada. |
| Importar extrato e resolver pendências da conciliação sem tela | A API existe (`/conciliacao`): importar CSV, reprocessar, listar transações, resumo, resolver com ação e motivo. | Nova área **Conciliação** (grupo Gestão). |

## 2. Tela de Conciliação

- **Permissões:** ver com CONCILIACAO_GERENCIAR ou RELATORIO_CONSULTAR; importar, reprocessar e resolver só com CONCILIACAO_GERENCIAR (a API valida).
- **Resumo do período** (padrão: mês atual): bruto, taxas, estornos, recebimento líquido, conciliadas, pendentes e resolvidas; totais por meio.
- **Importar extrato:** adquirente, nome opcional e o CSV (arquivo ou texto colado). Mostra linhas, conciliadas, pendentes, ignoradas, referências conflitantes e aviso de arquivo repetido.
- **Reprocessar** pendências contra o PDV atual.
- **Transações:** filtro por situação e meio; pendência mostra o tipo (sem registro ou valor diferente) e o valor do sistema; **resolver** com ação (aceitar divergência ou estornada externamente) e motivo.
- **Atenção:** pagamentos do PDV sem retorno no extrato e tentativas de cartão ainda sem desfecho.
- Exige conexão. Chaves de idempotência não se aplicam (a API trata o reenvio do mesmo conteúdo).

## 3. Passos

1. Ajustar a busca do nome do cliente (App e tela) e cobrir com teste.
2. Criar `financeiro/Conciliacao.tsx` e seus testes; ligar em `App.tsx` (aba, menu, permissões).
3. Validar: lint, typecheck (Web, Desktop, Mobile), testes, build, `git diff --check`.
4. Verificar no navegador com a pilha isolada: crédito parcelado, conciliação parcial, importação, pendências, resolução, perfil de consulta.
5. PR empilhado sobre o #115.

## 4. Fora do escopo

- Incluir o nome do cliente na API de contas a receber.
- Integração automática com adquirentes (hoje só importação de arquivo).

## 5. Resultado da verificação (API real, pilha isolada)

- Importação do extrato por arquivo CSV: 3 linhas, 1 conciliada e 2 pendentes; resumo e totais por meio corretos.
- Pendências mostradas com o tipo (valor diferente do PDV, sem registro no PDV); resolução de uma delas com decisão e motivo.
- Pagamentos do PDV sem retorno no extrato listados.
- Título de crédito em 3 parcelas: R$ 29,00 cada, vencimentos mensais, taxa total de R$ 3,00 (líquido R$ 87,00).
- Recebimento da parcela 1 em cartão de crédito vinculado à transação conciliada de R$ 87,00, com valor de R$ 29,00 (menor que o líquido): aceito, saldo do título R$ 58,00.
- Perfil de consulta: a lista de títulos mostra "Cliente cadastrado" sem chamar o cadastro de clientes (sem 403); a Conciliação abre só para leitura, sem importar, reprocessar nem resolver.
- Não verificado no navegador: reprocessamento com pendência que passa a conciliar, e a decisão "estornada fora do sistema" (só teste automatizado).
