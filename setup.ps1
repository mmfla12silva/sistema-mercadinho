Push-Location $PSScriptRoot
try {
    & npm.cmd run setup
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
