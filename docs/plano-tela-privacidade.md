# Plano: tela de privacidade (SEC-01, issue #38)

## 1. Situação

A API da #38 está mesclada (PR #76): solicitações do titular, exportação `dados-titular`, descarte por retenção,
diagnóstico de suporte e a permissão `PRIVACIDADE_GERENCIAR`. O isolamento por loja, o apagamento de cache ao trocar de
usuário e a máscara de logs também. A seção 9 de `docs/privacidade-seguranca.md` lista o que falta, e a primeira
pendência é a **interface** de atendimento das solicitações e da exportação. É isso que este PR entrega.

Continua fora (depende da loja, do jurídico ou de aparelho real, não de código): prazos (15 dias, 30 dias de sessão,
60 meses), aviso de privacidade, encarregado de dados, tratamento de dados de operadores e ensaio em homologação.
Por isso o PR usa `Refs #38`, sem `Closes`.

## 2. Escopo

Item **Privacidade** no menu (grupo Sistema), só online, com três blocos:

1. **Solicitações do titular**
   - Lista com filtro de situação (Abertas, Atendidas, Negadas, Todas), prazo e aviso de vencida.
   - Registrar: cliente (busca por nome ou documento, incluindo inativos), tipo (Acesso, Correção, Anonimização) e
     descrição de até 300 caracteres, com o aviso de não repetir documento ou contato.
   - Resolver: Atender ou Negar, com justificativa obrigatória (até 300). Atender uma anonimização pede confirmação
     explícita (é irreversível) e mostra o erro `CLIENTE_COM_FIADO_ABERTO` da API sem alterar nada.
   - Exportar dados do titular (acesso): mostra o resumo (vendas, títulos) e permite baixar o JSON. A resposta fica só
     na memória da tela e some ao sair do bloco ou trocar de cliente; nada vai para armazenamento local.
2. **Descarte por retenção**: simulação (padrão) com o que seria apagado; execução só com confirmação e, para
   anonimizar clientes, uma marcação própria. Resultado exibido.
3. **Suporte**: diagnóstico sem dados pessoais (versão do esquema, contagens, retenção vigente).

Permissões (a API decide; a tela só esconde): registrar e listar com `CLIENTE_GERENCIAR` ou `PRIVACIDADE_GERENCIAR`;
resolver, exportar e descartar com `PRIVACIDADE_GERENCIAR`; suporte com `PRIVACIDADE_GERENCIAR` ou
`AUDITORIA_CONSULTAR`. O item de menu aparece para quem tem qualquer uma delas.

## 3. Mudanças

- `packages/contracts`: `Permissao` ganha `PRIVACIDADE_GERENCIAR`; tipos e `clientePrivacidade(lojaId, token)`.
- `apps/web/src/privacidade/Privacidade.tsx` e `Privacidade.test.tsx`.
- `apps/web/src/App.tsx`: aba `privacidade`, permissões e serviço.
- `docs/privacidade-seguranca.md`: seção 9 atualizada.

## 4. Verificação prevista

- `lint`, `typecheck` (Web, Desktop, Mobile), testes e `build` do Web, `git diff --check`.
- Navegador com a API real em pilha isolada e dados sintéticos: registrar acesso, exportar, registrar e atender
  anonimização (cliente sem fiado), recusa com fiado em aberto, simular descarte e ler o diagnóstico; perfil sem
  `PRIVACIDADE_GERENCIAR` sem o item de menu.

## 5. Resultado da verificação

Navegador com a API real (pilha isolada, dados sintéticos, administrador de teste):

- Registrar pedido de **acesso** (Maria) e duas **anonimizações** (João, com fiado de R$ 30,00 em aberto, e Ana, sem
  fiado): três solicitações abertas, com prazo de 15 dias.
- **Dados do titular** de Maria: cadastro completo e resumo do histórico; a exportação ficou na auditoria
  (`DADOS_TITULAR_EXPORTADOS`).
- **João, atender anonimização**: a API recusou (`CLIENTE_COM_FIADO_ABERTO`), a janela ficou aberta com a mensagem e o
  cadastro continuou intacto; depois a solicitação foi **negada** com justificativa.
- **Ana, atender anonimização**: solicitação atendida e cadastro anonimizado (conferido no banco).
- Filtro **Todas** mostra as três com situação, prazo e justificativa.
- **Descarte**: a simulação informa o que seria apagado e não altera nada; executar pede confirmação.
- **Suporte**: diagnóstico com contagens, retenção e ações de auditoria das últimas 24 h, sem dado pessoal.

Sem evidência no navegador: perfil sem `PRIVACIDADE_GERENCIAR` (coberto por teste de tela e de API), execução real do
descarte (só a simulação foi rodada, porque não havia sessão vencida), download do arquivo JSON (coberto por teste) e
aparelho real. Seguem fora do código: prazos, aviso de privacidade, encarregado de dados e homologação com a loja.
