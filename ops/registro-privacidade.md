# Registro de ensaios de privacidade e descarte

Cada linha é uma execução de `ops/ensaio-privacidade.ps1` contra uma API real: solicitação de titular, exportação,
anonimização, descarte simulado, auditoria e diagnóstico sem dados pessoais (SEC-01).

Só marque o ambiente como **homologação** quando o ensaio rodar de fato nela. Ensaio local comprova o procedimento, mas
não substitui o de homologação exigido pelo card SEC-01.

| Quando | Ambiente | Verificações | Resultado |
|---|---|---|---|
| 2026-12-13 19:39 UTC | local (ensaio) | 12/12 | OK |
| 2026-12-17 04:40 UTC | desenvolvimento (pilha Docker isolada, 3 lojas) | 22/22 | OK |
