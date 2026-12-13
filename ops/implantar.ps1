<#
.SYNOPSIS
  Implanta uma versão da API com verificação e retorno automático (OPS-02).

.DESCRIPTION
  1. Confere a imagem nova e descobre a versão em execução (a que receberá o retorno).
  2. Faz o backup criptografado pré-implantação e registra o esquema e os marcadores de dados (vendas, estoque, caixa).
  3. Sobe a API com a imagem nova, sem reconstruir, e espera a saúde.
  4. Verifica: API e banco UP, esquema não regrediu, nenhum marcador de dados diminuiu.
  5. Se qualquer verificação falhar, volta sozinho à versão anterior e repete a verificação.

  Códigos de saída: 0 implantada; 1 implantação falhou e o retorno automático deu certo; 2 o retorno também falhou
  (intervenção humana: restaurar o backup pré-implantação conforme ops/RUNBOOK-RECUPERACAO.md); 3 pré-condição não atendida
  (nada foi alterado).

  Migrações Flyway só andam para frente. O retorno de versão volta apenas a aplicação; ele funciona porque cada versão
  deve manter o esquema compatível com a anterior (docs/implantacao.md, seção 4). Quando o esquema avançou e a versão
  anterior não roda sobre ele, o retorno falha (código 2) e a saída é restaurar o backup.

.PARAMETER Imagem
  Etiqueta da API a implantar, por exemplo mercadinho-api:1.4.0. Precisa existir no Docker local.
.PARAMETER Anterior
  Etiqueta para onde voltar. Padrão: a imagem da API em execução agora.
.PARAMETER Url
  Endereço da API para as verificações. Padrão: http://localhost:<API_PORT ou 8080>.
.PARAMETER Projeto
  Nome do projeto do Docker Compose. Vazio usa o padrão do diretório (ambiente local).
.PARAMETER ArquivosCompose
  Arquivos extras do Compose aplicados só nesta implantação (o retorno usa apenas o docker-compose.yml).
.PARAMETER TempoLimiteSegundos
  Prazo para a API ficar saudável (gatilho de retorno). Padrão: 120.

.EXAMPLE
  .\ops\implantar.ps1 -Imagem mercadinho-api:1.4.0
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Imagem,
    [string]$Anterior,
    [string]$Url,
    [string]$Projeto,
    [string[]]$ArquivosCompose = @(),
    [int]$TempoLimiteSegundos = 120
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'implantacao.lib.ps1')

if (-not $Url) {
    $porta = Ler-Env 'API_PORT'; if (-not $porta) { $porta = '8080' }
    $Url = "http://localhost:$porta"
}
$Url = $Url.TrimEnd('/')
$basicos = @()   # o retorno nunca reaplica arquivos extras da implantação

try {
    Escrever-Passo 'Pré-condições'
    $null = & docker image inspect $Imagem 2>$null
    if ($LASTEXITCODE -ne 0) { Escrever-Falha "Imagem $Imagem não encontrada. Construa ou carregue a imagem antes."; exit 3 }
    $null = Invoke-Compose $Projeto $basicos @('up', '-d', '--wait', 'db')
    if ($LASTEXITCODE -ne 0) { Escrever-Falha 'Banco indisponível.'; exit 3 }
    if (-not $Anterior) { $Anterior = Imagem-Em-Execucao $Projeto $basicos }
    if (-not $Anterior) {
        Escrever-Falha 'Não há versão da API em execução para servir de retorno. Informe -Anterior ou trate como primeira implantação (docs/implantacao.md, seção 6).'
        exit 3
    }
    $null = & docker image inspect $Anterior 2>$null
    if ($LASTEXITCODE -ne 0) { Escrever-Falha "Imagem de retorno $Anterior não está no Docker local; sem ela não há como voltar."; exit 3 }
    Escrever-Ok "Nova: $Imagem. Retorno: $Anterior."

    Escrever-Passo 'Backup pré-implantação e marcadores'
    $backup = Fazer-BackupPreImplantacao $Projeto $basicos
    $esquemaAntes = Obter-VersaoEsquema $Projeto $basicos
    $antes = Obter-Marcadores $Projeto $basicos
    Escrever-Ok "Backup $backup; esquema v$esquemaAntes; $($antes['venda']) vendas, $($antes['estoque_movimento']) movimentos de estoque."
} catch {
    Escrever-Falha "Pré-condição não atendida: $($_.Exception.Message)"
    exit 3
}

$gatilho = $null
Escrever-Passo "Implantando $Imagem"
$saudavel = Subir-Api $Projeto $ArquivosCompose $Imagem $Url $TempoLimiteSegundos
if (-not $saudavel) {
    $gatilho = "API não ficou saudável em $TempoLimiteSegundos s (ou o contêiner encerrou)"
} else {
    $esquemaDepois = Obter-VersaoEsquema $Projeto $basicos
    $depois = Obter-Marcadores $Projeto $basicos
    $problemas = Comparar-Marcadores $antes $depois $false
    if ($esquemaDepois -lt $esquemaAntes) { $problemas += "esquema regrediu: v$esquemaAntes -> v$esquemaDepois" }
    if ($problemas.Count) { $gatilho = 'verificação de dados falhou: ' + ($problemas -join '; ') }
}

if (-not $gatilho) {
    Escrever-Ok "Implantada. API saudável, esquema v$esquemaDepois, nenhum dado diminuiu."
    Gravar-Estado $Projeto ([ordered]@{ atual = $Imagem; anterior = $Anterior; esquema = $esquemaDepois; backupPreImplantacao = $backup; quando = (Get-Date).ToUniversalTime().ToString('o'); resultado = 'IMPLANTADA' })
    exit 0
}

Escrever-Falha "Gatilho de retorno acionado: $gatilho"
Write-Host '--- últimas linhas do log da API ---'
(Invoke-Compose $Projeto $ArquivosCompose @('logs', '--tail', '15', 'api')) | ForEach-Object { $t = "$_"; if ($t.Length -gt 300) { $t = $t.Substring(0, 300) + ' ...' }; Write-Host "    $t" }

Escrever-Passo "Retornando para $Anterior"
$voltou = Subir-Api $Projeto $basicos $Anterior $Url $TempoLimiteSegundos
$estado = [ordered]@{ atual = $Anterior; anterior = $Imagem; backupPreImplantacao = $backup; quando = (Get-Date).ToUniversalTime().ToString('o'); gatilho = $gatilho }
if ($voltou) {
    $problemas = Comparar-Marcadores $antes (Obter-Marcadores $Projeto $basicos) $false
    if ($problemas.Count) { $voltou = $false; $gatilho += ' | após o retorno: ' + ($problemas -join '; ') }
}
if ($voltou) {
    $estado['resultado'] = 'RETORNADA'; $estado['esquema'] = Obter-VersaoEsquema $Projeto $basicos
    Gravar-Estado $Projeto $estado
    Escrever-Ok "Retorno concluído: $Anterior no ar, dados preservados. A implantação de $Imagem NÃO está em vigor."
    exit 1
}
$estado['resultado'] = 'RETORNO_FALHOU'
Gravar-Estado $Projeto $estado
Escrever-Falha "O retorno para $Anterior também falhou. Intervenção: restaurar o backup $backup (ops/RUNBOOK-RECUPERACAO.md), ciente de que vendas feitas depois dele precisam ser reconciliadas."
exit 2
