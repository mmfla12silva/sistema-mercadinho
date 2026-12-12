<#
.SYNOPSIS
  Roteiro automatizado de homologação do piloto (QA-01): percorre pela API os fluxos críticos de vendas, estoque,
  caixa, permissões e isolamento por loja e imprime um quadro PASSOU/FALHOU por verificação.

.DESCRIPTION
  NÃO substitui a execução nos equipamentos reais (leitor, impressora, gaveta, celulares, terminal Windows limpo):
  esses passos são manuais e ficam em docs/homologacao-piloto.md. Este script comprova só o que a API garante.

  Cria dados sintéticos (usuários, produto, turno e venda com prefixo SMK) na loja do administrador informado.
  Use em ambiente local ou de homologação. O script recusa uma URL que não seja local, a menos que -PermitirNaoLocal
  seja informado, e nunca deve ser apontado para produção.

.PARAMETER Url
  Endereço da API. Padrão: http://localhost:8080

.PARAMETER Email
  E-mail do administrador. Padrão: BOOTSTRAP_ADMIN_EMAIL (ambiente ou .env) ou admin@mercadinho.local.

.PARAMETER Senha
  Senha do administrador. Padrão: BOOTSTRAP_ADMIN_SENHA (ambiente ou .env). Nunca é impressa.

.PARAMETER PermitirNaoLocal
  Autoriza rodar contra uma URL que não seja localhost (por exemplo, homologação).

.EXAMPLE
  .\ops\smoke-piloto.ps1
#>
[CmdletBinding()]
param(
    [string]$Url = 'http://localhost:8080',
    [string]$Email,
    [string]$Senha,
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

$script:resultados = New-Object System.Collections.Generic.List[object]

# Chama a API e devolve status e corpo sem lançar exceção em respostas 4xx/5xx (PowerShell 5.1 e 7).
function Invoke-Api([string]$Metodo, [string]$Caminho, $Corpo = $null, [string]$Token = $null) {
    $cab = @{}
    if ($Token) { $cab['Authorization'] = "Bearer $Token" }
    $parametros = @{ Method = $Metodo; Uri = "$Url$Caminho"; Headers = $cab; UseBasicParsing = $true; ErrorAction = 'Stop' }
    if ($null -ne $Corpo) {
        $parametros['ContentType'] = 'application/json; charset=utf-8'
        $parametros['Body'] = [Text.Encoding]::UTF8.GetBytes(($Corpo | ConvertTo-Json -Depth 8 -Compress))
    }
    try {
        $r = Invoke-WebRequest @parametros
        $status = [int]$r.StatusCode
        $texto = $r.Content
    } catch {
        $resp = $_.Exception.Response
        if (-not $resp) { throw }
        $status = [int]$resp.StatusCode
        $texto = ''
        try {
            if ($_.ErrorDetails -and $_.ErrorDetails.Message) {
                $texto = $_.ErrorDetails.Message
            } else {
                $leitor = New-Object IO.StreamReader($resp.GetResponseStream())
                $texto = $leitor.ReadToEnd()
            }
        } catch { $texto = '' }
    }
    $json = $null
    if ($texto) { try { $json = $texto | ConvertFrom-Json } catch { $json = $null } }
    return [pscustomobject]@{ Status = $status; Corpo = $json }
}

function Registrar([string]$Cenario, [bool]$Passou, [string]$Detalhe = '') {
    $script:resultados.Add([pscustomobject]@{ Cenario = $Cenario; Resultado = $(if ($Passou) { 'PASSOU' } else { 'FALHOU' }); Detalhe = $Detalhe })
    $cor = if ($Passou) { 'Green' } else { 'Red' }
    Write-Host ("[{0}] {1} {2}" -f $(if ($Passou) { 'PASSOU' } else { 'FALHOU' }), $Cenario, $Detalhe) -ForegroundColor $cor
}

function Esperar-Status([string]$Cenario, $Resposta, [int[]]$Esperados) {
    $ok = $Esperados -contains $Resposta.Status
    Registrar $Cenario $ok ("(HTTP $($Resposta.Status); esperado $($Esperados -join ' ou '))")
    return $ok
}

function Dec($valor) { return [decimal]::Parse(([string]$valor), [Globalization.CultureInfo]::InvariantCulture) }

$sufixo = (Get-Date).ToString('yyyyMMddHHmmss')
$senhaTeste = "Smk!$sufixo" + 'Aa1'   # sintética, usada só pelos usuários de teste criados abaixo

Write-Host "QA-01: roteiro automatizado em $Url (sufixo $sufixo)" -ForegroundColor Cyan

# 1. API no ar
$saude = Invoke-Api 'GET' '/api/v1/saude'
Registrar 'API e banco no ar' ($saude.Status -eq 200 -and $saude.Corpo.status -eq 'UP' -and $saude.Corpo.banco -eq 'UP') "(HTTP $($saude.Status))"
if ($saude.Status -ne 200) { throw 'API indisponível: suba o ambiente antes (docker compose up -d --build --wait).' }

# 2. Sem sessão, nenhuma rota protegida responde
$semSessao = Invoke-Api 'GET' "/api/v1/lojas/$([guid]::NewGuid())/produtos"
Esperar-Status 'Rota protegida sem sessão é recusada' $semSessao @(401) | Out-Null

# 3. Login do administrador
$login = Invoke-Api 'POST' '/api/v1/auth/login' @{ email = $Email; senha = $Senha }
if (-not (Esperar-Status 'Login do administrador' $login @(200))) { throw 'Login do administrador falhou; confira e-mail e senha.' }
$tokenAdm = $login.Corpo.token
$lojaId = $login.Corpo.sessao.loja.id
$base = "/api/v1/lojas/$lojaId"

# 4. Perfis e usuários de teste (um por perfil que o piloto usa)
$perfis = Invoke-Api 'GET' "$base/perfis" $null $tokenAdm
$perfilCaixa = $perfis.Corpo | Where-Object { $_.nome -eq 'Operador de Caixa' } | Select-Object -First 1
$perfilEstoque = $perfis.Corpo | Where-Object { $_.nome -eq 'Estoquista' } | Select-Object -First 1
if (-not $perfilCaixa -or -not $perfilEstoque) { throw 'Perfis padrão (Operador de Caixa, Estoquista) não encontrados.' }

$emailCaixa = "smk-caixa-$sufixo@mercadinho.local"
$emailEstoque = "smk-estoque-$sufixo@mercadinho.local"
$u1 = Invoke-Api 'POST' "$base/usuarios" @{ nome = "SMK Caixa $sufixo"; email = $emailCaixa; senhaInicial = $senhaTeste; perfilId = $perfilCaixa.id } $tokenAdm
$u2 = Invoke-Api 'POST' "$base/usuarios" @{ nome = "SMK Estoque $sufixo"; email = $emailEstoque; senhaInicial = $senhaTeste; perfilId = $perfilEstoque.id } $tokenAdm
Registrar 'Administrador cria usuários de teste por perfil' ($u1.Status -in 200, 201 -and $u2.Status -in 200, 201) "(HTTP $($u1.Status)/$($u2.Status))"

$lc = Invoke-Api 'POST' '/api/v1/auth/login' @{ email = $emailCaixa; senha = $senhaTeste; lojaId = $lojaId }
$le = Invoke-Api 'POST' '/api/v1/auth/login' @{ email = $emailEstoque; senha = $senhaTeste; lojaId = $lojaId }
Registrar 'Operador de caixa e estoquista entram com a senha de teste' ($lc.Status -eq 200 -and $le.Status -eq 200) "(HTTP $($lc.Status)/$($le.Status))"
$tokenCaixa = $lc.Corpo.token
$tokenEstoque = $le.Corpo.token

# 5. Tentativas sem permissão e isolamento por loja
$outraLoja = [guid]::NewGuid()
$cross = Invoke-Api 'GET' "/api/v1/lojas/$outraLoja/produtos" $null $tokenAdm
Esperar-Status 'Administrador não acessa dados de outra loja' $cross @(403, 404) | Out-Null

$sku = "SMK-$sufixo"
$negaProduto = Invoke-Api 'POST' "$base/produtos" @{ sku = $sku; descricao = 'Produto de teste'; unidade = 'UN'; preco = 10.00 } $tokenCaixa
Esperar-Status 'Operador de caixa não cadastra produto' $negaProduto @(403) | Out-Null
$negaTurno = Invoke-Api 'POST' "$base/caixa/turnos" @{ chaveOperacao = "neg-$sufixo"; terminal = "SMK-NEG-$sufixo"; fundoInicial = 50 } $tokenEstoque
Esperar-Status 'Estoquista não abre turno de caixa' $negaTurno @(403) | Out-Null
$negaAuditoria = Invoke-Api 'GET' "$base/auditoria" $null $tokenCaixa
Esperar-Status 'Operador de caixa não consulta a auditoria' $negaAuditoria @(403) | Out-Null

# 6. Catálogo e recebimento com reenvio idempotente
$prod = Invoke-Api 'POST' "$base/produtos" @{ sku = $sku; descricao = "Produto de teste $sufixo"; unidade = 'UN'; preco = 10.00 } $tokenAdm
if (-not (Esperar-Status 'Administrador cadastra produto' $prod @(201))) { throw 'Sem produto não há como seguir.' }
$produtoId = $prod.Corpo.id

$chaveRec = "rec-$sufixo"
$recCorpo = @{ chaveOperacao = $chaveRec; documentoRef = "SMK-$sufixo"; itens = @(@{ produtoId = $produtoId; quantidade = 10; custoUnitario = 6.00 }) }
$rec1 = Invoke-Api 'POST' "$base/estoque/recebimentos" $recCorpo $tokenEstoque
$rec2 = Invoke-Api 'POST' "$base/estoque/recebimentos" $recCorpo $tokenEstoque
Registrar 'Recebimento: primeira confirmação 201 e reenvio 200 com a mesma chave' ($rec1.Status -eq 201 -and $rec2.Status -eq 200) "(HTTP $($rec1.Status)/$($rec2.Status))"
$saldo = Invoke-Api 'GET' "$base/estoque/saldos/$produtoId" $null $tokenEstoque
Registrar 'Saldo conta o recebimento uma única vez' ($saldo.Status -eq 200 -and (Dec $saldo.Corpo.quantidade) -eq 10) "(saldo $($saldo.Corpo.quantidade); esperado 10)"

# 7. Caixa: abertura idempotente, venda idempotente, conciliação e fechamento
$terminal = "SMK-$sufixo"
$abre = @{ chaveOperacao = "turno-$sufixo"; terminal = $terminal; fundoInicial = 100.00 }
$t1 = Invoke-Api 'POST' "$base/caixa/turnos" $abre $tokenCaixa
$t2 = Invoke-Api 'POST' "$base/caixa/turnos" $abre $tokenCaixa
Registrar 'Abertura de turno: 201 e reenvio 200 sem segundo turno' ($t1.Status -eq 201 -and $t2.Status -eq 200 -and $t1.Corpo.id -eq $t2.Corpo.id) "(HTTP $($t1.Status)/$($t2.Status))"
$turnoId = $t1.Corpo.id

$venda = @{
    chaveOperacao = "venda-$sufixo"; turnoId = $turnoId
    itens = @(@{ produtoId = $produtoId; quantidade = 2; precoEsperado = 10.00 })
    pagamentos = @(@{ meio = 'DINHEIRO'; valor = 20.00 })
}
$v1 = Invoke-Api 'POST' "$base/vendas" $venda $tokenCaixa
$v2 = Invoke-Api 'POST' "$base/vendas" $venda $tokenCaixa
Registrar 'Venda: 201 e reenvio 200 devolve a mesma venda' ($v1.Status -eq 201 -and $v2.Status -eq 200 -and $v1.Corpo.id -eq $v2.Corpo.id) "(HTTP $($v1.Status)/$($v2.Status))"
$saldo2 = Invoke-Api 'GET' "$base/estoque/saldos/$produtoId" $null $tokenEstoque
Registrar 'Venda baixa o estoque uma única vez' ($saldo2.Status -eq 200 -and (Dec $saldo2.Corpo.quantidade) -eq 8) "(saldo $($saldo2.Corpo.quantidade); esperado 8)"

$conc = Invoke-Api 'GET' "$base/caixa/turnos/$turnoId/conciliacao" $null $tokenCaixa
Registrar 'Conciliação: esperado = fundo + vendas em dinheiro' ($conc.Status -eq 200 -and (Dec $conc.Corpo.esperado) -eq 120) "(esperado $($conc.Corpo.esperado); previsto 120)"

$fecha = @{ chaveOperacao = "fecha-$sufixo"; valorContado = 120.00; justificativa = 'Conferência do roteiro QA-01' }
$f1 = Invoke-Api 'POST' "$base/caixa/turnos/$turnoId/fechar" $fecha $tokenCaixa
$f2 = Invoke-Api 'POST' "$base/caixa/turnos/$turnoId/fechar" $fecha $tokenCaixa
Registrar 'Fechamento: 201, reenvio 200 e diferença zero' ($f1.Status -eq 201 -and $f2.Status -eq 200 -and (Dec $f1.Corpo.diferenca) -eq 0) "(HTTP $($f1.Status)/$($f2.Status))"

$vendaFechado = $venda.Clone(); $vendaFechado['chaveOperacao'] = "venda-fechado-$sufixo"
$v3 = Invoke-Api 'POST' "$base/vendas" $vendaFechado $tokenCaixa
Registrar 'Venda em turno fechado é recusada' ($v3.Status -ge 400 -and $v3.Status -lt 500) "(HTTP $($v3.Status))"

# 8. Revogação vale na hora
$usuarios = Invoke-Api 'GET' "$base/usuarios" $null $tokenAdm
$alvo = $usuarios.Corpo | Where-Object { $_.email -eq $emailCaixa } | Select-Object -First 1
if ($alvo) {
    $rev = Invoke-Api 'DELETE' "$base/usuarios/$($alvo.id)" $null $tokenAdm
    $depois = Invoke-Api 'GET' '/api/v1/auth/sessao' $null $tokenCaixa
    Registrar 'Acesso revogado derruba a sessão na hora' ($rev.Status -in 200, 204 -and $depois.Status -eq 401) "(revogação HTTP $($rev.Status); sessão HTTP $($depois.Status))"
} else {
    Registrar 'Acesso revogado derruba a sessão na hora' $false '(usuário de teste não localizado na listagem)'
}

# 9. Auditoria registrou os eventos
$aud = Invoke-Api 'GET' "$base/auditoria" $null $tokenAdm
$qtd = 0
if ($aud.Corpo) { $qtd = @($(if ($aud.Corpo.itens) { $aud.Corpo.itens } else { $aud.Corpo })).Count }
Registrar 'Auditoria consultável pelo administrador com eventos do roteiro' ($aud.Status -eq 200 -and $qtd -gt 0) "(HTTP $($aud.Status); $qtd registros)"

# Resumo
$falhas = @($script:resultados | Where-Object { $_.Resultado -eq 'FALHOU' })
Write-Host ''
Write-Host ("Resumo: {0} verificações, {1} passaram, {2} falharam." -f $script:resultados.Count, ($script:resultados.Count - $falhas.Count), $falhas.Count) -ForegroundColor $(if ($falhas.Count) { 'Red' } else { 'Green' })
Write-Host 'Lembrete: este roteiro só cobre a API. Equipamentos, canais e aceite dos responsáveis: docs/homologacao-piloto.md.'
if ($falhas.Count) { exit 1 }
