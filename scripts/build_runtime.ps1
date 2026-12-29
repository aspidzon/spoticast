$ErrorActionPreference = "Stop"

$Root = Resolve-Path (Join-Path $PSScriptRoot "..")
$WslRoot = wsl wslpath -a "$Root"
if (-not $WslRoot) {
    throw "No se pudo convertir la ruta del proyecto a WSL. Verifica que WSL2 Ubuntu 24.04 este instalado."
}

$WslRoot = $WslRoot.Trim()
Write-Host "==> Ejecutando scripts/build_runtime.sh en WSL ($WslRoot)..."
wsl -u root bash -c "sed -i 's/\r$//' '$WslRoot/scripts/build_runtime.sh' && chmod +x '$WslRoot/scripts/build_runtime.sh' && '$WslRoot/scripts/build_runtime.sh'"
if ($LASTEXITCODE -ne 0) {
    throw "Fallo la compilacion del runtime nativo (codigo $LASTEXITCODE)."
}
Write-Host "==> Runtime nativo listo en app/src/main/jniLibs/"
