<#
.SYNOPSIS
  Retorno manual de versão da API (OPS-02): volta para a imagem anterior e confere saúde e dados.

.DESCRIPTION
  Usado quando a implantação passou nas verificações automáticas mas a operação decide voltar (gatilhos em
  docs/implantacao.md, seção 7). Faz backup do estado atual antes de mexer, volta só a aplicação (as migrações Flyway
  ficam como estão; a versão anterior tolera o esquema mais novo) e confere que nenhum dado diminuiu.
  Antes de usar: suspender a venda nova nos terminais e fechar os turnos abertos (docs/implantacao.md, seção 8).

  Códigos de saída: 0 retorno concluído; 2 retorno falhou (restaurar o backup); 3 pré-condição não atendida.

.PARAMETER Para
  Etiqueta da versão de destino. Padrão: a versão anterior guardada em ops/.implantacao pela última implantação.
#>
[CmdletBinding()]
param(
    [string]$Para,
    [string]$Url,
    [string]$Projeto,
    [int]$TempoLimiteSegundos = 120
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'implantacao.lib.ps1')

if (-not $Url) {
    $porta = Ler-Env 'API_PORT'; if (-not $porta) { $porta = '8080' }
    $Url = "http://localhost:$porta"
}
$Url = $Url.TrimEnd('/')
$basicos = @()

try {
    $emExecucao = Imagem-Em-Execucao $Projeto $basicos
    if (-not $Para) {
        $estado = Ler-Estado $Projeto
        if ($estado -and $estado.resultado -eq 'IMPLANTADA') { $Para = $estado.anterior }
    }
    if (-not $Para) { Escrever-Falha 'Informe -Para: não há implantação registrada com versão anterior.'; exit 3 }
    $null = & docker image inspect $Para 2>$null
    if ($LASTEXITCODE -ne 0) { Escrever-Falha "Imagem $Para não está no Docker local."; exit 3 }
    if ($emExecucao -eq $Para) { Escrever-Falha "$Para já está em execução."; exit 3 }

    Escrever-Passo 'Backup do estado atual e marcadores'
    $backup = Fazer-BackupPreImplantacao $Projeto $basicos
    $antes = Obter-Marcadores $Projeto $basicos
    Escrever-Ok "Backup $backup."
} catch {
    Escrever-Falha "Pré-condição não atendida: $($_.Exception.Message)"
    exit 3
}

Escrever-Passo "Retornando de $emExecucao para $Para"
$ok = Subir-Api $Projeto $basicos $Para $Url $TempoLimiteSegundos
if ($ok) {
    $problemas = Comparar-Marcadores $antes (Obter-Marcadores $Projeto $basicos) $false
    if ($problemas.Count) { $ok = $false; Escrever-Falha ($problemas -join '; ') }
}
if ($ok) {
    Gravar-Estado $Projeto ([ordered]@{ atual = $Para; anterior = $emExecucao; esquema = (Obter-VersaoEsquema $Projeto $basicos); backupPreImplantacao = $backup; quando = (Get-Date).ToUniversalTime().ToString('o'); resultado = 'RETORNADA' })
    Escrever-Ok "$Para no ar; dados preservados. Reconcilie as vendas da janela de retorno (docs/implantacao.md, seção 8)."
    exit 0
}
Escrever-Falha "Retorno para $Para falhou. Restaure o backup $backup (ops/RUNBOOK-RECUPERACAO.md)."
exit 2
