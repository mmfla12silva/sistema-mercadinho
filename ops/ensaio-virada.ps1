<#
.SYNOPSIS
  Ensaio de virada (OPS-02): simula implantação, falha, retorno automático e manual e verifica que vendas, dados
  migrados e operações pendentes de sincronização sobrevivem, num ambiente DESCARTÁVEL do Docker.

.DESCRIPTION
  Sobe um projeto Compose próprio (mercadinho-ensaio, portas 58080 API, 58081 Web, 55432 banco), separado do ambiente de
  desenvolvimento. Nunca toca no banco local. Cenários:
    1. Versão anterior no ar + carga sintética (roteiro QA-01) + uma venda confirmada.
    2. Implantação com migração que FALHA: o gatilho aciona o retorno automático (ops/implantar.ps1, saída 1).
    3. Operações da fila de sincronização reenviadas depois do retorno: 200 para a já confirmada, 201 para a pendente,
       sem duplicar venda nem baixa de estoque.
    4. Implantação com migração aditiva: passa nas verificações (saída 0).
    5. Retorno manual de versão com o esquema já avançado (ops/retornar-versao.ps1), com reenvio idempotente e venda nova.
    6. O backup feito antes da implantação é restaurável em ambiente isolado, sem rede (último recurso do plano).
    7. A Web/PWA publicada serve a aplicação, repassa /api e nunca guarda sw.js em cache.

  Este ensaio NÃO substitui o treinamento dos operadores nem a virada no ambiente de homologação/produção: esses passos
  são humanos e ficam registrados em docs/implantacao.md. Ele comprova o procedimento e os tempos medidos.

.PARAMETER Manter
  Não derruba o ambiente ao final: deixa a API e a Web no ar para o treinamento dos operadores (credenciais em
  ops/.implantacao/ensaio-credenciais.txt, fora do Git). Derrube depois com -Derrubar.
.PARAMETER Derrubar
  Só derruba o ambiente de ensaio (e apaga seus volumes) e sai.
.PARAMETER SemRegistro
  Não grava a linha em ops/registro-ensaios-virada.md.
.PARAMETER Ambiente
  Rótulo gravado no registro. Padrão: "local (ensaio)". Só rotule como homologação se rodar de fato nela.
#>
[CmdletBinding()]
param(
    [switch]$Manter,
    [switch]$Derrubar,
    [switch]$SemRegistro,
    [string]$Ambiente = 'local (ensaio)'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'implantacao.lib.ps1')

$projeto = 'mercadinho-ensaio'
$urlApi = 'http://localhost:58080'
$urlWeb = 'http://localhost:58081'
$imgAnterior = 'mercadinho-api:ensaio-anterior'
$imgNova = 'mercadinho-api:ensaio-nova'
$sobrepor = Join-Path $PSScriptRoot 'implantacao\ensaio.override.yml'
$dirRuim = Join-Path $PSScriptRoot 'implantacao\ensaio\ruim'
$dirBoa = Join-Path $PSScriptRoot 'implantacao\ensaio\boa'
$hostPs = (Get-Process -Id $PID).Path

function Derrubar-Ambiente {
    $null = Invoke-Compose $projeto @() @('--profile', 'ops', '--profile', 'web', 'down', '-v', '--remove-orphans')
}

# Variáveis do ambiente de ensaio, só deste processo e dos filhos. Segredos efêmeros: nada disto vai para o Git.
$env:DB_PORT = '55432'; $env:API_PORT = '58080'; $env:WEB_PORT = '58081'
$env:DB_NAME = 'mercadinho'; $env:DB_USER = 'mercadinho'
$aleatorio = { -join ((48..57) + (65..90) + (97..122) | Get-Random -Count 24 | ForEach-Object { [char]$_ }) }
$env:DB_PASSWORD = & $aleatorio
$env:BACKUP_PASSPHRASE = 'ensaio-' + (& $aleatorio)
$emailAdm = 'admin-ensaio@mercadinho.local'
$senhaAdm = 'Ens!' + (& $aleatorio)
$env:BOOTSTRAP_ADMIN_EMAIL = $emailAdm
$env:BOOTSTRAP_ADMIN_SENHA = $senhaAdm
$env:BOOTSTRAP_LOJA_NOME = 'Loja de Ensaio'

if ($Derrubar) { Derrubar-Ambiente; Escrever-Ok 'Ambiente de ensaio derrubado.'; exit 0 }

$resultados = New-Object System.Collections.Generic.List[object]
function Registrar([string]$Cenario, [bool]$Passou, [string]$Detalhe = '') {
    $resultados.Add([pscustomobject]@{ Cenario = $Cenario; Passou = $Passou; Detalhe = $Detalhe })
    if ($Passou) { Escrever-Ok "$Cenario $Detalhe" } else { Escrever-Falha "$Cenario $Detalhe" }
}

function Chamar([string]$Metodo, [string]$Caminho, $Corpo = $null, [string]$Token = $null) {
    $cab = @{}
    if ($Token) { $cab['Authorization'] = "Bearer $Token" }
    $p = @{ Method = $Metodo; Uri = "$urlApi$Caminho"; Headers = $cab; UseBasicParsing = $true; ErrorAction = 'Stop' }
    if ($null -ne $Corpo) {
        $p['ContentType'] = 'application/json; charset=utf-8'
        $p['Body'] = [Text.Encoding]::UTF8.GetBytes(($Corpo | ConvertTo-Json -Depth 8 -Compress))
    }
    # Conexão recusada ou fechada logo após a troca de versão: o cliente real também tenta de novo.
    for ($tentativa = 1; $tentativa -le 5; $tentativa++) {
        try {
            $r = Invoke-WebRequest @p
            $status = [int]$r.StatusCode; $texto = $r.Content
            break
        } catch {
            $resp = $_.Exception.Response
            if ($resp) {
                $status = [int]$resp.StatusCode; $texto = ''
                if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $texto = $_.ErrorDetails.Message }
                break
            }
            if ($tentativa -eq 5) { throw }
            Start-Sleep -Seconds 2
        }
    }
    $json = $null
    if ($texto) { try { $json = $texto | ConvertFrom-Json } catch { $json = $null } }
    return [pscustomobject]@{ Status = $status; Corpo = $json }
}

function Executar-Filho([string]$Script, [string[]]$Argumentos) {
    & $hostPs -NoProfile -ExecutionPolicy Bypass -File $Script @Argumentos | Out-Host
    return $LASTEXITCODE
}

function Dec2($v) { return [decimal]::Parse(([string]$v), [Globalization.CultureInfo]::InvariantCulture) }

$inicio = Get-Date
$sufixo = (Get-Date).ToString('yyyyMMddHHmmss')
$tempos = [ordered]@{}
try {
    Escrever-Passo 'Construindo a API (versão anterior do ensaio)'
    & docker build -q -t $imgAnterior (Join-Path $script:Raiz 'apps/api') | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Falha ao construir a imagem da API.' }
    & docker tag $imgAnterior $imgNova

    Escrever-Passo 'Cenário 1: versão anterior no ar, com dados'
    Derrubar-Ambiente
    $null = Invoke-Compose $projeto @() @('up', '-d', '--wait', 'db')
    if (-not (Subir-Api $projeto @() $imgAnterior $urlApi 180)) { throw 'A versão anterior não ficou saudável.' }
    $codigoSmoke = Executar-Filho (Join-Path $PSScriptRoot 'smoke-piloto.ps1') @('-Url', $urlApi, '-Email', $emailAdm, '-Senha', $senhaAdm)
    Registrar 'Carga sintética (roteiro QA-01) na versão anterior' ($codigoSmoke -eq 0) "(saída $codigoSmoke)"

    $login = Chamar 'POST' '/api/v1/auth/login' @{ email = $emailAdm; senha = $senhaAdm }
    $tok = $login.Corpo.token; $loja = $login.Corpo.sessao.loja.id; $base = "/api/v1/lojas/$loja"
    $prod = Chamar 'POST' "$base/produtos" @{ sku = "ENS-$sufixo"; descricao = "Produto do ensaio $sufixo"; unidade = 'UN'; preco = 10.00 } $tok
    $produtoId = $prod.Corpo.id
    $null = Chamar 'POST' "$base/estoque/recebimentos" @{ chaveOperacao = "ens-rec-$sufixo"; documentoRef = "ENS-$sufixo"; itens = @(@{ produtoId = $produtoId; quantidade = 20; custoUnitario = 6.00 }) } $tok
    $turno = Chamar 'POST' "$base/caixa/turnos" @{ chaveOperacao = "ens-turno-$sufixo"; terminal = "ENS-$sufixo"; fundoInicial = 100.00 } $tok
    $turnoId = $turno.Corpo.id
    function Nova-Venda([string]$Chave) {
        return @{ chaveOperacao = $Chave; turnoId = $turnoId; itens = @(@{ produtoId = $produtoId; quantidade = 2; precoEsperado = 10.00 }); pagamentos = @(@{ meio = 'DINHEIRO'; valor = 20.00 }) }
    }
    $vendaConfirmada = Nova-Venda "ens-venda-A-$sufixo"
    $va = Chamar 'POST' "$base/vendas" $vendaConfirmada $tok
    Registrar 'Venda confirmada antes da virada (cliente não recebeu o aviso e vai reenviar)' ($va.Status -eq 201) "(HTTP $($va.Status))"
    $saldoAntes = (Chamar 'GET' "$base/estoque/saldos/$produtoId" $null $tok).Corpo.quantidade
    $esquema0 = Obter-VersaoEsquema $projeto @()
    $m0 = Obter-Marcadores $projeto @()
    Escrever-Ok "Estado antes da virada: esquema v$esquema0, $($m0['venda']) vendas, saldo do produto de ensaio $saldoAntes."

    Escrever-Passo 'Cenário 2: implantação com migração que falha -> retorno automático'
    $env:ENSAIO_MIGRACOES_DIR = $dirRuim
    $t = Get-Date
    $saida = Executar-Filho (Join-Path $PSScriptRoot 'implantar.ps1') @('-Imagem', $imgNova, '-Anterior', $imgAnterior, '-Url', $urlApi, '-Projeto', $projeto, '-ArquivosCompose', $sobrepor, '-TempoLimiteSegundos', '90')
    $tempos['implantacao com retorno automatico'] = [int]((Get-Date) - $t).TotalSeconds
    Registrar 'Falha de implantação aciona o retorno automático (saída 1)' ($saida -eq 1) "(saída $saida)"
    $saude = Obter-Saude $urlApi
    Registrar 'Versão anterior de volta ao ar e saudável' ($saude -and $saude.status -eq 'UP' -and (Imagem-Em-Execucao $projeto @()) -eq $imgAnterior) "(imagem $(Imagem-Em-Execucao $projeto @()))"
    Registrar 'Esquema do banco intacto após a migração que falhou' ((Obter-VersaoEsquema $projeto @()) -eq $esquema0) "(v$(Obter-VersaoEsquema $projeto @()))"
    $problemas = Comparar-Marcadores $m0 (Obter-Marcadores $projeto @()) $true
    Registrar 'Vendas, estoque e caixa idênticos aos de antes da virada' ($problemas.Count -eq 0) ($problemas -join '; ')

    Escrever-Passo 'Cenário 3: fila de sincronização reenviada depois do retorno'
    $tok = (Chamar 'POST' '/api/v1/auth/login' @{ email = $emailAdm; senha = $senhaAdm }).Corpo.token
    $r1 = Chamar 'POST' "$base/vendas" $vendaConfirmada $tok
    Registrar 'Venda já confirmada, reenviada: 200 e a mesma venda' ($r1.Status -eq 200 -and $r1.Corpo.id -eq $va.Corpo.id) "(HTTP $($r1.Status))"
    $vendaPendente = Nova-Venda "ens-venda-B-$sufixo"
    $rb1 = Chamar 'POST' "$base/vendas" $vendaPendente $tok
    $rb2 = Chamar 'POST' "$base/vendas" $vendaPendente $tok
    Registrar 'Venda que estava na fila: 201 no envio e 200 no reenvio, sem duplicar' ($rb1.Status -eq 201 -and $rb2.Status -eq 200 -and $rb1.Corpo.id -eq $rb2.Corpo.id) "(HTTP $($rb1.Status)/$($rb2.Status))"
    $saldoFila = (Chamar 'GET' "$base/estoque/saldos/$produtoId" $null $tok).Corpo.quantidade
    Registrar 'Estoque baixou uma vez por venda (2 vendas de 2 unidades)' ((Dec2 $saldoFila) -eq ((Dec2 $saldoAntes) - 2)) "(saldo $saldoAntes -> $saldoFila)"

    Escrever-Passo 'Cenário 4: implantação com migração aditiva'
    $env:ENSAIO_MIGRACOES_DIR = $dirBoa
    $m1 = Obter-Marcadores $projeto @()
    $t = Get-Date
    $saida = Executar-Filho (Join-Path $PSScriptRoot 'implantar.ps1') @('-Imagem', $imgNova, '-Anterior', $imgAnterior, '-Url', $urlApi, '-Projeto', $projeto, '-ArquivosCompose', $sobrepor, '-TempoLimiteSegundos', '120')
    $tempos['implantacao bem-sucedida'] = [int]((Get-Date) - $t).TotalSeconds
    Registrar 'Implantação com migração aditiva conclui (saída 0)' ($saida -eq 0) "(saída $saida)"
    Registrar 'Esquema avançou com a migração aditiva' ((Obter-VersaoEsquema $projeto @()) -eq 9001) "(v$(Obter-VersaoEsquema $projeto @()))"
    $problemas = Comparar-Marcadores $m1 (Obter-Marcadores $projeto @()) $true
    Registrar 'Dados preservados na implantação bem-sucedida' ($problemas.Count -eq 0) ($problemas -join '; ')

    Escrever-Passo 'Cenário 5: retorno manual com o esquema já avançado'
    $env:ENSAIO_MIGRACOES_DIR = ''
    $t = Get-Date
    $saida = Executar-Filho (Join-Path $PSScriptRoot 'retornar-versao.ps1') @('-Para', $imgAnterior, '-Url', $urlApi, '-Projeto', $projeto)
    $tempos['retorno manual de versao'] = [int]((Get-Date) - $t).TotalSeconds
    Registrar 'Retorno manual conclui (saída 0)' ($saida -eq 0) "(saída $saida)"
    Registrar 'Versão anterior roda sobre o esquema mais novo' ((Imagem-Em-Execucao $projeto @()) -eq $imgAnterior -and (Obter-VersaoEsquema $projeto @()) -eq 9001) "(imagem $(Imagem-Em-Execucao $projeto @()), esquema v$(Obter-VersaoEsquema $projeto @()))"
    $tok = (Chamar 'POST' '/api/v1/auth/login' @{ email = $emailAdm; senha = $senhaAdm }).Corpo.token
    $r2 = Chamar 'POST' "$base/vendas" $vendaPendente $tok
    Registrar 'Reenvio idempotente continua valendo depois do retorno' ($r2.Status -eq 200 -and $r2.Corpo.id -eq $rb1.Corpo.id) "(HTTP $($r2.Status))"
    $rc = Chamar 'POST' "$base/vendas" (Nova-Venda "ens-venda-C-$sufixo") $tok
    Registrar 'Venda nova depois do retorno é aceita' ($rc.Status -eq 201) "(HTTP $($rc.Status))"

    Escrever-Passo 'Cenário 6: o backup pré-implantação é restaurável (último recurso)'
    $estado = Ler-Estado $projeto
    $volCopia = "${projeto}_mercadinho-backups-copia"
    $t = Get-Date
    $ErrorActionPreference = 'Continue'   # stderr do contêiner (locale) não é falha no PowerShell 5.1
    $saidaRest = & docker run --rm --network none -v "${volCopia}:/origem:ro" -e BACKUP_PASSPHRASE --entrypoint sh mercadinho-backup:local /ops/restaurar.sh "/origem/$($estado.backupPreImplantacao)" 2>$null
    $ErrorActionPreference = 'Stop'
    $tempos['restauracao do backup pre-implantacao'] = [int]((Get-Date) - $t).TotalSeconds
    $linha = $saidaRest | Where-Object { "$_" -like 'RESULTADO *' } | Select-Object -Last 1
    $okRest = $false
    if ($linha) { $okRest = (("$linha".Substring(10) | ConvertFrom-Json).estado -eq 'OK') }
    Registrar 'Restauração isolada do backup pré-implantação: integridade OK' $okRest "($($estado.backupPreImplantacao))"

    Escrever-Passo 'Cenário 7: Web/PWA publicada'
    $null = Invoke-Compose $projeto @() @('--profile', 'web', 'up', '-d', '--build', '--no-deps', 'web')
    $webOk = $false; $limite = (Get-Date).AddSeconds(60)
    while ((Get-Date) -lt $limite -and -not $webOk) {
        try { $webOk = ((Invoke-WebRequest "$urlWeb/" -UseBasicParsing -TimeoutSec 3).StatusCode -eq 200) } catch { Start-Sleep -Seconds 2 }
    }
    Registrar 'Web responde a página inicial' $webOk
    if ($webOk) {
        $proxy = $null
        for ($i = 0; $i -lt 5 -and -not $proxy; $i++) {
            try { $proxy = (Invoke-WebRequest "$urlWeb/api/v1/saude" -UseBasicParsing -TimeoutSec 5).Content | ConvertFrom-Json } catch { Start-Sleep -Seconds 2 }
        }
        Registrar 'Web repassa /api para a API (mesma origem)' ($proxy -and $proxy.status -eq 'UP')
        $sw = $null; try { $sw = Invoke-WebRequest "$urlWeb/sw.js" -UseBasicParsing -TimeoutSec 5 } catch { }
        Registrar 'sw.js nunca fica em cache (nova versão e retorno chegam ao aparelho)' ($sw -and "$($sw.Headers['Cache-Control'])" -match 'no-store')
    }

    if ($Manter) {
        $dir = $script:DirEstado
        if (-not (Test-Path $dir)) { $null = New-Item -ItemType Directory -Path $dir }
        Set-Content -Path (Join-Path $dir 'ensaio-credenciais.txt') -Encoding utf8 -Value @("Web: $urlWeb", "API: $urlApi", "Administrador: $emailAdm", "Senha: $senhaAdm", 'Ambiente descartável de ensaio. Derrube com: .\ops\ensaio-virada.ps1 -Derrubar')
        Escrever-Ok "Ambiente mantido para treinamento: $urlWeb (credenciais em ops/.implantacao/ensaio-credenciais.txt)."
    }
} catch {
    Registrar 'Ensaio executou até o fim' $false $_.Exception.Message
} finally {
    if (-not $Manter) { Derrubar-Ambiente }
}

$falhas = @($resultados | Where-Object { -not $_.Passou })
$duracao = [int]((Get-Date) - $inicio).TotalSeconds
Write-Host ''
Write-Host ("Resumo do ensaio de virada: {0} verificações, {1} passaram, {2} falharam ({3} s)." -f $resultados.Count, ($resultados.Count - $falhas.Count), $falhas.Count, $duracao) -ForegroundColor $(if ($falhas.Count) { 'Red' } else { 'Green' })
foreach ($k in $tempos.Keys) { Write-Host ("  {0}: {1} s" -f $k, $tempos[$k]) }

if (-not $SemRegistro) {
    $registro = Join-Path $PSScriptRoot 'registro-ensaios-virada.md'
    $quando = (Get-Date).ToUniversalTime().ToString('yyyy-MM-dd HH:mm') + ' UTC'
    $veredito = if ($falhas.Count) { 'FALHA' } else { 'OK' }
    $nl = '| {0} | {1} | {2}/{3} | {4} s | {5} s | {6} s | {7} |' -f $quando, $Ambiente, ($resultados.Count - $falhas.Count), $resultados.Count, $tempos['implantacao com retorno automatico'], $tempos['retorno manual de versao'], $tempos['restauracao do backup pre-implantacao'], $veredito
    Add-Content -Path $registro -Value $nl -Encoding utf8
    Write-Host 'Registrado em ops/registro-ensaios-virada.md'
}
if ($falhas.Count) { exit 1 }
