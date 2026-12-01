param(
    [Parameter(Mandatory)][ValidateSet('win32','qt-widgets','qt-quick','electron')][string]$Variant,
    [Parameter(Mandatory)][string]$Output
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$lab = Split-Path $PSScriptRoot -Parent
$outputPath = [IO.Path]::GetFullPath($Output)
New-Item -ItemType Directory -Path $outputPath -Force | Out-Null

if ($Variant -eq 'electron') {
    $electronZip = Join-Path $env:RUNNER_TEMP 'electron-v45.5.0-win32-x64.zip'
    curl.exe --fail --retry 3 --location --silent --show-error 'https://github.com/electron/electron/releases/download/v45.5.0/electron-v45.5.0-win32-x64.zip' --output $electronZip
    if ((Get-FileHash $electronZip -Algorithm SHA256).Hash.ToLowerInvariant() -ne '20155c8b8aa5b1f575f3757bdf21490e0bac2f19a65a26ce9ba99bcf9f2c69bd') {
        throw 'Electron archive digest does not match its upstream release'
    }
    tar.exe -xf $electronZip -C $outputPath
    Rename-Item (Join-Path $outputPath 'electron.exe') 'WozaiUiLab.exe'
    Copy-Item (Join-Path $lab 'electron') -Destination (Join-Path $outputPath 'resources/app') -Recurse
    return
}

$source = Join-Path $lab 'win32'
$arguments = @()
if ($Variant.StartsWith('qt-')) {
    $source = Join-Path $lab 'qt'
    $arguments += "-DCMAKE_PREFIX_PATH=$env:QT_ROOT_DIR"
    if ($Variant -eq 'qt-quick') { $arguments += '-DLAB_QUICK=ON' }
}
$temp = Join-Path $env:RUNNER_TEMP "wozai-$Variant"
cmake -S $source -B $temp -G 'Visual Studio 17 2022' -A x64 @arguments
cmake --build $temp --config Release --parallel
$exe = Join-Path $outputPath 'WozaiUiLab.exe'
Copy-Item (Join-Path $temp 'Release/WozaiUiLab.exe') $exe
if ($Variant.StartsWith('qt-')) {
    $deployArgs = @('--release', '--no-translations', '--no-compiler-runtime', '--no-opengl-sw')
    if ($Variant -eq 'qt-quick') { $deployArgs += @('--qmldir', (Join-Path $source 'qml')) }
    & (Join-Path $env:QT_ROOT_DIR 'bin/windeployqt.exe') @deployArgs $exe
    $vs = & "${env:ProgramFiles(x86)}/Microsoft Visual Studio/Installer/vswhere.exe" -version '[17.0,18.0)' -latest -products '*' -property installationPath
    $crt = Get-ChildItem "$vs/VC/Redist/MSVC/*/x64/Microsoft.VC143.CRT" -Directory | Sort-Object FullName -Descending | Select-Object -First 1
    if (-not $crt) { throw 'MSVC app-local redistributables are unavailable' }
    Copy-Item "$($crt.FullName)/*.dll" $outputPath
}
