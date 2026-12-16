# Plano de trabalho: tela de aprovação de ajustes de estoque (fase 3)

## 1. Análise

- **API** (`/estoque/ajustes`, já existente): listar com filtro de status (PENDENTE, APROVADO, REJEITADO, SEM_DIVERGENCIA), aprovar e rejeitar. Leitura: ESTOQUE_MOVIMENTAR, CONTAGEM_REGISTRAR, CATALOGO_GERENCIAR, AJUSTE_APROVAR ou RELATORIO_CONSULTAR. Decidir: AJUSTE_APROVAR.
- **Regras na decisão:** aprovar lança o movimento e soma a **variação** ao **saldo atual** (não ao saldo do registro); rejeitar exige motivo de 3 a 200 caracteres e não mexe no saldo; ajuste acima da alçada da loja exige ALCADA_SUPERIOR (403 `ALCADA_SUPERIOR_NECESSARIA`); saldo negativo pode ser barrado (409 `SALDO_INSUFICIENTE`); decidir de novo é idempotente na mesma decisão e conflita na oposta; contagem sem divergência não tem o que aprovar.
- **Contrato:** o ajuste traz produto, tipo, saldo do sistema no registro, variação, saldo atual, motivo, solicitante (só o id), datas e decisão. Não traz se exige alçada superior; a tela mostra o erro da API.
- **Lacuna:** não existe tela de decisão. A tela de Contagem só registra.

## 2. Decisão

Nova área **Ajustes** (menu Gestão), exige conexão.
- Lista com filtro de situação (padrão: pendentes), cartão com produto, tipo, saldo no registro, saldo atual (destacado se mudou), variação com sinal, motivo e data.
- Pendente com AJUSTE_APROVAR: **Aprovar** (mostra antes o efeito: saldo atual → saldo depois, com aviso de saldo negativo) e **Rejeitar** (motivo obrigatório).
- Quem só consulta vê a lista sem botões de decisão.
- Erros da API (alçada, saldo, conflito) aparecem na tela e a lista é recarregada.

## 3. Passos

1. `estoque/AprovacaoAjustes.tsx` e testes.
2. Ligar em `App.tsx` (aba, menu, permissões, serviço).
3. Validar: lint, typecheck (Web, Desktop, Mobile), testes, build, `git diff --check`.
4. Verificar no navegador com a pilha isolada: contagem com divergência, aprovação, rejeição, perfil sem AJUSTE_APROVAR.
5. PR empilhado sobre o #117.

## 4. Fora do escopo

- Nome do solicitante (a API devolve só o id).
- Indicar antes da decisão que o ajuste exige alçada superior (exigiria mudança de contrato).

## 5. Resultado da verificação (API real, pilha isolada)

- Três ajustes pendentes (ajuste +5, perda -2, contagem 7 contra saldo 10) listados com variação, saldo no registro, saldo atual e o efeito da aprovação.
- Aprovação da contagem (saldo 10 para 7) e do ajuste +5 (10 para 15).
- Depois da entrada, a perda pendente mostrou "O saldo mudou desde o registro" e o efeito recalculado (15 para 13).
- Rejeição da perda com motivo: ajuste rejeitado, saldo intacto, lista de pendentes vazia.
- Perfil só com RELATORIO_CONSULTAR enxerga a área Ajustes (lista vazia, pois todos já estavam decididos). Os botões ausentes para esse perfil estão cobertos só por teste automatizado.
- Não verificado no navegador: erro de alçada superior e de saldo negativo (teste automatizado com erro simulado).
- Um teste automatizado pegou um defeito: a recarga da lista após a decisão apagava a mensagem de erro; corrigido.
