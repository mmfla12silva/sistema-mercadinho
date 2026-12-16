# Plano de trabalho: verificação final da Conciliação (issue #33 / FIN-02)

Origem: duas verificações que ficaram só com teste automatizado no #116: o reprocessamento que concilia uma pendência e a decisão "estornada fora do sistema". As telas já existem; o trabalho é verificar, corrigir o que a análise achar e registrar a evidência.

## 1. Análise

| Fluxo | Regra da API | Situação da tela | Decisão |
|---|---|---|---|
| Reprocessar | Reavalia as pendências contra o PDV atual; uma pendência "sem registro" passa a conciliada quando a venda com a mesma referência aparece (venda lançada depois do extrato). | Botão e mensagem com avaliadas, conciliadas e pendentes existem. | Verificar com a API real: importar extrato antes da venda, lançar a venda, reprocessar. |
| Estornada fora do sistema | `ESTORNADA_EXTERNAMENTE` vale só para transação **sem registro no PDV**; em "valor diferente" a API responde 409 `ACAO_INCOMPATIVEL`. | A tela oferece as duas ações em qualquer pendência, então o gestor pode escolher uma ação que a API recusa. | Corrigir: oferecer "Estornada fora do sistema" só quando a divergência é "sem registro". Teste automatizado e verificação no navegador nos dois casos. |

## 2. Passos

1. Ajustar `ResolverPendencia` para limitar as ações pela divergência, com teste.
2. Verificar no navegador com a pilha isolada: reprocessamento que concilia; estorno externo em pendência sem registro; ação indisponível em pendência de valor diferente.
3. Validar (lint, typecheck Web/Desktop/Mobile, testes, build, `git diff --check`) e abrir PR empilhado sobre o #116.

## 3. Fora do escopo

- Decisões da loja ainda abertas (referência de vencimento do fiado, política do excedente na devolução).

## 4. Resultado (API real, pilha isolada)

- Reprocessamento: extrato importado com 3 pendências (uma delas, TX-55, sem venda no PDV); a venda com a mesma referência foi lançada depois; ao reprocessar, a tela informou "3 avaliadas, 1 conciliada, 2 ainda pendentes" e a TX-55 saiu das pendências.
- Pendência de valor diferente (TX-77, extrato R$ 50,00 contra PDV R$ 45,00): só "Aceitar a divergência" é oferecida, com a explicação.
- Pendência sem registro (TX-66): "Estornada fora do sistema" oferecida e aceita pela API; contadores foram a 1 pendente e 1 resolvida.
