<#
.SYNOPSIS
  Ensaio de privacidade e descarte (SEC-01): demonstra, contra uma API em execução, o atendimento de solicitações de
  titulares, a exportação de dados, a anonimização de clientes e de operadores, a política de prazos da loja, o descarte por
  retenção e a ausência de dados pessoais em auditoria e diagnóstico de suporte. Imprime PASSOU/FALHOU e registra o ensaio em ops/registro-privacidade.md.

.DESCRIPTION
  Cria um cliente e um operador sintéticos (prefixo SMK) na loja do administrador informado e os anonimiza no fim.
  Não apaga sessões nem anonimiza clientes reais: o descarte é executado só como SIMULAÇÃO.
  Recusa URL que não seja local, a menos que -PermitirNaoLocal seja informado (homologação). Nunca use em produção.
  O ensaio local comprova o procedimento; o de homologação (-Ambiente 'homologação') é o que fecha o card SEC-01.

.PARAMETER Url         Endereço da API. Padrão: http://localhost:8080
.PARAMETER Email       E-mail do administrador. Padrão: BOOTSTRAP_ADMIN_EMAIL (ambiente ou .env).
.PARAMETER Senha       Senha do administrador. Padrão: BOOTSTRAP_ADMIN_SENHA (ambiente ou .env). Nunca é impressa.
.PARAMETER Ambiente    Nome do ambiente gravado no registro. Padrão: local (ensaio).
.PARAMETER PermitirNaoLocal  Autoriza rodar contra uma URL que não seja localhost (homologação).
#>
[CmdletBinding()]
param(
    [string]$Url = 'http://localhost:8080',
    [string]$Email,
    [string]$Senha,
    [string]$Ambiente = 'local (ensaio)',
    [switch]$PermitirNaoLocal
)
$ErrorActionPreference = 'Stop'
$raiz = Split-Path -Parent $PSScriptRoot

function Ler-Env([string]$nome) {
    $v = [Environment]::GetEnvironmentVariable($nome)
    if ($v) { return $v }
    $arq = Join-Path $raiz '.env'
    if (Test-Path $arq) {
        foreach ($linha in Get-Content $arq) {
            if ($linha -match "^\s*$nome\s*=\s*(.*)$") { return $Matches[1].Trim().Trim('"') }
        }
    }
    return $null
}
if (-not $Email) { $Email = Ler-Env 'BOOTSTRAP_ADMIN_EMAIL' }
if (-not $Email) { $Email = 'admin@mercadinho.local' }
if (-not $Senha) { $Senha = Ler-Env 'BOOTSTRAP_ADMIN_SENHA' }
if (-not $Senha) { throw 'Informe -Senha ou defina BOOTSTRAP_ADMIN_SENHA (ambiente ou .env).' }
$uri = [Uri]$Url
if (-not $PermitirNaoLocal -and $uri.Host -notin @('localhost', '127.0.0.1', '[::1]')) {
    throw "A URL $Url não é local. Use -PermitirNaoLocal só para homologação; nunca para produção."
}
$Url = $Url.TrimEnd('/')

function Invoke-Api([string]$Metodo, [string]$Caminho, $Corpo = $null, [string]$Token = $null) {
    $cab = @{}
    if ($Token) { $cab['Authorization'] = "Bearer $Token" }
    $p = @{ Method = $Metodo; Uri = "$Url$Caminho"; Headers = $cab; UseBasicParsing = $true; ErrorAction = 'Stop' }
    if ($null -ne $Corpo) {
        $p['ContentType'] = 'application/json; charset=utf-8'
        $p['Body'] = [Text.Encoding]::UTF8.GetBytes(($Corpo | ConvertTo-Json -Depth 8 -Compress))
    }
    $cabecalhos = $null
    try {
        $r = Invoke-WebRequest @p
        $status = [int]$r.StatusCode; $texto = $r.Content; $cabecalhos = $r.Headers
    } catch {
        $resp = $_.Exception.Response
        if (-not $resp) { throw }
        $status = [int]$resp.StatusCode; $texto = ''
        if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $texto = $_.ErrorDetails.Message }
    }
    $json = $null
    if ($texto) { try { $json = $texto | ConvertFrom-Json } catch { $json = $null } }
    return [pscustomobject]@{ Status = $status; Corpo = $json; Texto = $texto; Cabecalhos = $cabecalhos }
}

$script:resultados = New-Object System.Collections.Generic.List[object]
function Registrar([string]$Cenario, [bool]$Passou, [string]$Detalhe = '') {
    $script:resultados.Add([pscustomobject]@{ Cenario = $Cenario; Passou = $Passou })
    Write-Host ("[{0}] {1} {2}" -f $(if ($Passou) { 'PASSOU' } else { 'FALHOU' }), $Cenario, $Detalhe) -ForegroundColor $(if ($Passou) { 'Green' } else { 'Red' })
}

# CPF sintético com dígitos verificadores válidos
function Novo-CpfSintetico {
    $d = 1..9 | ForEach-Object { Get-Random -Minimum 0 -Maximum 10 }
    if (($d | Select-Object -Unique).Count -eq 1) { $d[0] = ($d[0] + 1) % 10 }
    foreach ($n in 9, 10) {
        $soma = 0
        for ($i = 0; $i -lt $n; $i++) { $soma += $d[$i] * (($n + 1) - $i) }
        $r = ($soma * 10) % 11
        $d += $(if ($r -eq 10) { 0 } else { $r })
    }
    return ($d -join '')
}

$sufixo = (Get-Date).ToString('yyyyMMddHHmmss')
$nome = "SMK Titular $sufixo"
$cpf = Novo-CpfSintetico
$mail = "smk-titular-$sufixo@exemplo.test"
Write-Host "SEC-01: ensaio de privacidade em $Url ($Ambiente)" -ForegroundColor Cyan

$saude = Invoke-Api 'GET' '/api/v1/saude'
if ($saude.Status -ne 200) { throw 'API indisponível: suba o ambiente antes (docker compose up -d --build --wait).' }
$login = Invoke-Api 'POST' '/api/v1/auth/login' @{ email = $Email; senha = $Senha }
if ($login.Status -ne 200) { throw 'Login do administrador falhou; confira e-mail e senha.' }
$token = $login.Corpo.token
$base = "/api/v1/lojas/$($login.Corpo.sessao.loja.id)"

# 1. cadastro mínimo e solicitação de acesso
$cli = Invoke-Api 'POST' "$base/clientes" @{ nome = $nome; documento = $cpf; email = $mail } $token
Registrar 'Cliente sintético cadastrado só com os dados mínimos' ($cli.Status -eq 201)
$clienteId = $cli.Corpo.id
$sol = Invoke-Api 'POST' "$base/privacidade/solicitacoes" @{ clienteId = $clienteId; tipo = 'ACESSO'; descricao = 'Ensaio SEC-01' } $token
Registrar 'Solicitação de acesso registrada com prazo' ($sol.Status -eq 201 -and $sol.Corpo.prazoAte)

# 2. exportação dos dados do titular, auditada e sem cache
$exp = Invoke-Api 'GET' "$base/privacidade/clientes/$clienteId/dados-titular" $null $token
Registrar 'Dados do titular exportados completos' ($exp.Status -eq 200 -and $exp.Corpo.documento -eq $cpf -and $exp.Corpo.email -eq $mail)
Registrar 'Exportação sai sem cache (Cache-Control: no-store)' ("$($exp.Cabecalhos['Cache-Control'])" -match 'no-store')
$semSessao = Invoke-Api 'GET' "$base/privacidade/clientes/$clienteId/dados-titular"
Registrar 'Exportação sem sessão é recusada' ($semSessao.Status -eq 401)
$fechar = Invoke-Api 'POST' "$base/privacidade/solicitacoes/$($sol.Corpo.id)/resolver" @{ decisao = 'ATENDIDA'; resolucao = 'Dados entregues ao titular no balcão' } $token
Registrar 'Solicitação de acesso resolvida com justificativa' ($fechar.Status -eq 200 -and $fechar.Corpo.status -eq 'ATENDIDA')

# 3. retenção: o descarte só simula, e diz o que apagaria
$sim = Invoke-Api 'POST' "$base/privacidade/descarte" $null $token
Registrar 'Descarte por retenção simulado (nada é apagado)' ($sim.Status -eq 200 -and $sim.Corpo.simulado -eq $true) "(sessões vencidas: $($sim.Corpo.sessoesVencidas); clientes elegíveis: $($sim.Corpo.clientesElegiveis))"

# 4. anonimização por solicitação
$sol2 = Invoke-Api 'POST' "$base/privacidade/solicitacoes" @{ clienteId = $clienteId; tipo = 'ANONIMIZACAO'; descricao = 'Ensaio SEC-01' } $token
$anon = Invoke-Api 'POST' "$base/privacidade/solicitacoes/$($sol2.Corpo.id)/resolver" @{ decisao = 'ATENDIDA'; resolucao = 'Cadastro anonimizado a pedido do titular' } $token
Registrar 'Anonimização atendida' ($anon.Status -eq 200 -and $anon.Corpo.status -eq 'ATENDIDA')
$depois = Invoke-Api 'GET' "$base/clientes/$clienteId" $null $token
Registrar 'Cadastro sem nome, documento nem contato; inativo' ($depois.Status -eq 200 -and $depois.Corpo.nome -eq 'Cliente anonimizado' -and -not $depois.Corpo.email -and -not $depois.Corpo.telefone -and $depois.Corpo.ativo -eq $false)
$busca = Invoke-Api 'GET' "$base/clientes?q=$([uri]::EscapeDataString($cpf))&incluirInativos=true" $null $token
Registrar 'Documento anonimizado não é mais encontrado' ($busca.Status -eq 200 -and @($busca.Corpo).Count -eq 0)

# 5. auditoria e suporte sem dados pessoais
$aud = Invoke-Api 'GET' "$base/auditoria?limite=200" $null $token
Registrar 'Auditoria não repete nome, documento nem e-mail do titular' ($aud.Status -eq 200 -and $aud.Texto -notmatch [regex]::Escape($nome) -and $aud.Texto -notmatch $cpf -and $aud.Texto -notmatch [regex]::Escape($mail))
$sup = Invoke-Api 'GET' "$base/privacidade/suporte" $null $token
Registrar 'Diagnóstico de suporte só com contagens, sem dados pessoais' ($sup.Status -eq 200 -and $sup.Texto -notmatch [regex]::Escape($Email) -and $sup.Texto -notmatch $cpf)

# 6. política da loja (leitura: o ensaio não altera prazos nem aviso) e aviso para quem cadastra clientes
$pol = Invoke-Api 'GET' "$base/privacidade/politica" $null $token
Registrar 'Política de privacidade da loja consultada (prazos e versão)' ($pol.Status -eq 200 -and $pol.Corpo.prazoSolicitacaoDias -gt 0 -and $pol.Corpo.sessaoRetencaoDias -gt 0) "(versão $($pol.Corpo.versao); sessão $($pol.Corpo.sessaoRetencaoDias) dias; cliente $($pol.Corpo.clienteSemMovimentoMeses) meses)"
$avi = Invoke-Api 'GET' "$base/privacidade/aviso" $null $token
Registrar 'Aviso de privacidade acessível a quem cadastra clientes' ($avi.Status -eq 200)

# 7. dados de operador: vincula um operador sintético, revoga, anonimiza e confirma que não entra mais
$perfis = Invoke-Api 'GET' "$base/perfis" $null $token
$perfilCaixa = @($perfis.Corpo | Where-Object { $_.nome -eq 'Operador de Caixa' })[0]
$mailOp = "smk-operador-$sufixo@exemplo.test"
$senhaOp = "Smk-$([guid]::NewGuid().ToString('N'))"
$op = Invoke-Api 'POST' "$base/usuarios" @{ nome = "SMK Operador $sufixo"; email = $mailOp; senhaInicial = $senhaOp; perfilId = $perfilCaixa.id } $token
Registrar 'Operador sintético vinculado à loja' ($op.Status -eq 201)
$recusa = Invoke-Api 'POST' "$base/privacidade/operadores/$($op.Corpo.id)/anonimizar" @{ motivo = 'Ensaio SEC-01' } $token
Registrar 'Anonimizar operador com acesso ativo é recusado' ($recusa.Status -eq 404 -or $recusa.Status -eq 409)
$rev = Invoke-Api 'DELETE' "$base/usuarios/$($op.Corpo.id)" $null $token
Registrar 'Acesso do operador revogado' ($rev.Status -eq 204)
$lista = Invoke-Api 'GET' "$base/privacidade/operadores" $null $token
$linhaOp = @($lista.Corpo | Where-Object { $_.id -eq $op.Corpo.id })[0]
Registrar 'Operador revogado listado como elegível à anonimização' ($lista.Status -eq 200 -and $linhaOp -and $linhaOp.elegivel -eq $true)
$anonOp = Invoke-Api 'POST' "$base/privacidade/operadores/$($op.Corpo.id)/anonimizar" @{ motivo = 'Ensaio SEC-01: operador sintético' } $token
Registrar 'Cadastro do operador anonimizado' ($anonOp.Status -eq 204)
$listaDepois = Invoke-Api 'GET' "$base/privacidade/operadores" $null $token
$linhaDepois = @($listaDepois.Corpo | Where-Object { $_.id -eq $op.Corpo.id })[0]
Registrar 'Operador anonimizado sem nome nem e-mail originais' ($linhaDepois.anonimizado -eq $true -and $listaDepois.Texto -notmatch [regex]::Escape($mailOp) -and $listaDepois.Texto -notmatch [regex]::Escape("SMK Operador $sufixo"))
$entrada = Invoke-Api 'POST' '/api/v1/auth/login' @{ email = $mailOp; senha = $senhaOp }
Registrar 'Operador anonimizado não consegue mais entrar' ($entrada.Status -ge 400)
$aud2 = Invoke-Api 'GET' "$base/auditoria?limite=200" $null $token
Registrar 'Auditoria do operador sem nome nem e-mail' ($aud2.Status -eq 200 -and $aud2.Texto -notmatch [regex]::Escape($mailOp) -and $aud2.Texto -notmatch [regex]::Escape("SMK Operador $sufixo"))

$falhas = @($script:resultados | Where-Object { -not $_.Passou }).Count
$registro = Join-Path $PSScriptRoot 'registro-privacidade.md'
$linha = "| $((Get-Date).ToUniversalTime().ToString('yyyy-MM-dd HH:mm')) UTC | $Ambiente | $($script:resultados.Count - $falhas)/$($script:resultados.Count) | $(if ($falhas -eq 0) { 'OK' } else { "$falhas falha(s)" }) |"
if (Test-Path $registro) { Add-Content -Path $registro -Value $linha -Encoding utf8 }
Write-Host $(if ($falhas -eq 0) { 'Ensaio concluído sem falhas.' } else { "$falhas verificação(ões) falharam." }) -ForegroundColor $(if ($falhas -eq 0) { 'Green' } else { 'Red' })
if ($falhas -gt 0) { exit 1 }
