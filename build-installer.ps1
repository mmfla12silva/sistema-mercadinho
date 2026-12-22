Push-Location $PSScriptRoot
try {
    & npm.cmd run build:installer
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
