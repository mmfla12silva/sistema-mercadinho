# Registro dos ensaios de virada (OPS-02)

Cada linha é uma execução de `ops/ensaio-virada.ps1` (implantação, falha, retorno e verificação de dados num ambiente
descartável). Tempos em segundos: **retorno automático** é a implantação inteira até o retorno concluído (inclui backup,
espera da falha e retorno); **retorno manual** inclui o backup do estado atual; **restauração** é a do backup
pré-implantação em ambiente isolado. Ensaio local **não** é homologação: só rotule o ambiente como homologação quando o
ensaio rodar nele. O treinamento dos operadores e a simulação de virada com a equipe ficam em
[docs/implantacao.md](../docs/implantacao.md), seção 10.

| Quando | Ambiente | Verificações (passaram/total) | Retorno automático | Retorno manual | Restauração | Resultado |
|---|---|---|---|---|---|---|
| 2026-12-13 04:59 UTC | local (ensaio) | 20/20 | 57 s | 37 s | 6 s | OK |
