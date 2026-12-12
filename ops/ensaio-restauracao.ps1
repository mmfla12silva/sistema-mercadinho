<#
.SYNOPSIS
  Ensaio de restauração (OPS-01): gera (ou reaproveita) um backup, restaura a CÓPIA ISOLADA num PostgreSQL descartável
  sem rede, verifica integridade e relacionamentos e registra RPO e RTO medidos em ops/registro-restauracoes.md.

.PARAMETER Ambiente
  Rótulo do ambiente onde o ensaio roda (ex.: "homologação"). Padrão: "local (ensaio)". Só rotule como homologação
  quando o ensaio for de fato executado no ambiente de homologação.

.PARAMETER UsarUltimoBackup
  Não gera backup novo; restaura o mais recente da cópia isolada (mede o RPO real contra o backup existente).

.PARAMETER SemRegistro
  Não grava a linha em ops/registro-restauracoes.md (apenas imprime o resultado).

.NOTES
  Requer Docker, o banco do compose em execução e BACKUP_PASSPHRASE (variável de ambiente ou .env).
#>
[CmdletBinding()]
param(
    [string]$Ambiente = 'local (ensaio)',
    [switch]$UsarUltimoBackup,
    [switch]$SemRegistro
)
$ErrorActionPreference = 'Stop'
$raiz = Split-Path -Parent $PSScriptRoot
Set-Location $raiz

# Metas propostas para o piloto, a validar com a operação.
$metaRpoHoras = 24
$metaRtoHoras = 4

function Ler-Env([string]$nome) {
    $v = [Environment]::GetEnvironmentVariable($nome)
    if ($v) { return $v }
    if (Test-Path .env) {
        foreach ($linha in Get-Content .env) {
            if ($linha -match "^\s*$nome\s*=\s*(.*)$") { return $Matches[1].Trim().Trim('"') }
        }
    }
    return $null
}

$frase = Ler-Env 'BACKUP_PASSPHRASE'
if (-not $frase -or $frase.Length -lt 16) { throw 'Defina BACKUP_PASSPHRASE (16+ caracteres) no ambiente ou no .env.' }
$env:BACKUP_PASSPHRASE = $frase

docker compose --profile ops build backup | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Não foi possível construir a imagem de backup.' }
docker compose up -d --wait db | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Não foi possível subir o banco do compose.' }

if (-not $UsarUltimoBackup) {
    Write-Host '1/3 Gerando backup criptografado e cópia isolada...'
    docker compose --profile ops run --rm --no-deps -T --entrypoint sh backup /ops/backup.sh
    if ($LASTEXITCODE -ne 0) { throw 'Backup falhou.' }
}

$statusJson = docker compose --profile ops run --rm --no-deps -T --entrypoint cat backup /backups/ultimo-status.json
$status = $statusJson | ConvertFrom-Json
if ($status.estado -ne 'OK') { throw "Último backup não está OK: $statusJson" }

$volCopia = docker volume ls --filter 'name=mercadinho-backups-copia' --format '{{.Name}}' | Select-Object -First 1
if (-not $volCopia) { throw 'Volume da cópia isolada não encontrado.' }

# Momento da perda simulada: o RPO é o quanto de dados ficaria sem backup nesse instante (corte do backup -> perda).
$tFalha = [DateTime]::UtcNow
$relogio = [Diagnostics.Stopwatch]::StartNew()
Write-Host "2/3 Restaurando $($status.arquivo) em ambiente isolado (sem rede)..."
$saida = docker run --rm --network none `
    -v "${volCopia}:/origem:ro" `
    -e BACKUP_PASSPHRASE `
    --entrypoint sh mercadinho-backup:local /ops/restaurar.sh "/origem/$($status.arquivo)"
$codigo = $LASTEXITCODE
$relogio.Stop()
$linha = $saida | Where-Object { $_ -like 'RESULTADO *' } | Select-Object -Last 1
if (-not $linha) { throw "Restauração sem resultado. Saída:`n$saida" }
$r = $linha.Substring(10) | ConvertFrom-Json

$corte = [DateTime]::Parse($r.corteDados, [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::AdjustToUniversal)
$rpo = $tFalha - $corte
$rto = $relogio.Elapsed

$ok = ($codigo -eq 0 -and $r.estado -eq 'OK')
$dentroRpo = $rpo.TotalHours -le $metaRpoHoras
$dentroRto = $rto.TotalHours -le $metaRtoHoras
Write-Host '3/3 Resultado'
Write-Host ("  Integridade e relacionamentos : {0}" -f $(if ($ok) { 'OK' } else { 'FALHA - ' + $r.problemas }))
Write-Host ("  RPO medido (corte -> perda)   : {0:N0} s  (meta {1} h: {2})" -f $rpo.TotalSeconds, $metaRpoHoras, $(if ($dentroRpo) { 'dentro' } else { 'FORA' }))
Write-Host ("  RTO medido (restauração + verificação): {0:N0} s  (meta {1} h: {2})" -f $rto.TotalSeconds, $metaRtoHoras, $(if ($dentroRto) { 'dentro' } else { 'FORA' }))
Write-Host ("  Esquema v{0}, {1} chaves estrangeiras, checksum {2}" -f $r.versaoEsquema, $r.restricoesFk, $r.checksum)

if (-not $SemRegistro) {
    $registro = Join-Path $PSScriptRoot 'registro-restauracoes.md'
    $quando = $tFalha.ToString('yyyy-MM-dd HH:mm') + ' UTC'
    $resultado = if ($ok) { 'OK' } else { 'FALHA' }
    $origem = if ($UsarUltimoBackup) { 'backup existente' } else { 'backup gerado no ensaio' }
    $nl = '| {0} | {1} | {2} | {3:N0} s | {4:N0} s | {5} | {6} |' -f `
        $quando, $Ambiente, $status.arquivo, $rpo.TotalSeconds, $rto.TotalSeconds, $resultado, $origem
    Add-Content -Path $registro -Value $nl -Encoding utf8
    Write-Host "Registrado em ops/registro-restauracoes.md"
}
if (-not $ok) { exit 1 }
