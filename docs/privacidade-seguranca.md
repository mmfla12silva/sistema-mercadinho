# Privacidade e segurança operacional (SEC-01, issue #38)

Política técnica do piloto para dados pessoais de clientes e operadores. Descreve o que o sistema guarda, por quanto
tempo, como atende o titular, como descarta e como isso é demonstrado. **Os prazos são provisórios** e dependem de
validação do contador e do jurídico da loja (marcados com ⚠). Isto não é parecer jurídico.

## 1. Dados mínimos

| Dado | Titular | Onde fica | Por quê | Quem vê |
|---|---|---|---|---|
| Nome e documento (CPF/CNPJ) | Cliente | `cliente` | Identificar o devedor do fiado e evitar duplicidade | Documento completo: `CLIENTE_GERENCIAR`. Demais perfis: documento mascarado (`***.***.***-25`) |
| Telefone e e-mail (opcionais) | Cliente | `cliente` | Contato de cobrança | Só `CLIENTE_GERENCIAR` |
| Vendas e títulos de fiado ligados ao cliente | Cliente | `venda`, `conta_receber` | Saldo, bloqueio e conciliação | `CLIENTE_GERENCIAR` ou `FINANCEIRO_CONSULTAR` (consulta auditada) |
| Nome, e-mail e hash de senha | Operador | `usuario` | Acesso e rastreabilidade | Administração da loja; a senha nunca é exibida |
| Token de sessão (só o hash) | Operador | `sessao` | Sessão revogável | Ninguém |
| Trilha de ações (operador, loja, ação, alvo, requisição) | Operador | `auditoria` (imutável) | Rastreabilidade | `AUDITORIA_CONSULTAR` |

O cadastro de cliente exige apenas nome e documento válido. Não se coleta data de nascimento, endereço, foto nem
qualquer dado além do que o fiado e a cobrança precisam. **A auditoria não guarda nome, telefone, e-mail nem documento
inteiro** (só o documento mascarado), porque é imutável e não poderia ser anonimizada depois.

## 2. Retenção

Parâmetros em `application.yml` (variáveis `PRIVACIDADE_*`), por loja:

| Dado | Regra | Padrão ⚠ |
|---|---|---|
| Sessões vencidas ou revogadas | Apagadas pelo descarte agendado diário (03:30) | 30 dias após vencer |
| Cliente sem venda nem alteração, sem fiado em aberto | Elegível à anonimização; o administrador decide e executa | 60 meses |
| Vendas, títulos, caixa, estoque e fiscal | **Não** são apagados pela API: seguem o prazo legal e contábil da loja | A definir com o contador |
| Auditoria | Imutável; retida conforme a política da loja (sem dados pessoais do cliente) | A definir |
| Backups | Retenção de 14 dias (primário) e 30 (cópia isolada), ver [runbook](../ops/RUNBOOK-RECUPERACAO.md) | Revisar contra a LGPD |

Backups contêm os dados pessoais do momento em que foram feitos. Uma anonimização feita depois **não os altera**.
Ao restaurar um backup, reaplique as anonimizações posteriores ao corte, a partir do registro de solicitações da loja
mantido fora do banco (a tabela `solicitacao_titular` volta junto com o backup e não as contém).

## 3. Solicitações do titular

Fluxo na API (`/api/v1/lojas/{lojaId}/privacidade`, Swagger em `/swagger-ui.html`):

1. **Registrar** (`POST /solicitacoes`, quem tem `CLIENTE_GERENCIAR` ou `PRIVACIDADE_GERENCIAR`): tipo `ACESSO`,
   `CORRECAO` ou `ANONIMIZACAO`, com prazo de resposta (15 dias corridos ⚠). Não repita documento ou contato na descrição.
2. **Acesso**: `GET /clientes/{id}/dados-titular` (só `PRIVACIDADE_GERENCIAR`) devolve cadastro completo, vendas e
   títulos, sem cache e com auditoria.
3. **Correção**: `PUT /clientes/{id}` (existente), auditado sem repetir os valores.
4. **Anonimização**: `POST /solicitacoes/{id}/resolver` com `ATENDIDA` remove nome, documento, telefone e e-mail e
   inativa o cadastro. Vendas e títulos continuam ligados a um registro que não identifica mais ninguém. Com **fiado em
   aberto** a API responde `409 CLIENTE_COM_FIADO_ABERTO` e nada muda; a loja pode `NEGADA` com justificativa.
5. Toda resolução exige justificativa e fica auditada (quem, loja, tipo, decisão).

`PRIVACIDADE_GERENCIAR` é só do Administrador por padrão.

## 4. Descarte seguro

- `POST /privacidade/descarte` **simula por padrão** e informa o que seria apagado. `simular=false` apaga as sessões
  vencidas; `anonimizarClientes=true` também anonimiza os clientes elegíveis. Executar é auditado.
- O descarte agendado só apaga sessões e nunca anonimiza clientes.
- Dados no aparelho: ver seção 6. Equipamento descartado ou devolvido: apague o perfil do navegador ou do app e revogue
  o acesso do operador (`USUARIO_GERENCIAR`).

## 5. Isolamento por loja, revogação e exportações

- Toda rota por loja valida na API a loja da sessão e a permissão. `IsolamentoPorLojaIntegracaoTest` varre **todas** as
  rotas `/api/v1/lojas/{lojaId}/…`: sem sessão respondem 401; com a sessão de um administrador de outra loja nenhuma
  responde sucesso, 404 ou erro de servidor. Uma rota nova sem a checagem quebra o teste.
- Revogar acesso ou mudar permissões vale na hora (a API reconfere sessão, vínculo e perfil a cada requisição;
  `AcessoIntegracaoTest`). Com a sessão revogada a fila não envia até nova entrada; ao encerrá-la, o token e os caches saem do aparelho.
- Exportações (CSV de relatórios) exigem `RELATORIO_CONSULTAR`, saem sem cache e são auditadas (quem, relatório, período).
  Os CSVs são agregados e não trazem dados pessoais de clientes. A exportação de dados do titular é a da seção 3.

## 6. Dispositivos compartilhados e cache offline

Tudo o que o aparelho guarda fica sob chave de **loja e usuário**. Além disso (Web/PWA e Mobile):

- **Sair, trocar de operador ou sessão expirada**: o aparelho apaga catálogo, promoções, política de contingência, turno e
  rascunhos do usuário. Só a fila com **pendências de envio** permanece, para não perder venda ou contagem; ela é isolada
  e só é enviada quando o dono entrar de novo (a API revalida a sessão). Fila sem pendências é apagada.
- **Entrar**: o que sobrou de outros usuários ou lojas (por exemplo, janela fechada sem sair) é apagado; as pendências
  deles continuam guardadas só para eles.
- Desktop: o token fica no cofre cifrado do sistema e é apagado ao sair ou quando a API o recusa (401).
- Web/PWA: a sessão fica só na aba (`sessionStorage`), para sobreviver ao F5; fechar a aba, sair ou um 401 da API a apagam. Não vai para o `localStorage` nem é compartilhada entre abas. A API revalida o token a cada reabertura.
- Pendência de outro operador não é exibida nem enviada pelo usuário seguinte.

Limite conhecido: o navegador não cifra IndexedDB em repouso. Em aparelho compartilhado, use perfil de navegador por
operador ou o Desktop. As pendências de quem não voltou ficam no aparelho até ele entrar; defina com a loja quem as
resolve (descartar exige decisão consciente, ver #30).

## 7. Logs e suporte

- O log de acesso registra método, rota, status e duração. **Nunca** query string, corpo nem cabeçalhos. Documentos que
  aparecem na rota (`/clientes/documento/{cpf}` ou qualquer segmento de 11 ou mais dígitos) saem como `***`.
- `GET /privacidade/suporte` (`PRIVACIDADE_GERENCIAR` ou `AUDITORIA_CONSULTAR`) entrega o diagnóstico ao suporte: versão do
  esquema, contagens, solicitações vencidas e retenção vigente. Sem nome, documento, contato, e-mail, token nem
  identificador de pessoa. Anexe esse relatório, e não dumps ou logs brutos, aos chamados.
- Credenciais ficam fora do Git, dos logs e das evidências (regra do projeto).

## 8. Demonstração em homologação

`./ops/ensaio-privacidade.ps1 -Url <homologação> -PermitirNaoLocal -Ambiente 'homologação'` cria um cliente sintético e
demonstra: cadastro mínimo, solicitação com prazo, exportação sem cache, recusa sem sessão, resolução com
justificativa, descarte simulado, anonimização, documento não encontrado depois, auditoria e suporte sem dados
pessoais. Registra a linha em [ops/registro-privacidade.md](../ops/registro-privacidade.md). Complementos manuais
(sem automação possível aqui):

| # | Verificação manual | Como |
|---|---|---|
| 1 | Troca de usuário no mesmo aparelho (Web e Mobile) | Entrar como A, gerar pendência offline, sair, entrar como B: B não vê catálogo, fila nem rascunho de A |
| 2 | Operador de outra loja | Com a sessão da loja B, abrir por URL o recurso de A: 403/404 |
| 3 | Revogação com o aparelho offline | Revogar A, reconectar: a fila não envia e o aviso de sessão aparece |
| 4 | Retenção | Executar o descarte com `simular=false` na homologação e conferir o resultado com o responsável |

## 9. Pendências e decisões da loja

- Validar com contador e jurídico os prazos (retenção fiscal e contábil, sessões, inatividade e resposta ao titular) e
  o encarregado de dados da loja ⚠.
- Aviso de privacidade e base legal do tratamento (texto jurídico) para o cliente do fiado.
- Registro de solicitações fora do banco para reaplicar anonimizações após restauração (seção 2).
- Registros de auditoria anteriores a esta entrega, criados com o nome do cliente no detalhe, não podem ser alterados
  (tabela imutável); em produção ainda não há dados reais, então o piloto começa limpo.
- ~~Telas de atendimento de solicitações e de exportação~~: entregues no item **Privacidade** do menu (Sistema), com
  solicitações, dados do titular, descarte (simulação e execução) e diagnóstico do suporte. Plano e verificação em
  `docs/plano-tela-privacidade.md`.
- Exportação/anonimização de dados de operadores (`usuario`): hoje a revogação inativa o vínculo, mas o cadastro do
  operador não é anonimizado; decidir o tratamento com a loja.
