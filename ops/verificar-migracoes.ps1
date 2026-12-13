<#
.SYNOPSIS
  Guarda de compatibilidade das migrações Flyway (OPS-02): protege o retorno de versão.

.DESCRIPTION
  O retorno volta só a aplicação, nunca o banco (Flyway anda só para frente). Para a versão anterior continuar rodando
  sobre o esquema novo, cada versão só pode ACRESCENTAR (expandir): tabelas, colunas opcionais, índices.
  Este roteiro compara as migrações do ramo com a base e falha quando:
    - uma migração já publicada na base foi alterada ou removida (muda o checksum e trava a implantação);
    - uma migração nova remove, renomeia ou restringe estrutura que a versão anterior usa (DROP, RENAME, ALTER ... TYPE,
      SET NOT NULL, ADD COLUMN ... NOT NULL sem DEFAULT), sem a marca "-- retorno-compativel: <motivo>" no arquivo.
  A marca é uma decisão revisável: ela registra por que a mudança é segura para o retorno (por exemplo, a coluna já
  não é lida pela versão anterior, na segunda etapa de um expandir/contrair).

.PARAMETER Base
  Referência da base de comparação. Padrão: origin/main.
#>
[CmdletBinding()]
param([string]$Base = 'origin/main')
$ErrorActionPreference = 'Stop'
$dir = 'apps/api/src/main/resources/db/migration'
Set-Location (Split-Path -Parent $PSScriptRoot)

$publicadasAlteradas = @(git diff --name-only --diff-filter=MDR "$Base...HEAD" -- $dir)
$novas = @(git diff --name-only --diff-filter=A "$Base...HEAD" -- $dir)
$problemas = New-Object System.Collections.Generic.List[string]

foreach ($f in $publicadasAlteradas) { $problemas.Add("$f já está na base e foi alterado, renomeado ou removido: crie uma migração nova.") }

$padroes = @(
    @{ Regra = 'DROP de estrutura'; Regex = '(?im)^\s*drop\s+(table|column|index|constraint|view|type)\b|\balter\s+table\b[^;]*\bdrop\s+(column|constraint)\b' },
    @{ Regra = 'renomeação'; Regex = '(?im)\brename\s+(to|column|constraint)\b' },
    @{ Regra = 'mudança de tipo'; Regex = '(?im)\balter\s+column\b[^;]*\b(set\s+data\s+)?type\b' },
    @{ Regra = 'SET NOT NULL em coluna existente'; Regex = '(?im)\balter\s+column\b[^;]*\bset\s+not\s+null\b' },
    @{ Regra = 'ADD COLUMN NOT NULL sem DEFAULT'; Regex = '(?im)\badd\s+column\b(?![^;]*\bdefault\b)[^;]*\bnot\s+null\b' }
)
foreach ($f in $novas) {
    $texto = Get-Content -Raw -Path $f
    if ($texto -match '(?im)^\s*--\s*retorno-compativel:\s*\S') { continue }
    foreach ($p in $padroes) {
        if ($texto -match $p.Regex) { $problemas.Add("$f contém $($p.Regra); se for seguro para o retorno, justifique com '-- retorno-compativel: <motivo>'.") }
    }
}

Write-Host ("Migrações novas: {0}; publicadas alteradas: {1}." -f $novas.Count, $publicadasAlteradas.Count)
if ($problemas.Count) { $problemas | ForEach-Object { Write-Host "[FALHA] $_" -ForegroundColor Red }; exit 1 }
Write-Host '[OK]    Migrações compatíveis com o retorno de versão.' -ForegroundColor Green
