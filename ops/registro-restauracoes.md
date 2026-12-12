# Registro de ensaios de restauração

Cada linha é uma restauração real de uma cópia isolada, num PostgreSQL descartável sem rede, com verificação de
integridade e relacionamentos (`ops/ensaio-restauracao.ps1`). **RPO** = do corte de dados do backup até o instante da
perda simulada. **RTO** = da decisão de restaurar até a verificação concluída, sem contar detecção do incidente nem
aprovação humana. Metas propostas para o piloto, a validar com a operação: RPO ≤ 24 h e RTO ≤ 4 h.

Só marque o ambiente como **homologação** quando o ensaio rodar de fato nela. Ensaios locais comprovam o procedimento,
mas não substituem o de homologação exigido pelo card OPS-01.

| Perda simulada | Ambiente | Arquivo restaurado | RPO medido | RTO medido | Verificação | Origem |
|---|---|---|---|---|---|---|
| 2026-12-12 16:03 UTC | local (ensaio) | mercadinho-20261212T160327Z.tar.enc | 3 s | 6 s | OK | backup gerado no ensaio |
