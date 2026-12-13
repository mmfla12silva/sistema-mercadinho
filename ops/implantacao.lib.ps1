# Funções compartilhadas de implantação e retorno (OPS-02). Carregue com: . "$PSScriptRoot/implantacao.lib.ps1"
# Compatível com Windows PowerShell 5.1 e PowerShell 7. Não imprime nem grava segredos.

$script:Raiz = Split-Path -Parent $PSScriptRoot
$script:DirEstado = Join-Path $PSScriptRoot '.implantacao'

# Tabelas de negócio cuja contagem não pode diminuir numa implantação ou num retorno. Auditoria e sessões ficam de fora:
# crescem só por usar o sistema, mas nunca devem encolher; a regra "nunca diminui" vale para todas as listadas.
$script:TabelasPreservadas = @(
    'produto', 'estoque_movimento', 'estoque_saldo', 'recebimento', 'ajuste_estoque', 'carga_inicial',
    'turno_caixa', 'caixa_movimento', 'fechamento_turno',
    'venda', 'venda_item', 'venda_pagamento', 'venda_devolucao', 'fiscal_documento', 'auditoria'
)

function Escrever-Passo([string]$Mensagem) { Write-Host ("==> {0}" -f $Mensagem) -ForegroundColor Cyan }
function Escrever-Ok([string]$Mensagem) { Write-Host ("[OK]    {0}" -f $Mensagem) -ForegroundColor Green }
function Escrever-Falha([string]$Mensagem) { Write-Host ("[FALHA] {0}" -f $Mensagem) -ForegroundColor Red }

function Ler-Env([string]$Nome) {
    $v = [Environment]::GetEnvironmentVariable($Nome)
    if ($v) { return $v }
    $arq = Join-Path $script:Raiz '.env'
    if (Test-Path $arq) {
        foreach ($linha in Get-Content $arq) {
            if ($linha -match "^\s*$Nome\s*=\s*(.*)$") { return $Matches[1].Trim().Trim('"') }
        }
    }
    return $null
}

# Executa `docker compose` no repositório com o projeto e os arquivos escolhidos. Devolve a saída; $LASTEXITCODE vale.
function Invoke-Compose([string]$Projeto, [string[]]$Arquivos, [string[]]$Argumentos) {
    $a = @('compose')
    if ($Projeto) { $a += @('-p', $Projeto) }
    $a += @('-f', (Join-Path $script:Raiz 'docker-compose.yml'))
    foreach ($f in $Arquivos) { if ($f) { $a += @('-f', $f) } }
    $a += $Argumentos
    # Stderr do docker (progresso) não é erro: no Windows PowerShell 5.1, 2>&1 com Stop viraria exceção.
    $ErrorActionPreference = 'Continue'
    Push-Location $script:Raiz
    try { return (& docker @a 2>&1) } finally { Pop-Location }
}

function Obter-Saude([string]$Url) {
    try {
        $r = Invoke-WebRequest -Uri "$Url/api/v1/saude" -UseBasicParsing -TimeoutSec 5 -ErrorAction Stop
        return ($r.Content | ConvertFrom-Json)
    } catch { return $null }
}

# Espera a API responder UP/UP ou o contêiner morrer. Devolve $true se saudável dentro do prazo.
function Esperar-Saude([string]$Projeto, [string[]]$Arquivos, [string]$Url, [int]$Segundos) {
    $limite = (Get-Date).AddSeconds($Segundos)
    while ((Get-Date) -lt $limite) {
        $s = Obter-Saude $Url
        if ($s -and $s.status -eq 'UP' -and $s.banco -eq 'UP') { return $true }
        # -a: o contêiner que encerrou por falha não aparece na listagem padrão.
        $id = (Invoke-Compose $Projeto $Arquivos @('ps', '-a', '-q', 'api') | Select-Object -First 1)
        if ($id) {
            $estado = (& docker inspect --format '{{.State.Status}}' $id 2>$null)
            if ($estado -in @('exited', 'dead')) { return $false }
        }
        Start-Sleep -Seconds 2
    }
    return $false
}

function Imagem-Em-Execucao([string]$Projeto, [string[]]$Arquivos) {
    $id = (Invoke-Compose $Projeto $Arquivos @('ps', '-q', 'api') | Select-Object -First 1)
    if (-not $id) { return $null }
    $img = (& docker inspect --format '{{.Config.Image}}' $id 2>$null)
    if ($LASTEXITCODE -ne 0) { return $null }
    return $img
}

function Consultar-Banco([string]$Projeto, [string[]]$Arquivos, [string]$Sql) {
    $db = Ler-Env 'DB_NAME'; if (-not $db) { $db = 'mercadinho' }
    $us = Ler-Env 'DB_USER'; if (-not $us) { $us = 'mercadinho' }
    $saida = Invoke-Compose $Projeto $Arquivos @('exec', '-T', 'db', 'psql', '-At', '-U', $us, '-d', $db, '-c', $Sql)
    if ($LASTEXITCODE -ne 0) { throw "Consulta ao banco falhou: $saida" }
    return @($saida | ForEach-Object { "$_".Trim() } | Where-Object { $_ })
}

function Obter-VersaoEsquema([string]$Projeto, [string[]]$Arquivos) {
    $r = Consultar-Banco $Projeto $Arquivos "select coalesce(max(version::int),0) from flyway_schema_history where success"
    return [int]($r | Select-Object -First 1)
}

# Marcadores de preservação: contagem de cada tabela de negócio e soma do estoque. Só leitura.
function Obter-Marcadores([string]$Projeto, [string[]]$Arquivos) {
    $m = [ordered]@{}
    $existentes = Consultar-Banco $Projeto $Arquivos "select tablename from pg_tables where schemaname='public'"
    foreach ($t in $script:TabelasPreservadas) {
        if ($existentes -contains $t) {
            $m[$t] = [long](Consultar-Banco $Projeto $Arquivos "select count(*) from $t" | Select-Object -First 1)
        }
    }
    $m['soma_estoque'] = [decimal]::Parse((Consultar-Banco $Projeto $Arquivos "select coalesce(sum(quantidade),0) from estoque_saldo" | Select-Object -First 1), [Globalization.CultureInfo]::InvariantCulture)
    return $m
}

# Compara "depois" com "antes". Estrito: igualdade (retorno sem tráfego). Frouxo: nada pode diminuir (produção com tráfego).
function Comparar-Marcadores($Antes, $Depois, [bool]$Estrito) {
    $problemas = @()
    foreach ($k in $Antes.Keys) {
        if (-not $Depois.Contains($k)) { $problemas += "tabela $k desapareceu"; continue }
        if ($k -eq 'soma_estoque') {
            if ($Estrito -and $Depois[$k] -ne $Antes[$k]) { $problemas += "estoque: $($Antes[$k]) -> $($Depois[$k])" }
            continue
        }
        if ($Depois[$k] -lt $Antes[$k]) { $problemas += "$k diminuiu: $($Antes[$k]) -> $($Depois[$k])" }
        elseif ($Estrito -and $k -ne 'auditoria' -and $Depois[$k] -ne $Antes[$k]) { $problemas += "$k mudou: $($Antes[$k]) -> $($Depois[$k])" }
    }
    return $problemas
}

# Backup criptografado antes de mexer (OPS-01). Devolve o nome do arquivo gerado.
function Fazer-BackupPreImplantacao([string]$Projeto, [string[]]$Arquivos) {
    $frase = Ler-Env 'BACKUP_PASSPHRASE'
    if (-not $frase -or $frase.Length -lt 16) { throw 'Defina BACKUP_PASSPHRASE (16+ caracteres) no ambiente ou no .env antes de implantar.' }
    $env:BACKUP_PASSPHRASE = $frase
    $null = Invoke-Compose $Projeto $Arquivos @('--profile', 'ops', 'build', 'backup')
    if ($LASTEXITCODE -ne 0) { throw 'Não foi possível construir a imagem de backup.' }
    $saida = Invoke-Compose $Projeto $Arquivos @('--profile', 'ops', 'run', '--rm', '--no-deps', '-T', '--entrypoint', 'sh', 'backup', '/ops/backup.sh')
    if ($LASTEXITCODE -ne 0) { throw "Backup pré-implantação falhou: $saida" }
    $json = Invoke-Compose $Projeto $Arquivos @('--profile', 'ops', 'run', '--rm', '--no-deps', '-T', '--entrypoint', 'cat', 'backup', '/backups/ultimo-status.json')
    # O Compose mistura mensagens de progresso na saída: só a linha JSON interessa.
    $linhaJson = $json | Where-Object { "$_" -match '^\s*\{' } | Select-Object -Last 1
    if (-not $linhaJson) { throw "Backup pré-implantação sem status legível: $json" }
    $status = "$linhaJson" | ConvertFrom-Json
    if ($status.estado -ne 'OK') { throw "Backup pré-implantação sem estado OK: $json" }
    return $status.arquivo
}

function Gravar-Estado([string]$Projeto, $Estado) {
    if (-not (Test-Path $script:DirEstado)) { $null = New-Item -ItemType Directory -Path $script:DirEstado }
    $nome = if ($Projeto) { $Projeto } else { 'padrao' }
    $Estado | ConvertTo-Json -Depth 5 | Set-Content -Path (Join-Path $script:DirEstado "estado-$nome.json") -Encoding utf8
}

function Ler-Estado([string]$Projeto) {
    $nome = if ($Projeto) { $Projeto } else { 'padrao' }
    $arq = Join-Path $script:DirEstado "estado-$nome.json"
    if (-not (Test-Path $arq)) { return $null }
    return (Get-Content $arq -Raw | ConvertFrom-Json)
}

# Sobe a API com a imagem informada, sem reconstruir, e confere a saúde. Devolve $true se ficou saudável.
function Subir-Api([string]$Projeto, [string[]]$Arquivos, [string]$Imagem, [string]$Url, [int]$Segundos) {
    $env:API_IMAGE = $Imagem
    $null = Invoke-Compose $Projeto $Arquivos @('up', '-d', '--no-build', '--no-deps', '--force-recreate', 'api')
    if ($LASTEXITCODE -ne 0) { return $false }
    return (Esperar-Saude $Projeto $Arquivos $Url $Segundos)
}
