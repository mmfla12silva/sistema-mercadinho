# Plano de trabalho: pendências da tela de ajustes (solicitante e alçada)

Origem: pendências do PR da tela de aprovação de ajustes de estoque.

## Critérios de aceite

1. A lista mostra o **nome** de quem pediu o ajuste (a API devolvia só o id).
2. A API informa se o ajuste **exige alçada superior** (regra gravada no registro) e a tela mostra isso **antes** da decisão.
3. Sem ALCADA_SUPERIOR, o botão Aprovar fica desabilitado nesses ajustes, com explicação; Rejeitar continua disponível. Com a permissão, aprova normalmente.
4. A API continua sendo a autoridade (403 `ALCADA_SUPERIOR_NECESSARIA`); erros de saldo negativo e alçada aparecem na tela.
5. Verificar no navegador: alçada superior, saldo negativo e perfil sem AJUSTE_APROVAR.

## Mudanças

- API: `Ajuste` passa a devolver `solicitanteNome` (junção com `usuario`) e `exigeAlcadaSuperior`. Campos novos e aditivos, sem migração.
- Contrato: `AjusteEstoque.solicitanteNome?` e `exigeAlcadaSuperior?` (opcionais, compatível com clientes antigos).
- Web: `AprovacaoAjustes` recebe `podeAlcadaSuperior`; etiqueta, dica e botão conforme acima.

## Verificação (API real, pilha isolada, saldo negativo proibido por configuração)

- Gerente sem alçada: lista com "por Maria Estoquista"; dois ajustes acima da alçada (R$ 50) com Aprovar desabilitado e Rejeitar ativo; o ajuste dentro da alçada foi aprovado.
- Administrador (com alçada superior): Aprovar liberado; a perda que deixaria o saldo negativo retornou 409 e a mensagem da API ficou na tela.
- Chamada direta da API pelo gerente sem alçada: 403 `ALCADA_SUPERIOR_NECESSARIA`.
- Perfil só de consulta com ajuste pendente: coberto por teste automatizado (sem botões de decisão).
- Observação (fora do escopo): o primeiro login de um perfil sem acesso ao PDV cai na aba Contagem e mostra "não pode registrar contagens" até abrir Ajustes.
