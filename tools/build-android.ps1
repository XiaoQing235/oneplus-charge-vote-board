param(
    [Parameter(Mandatory)][string]$Jdk,
    [Parameter(Mandatory)][string]$Sdk,
    [Parameter(Mandatory)][string]$Gradle,
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
$project = Split-Path $PSScriptRoot
Push-Location $project
try {
    $env:JAVA_HOME = (Resolve-Path $Jdk).Path
    $env:ANDROID_HOME = (Resolve-Path $Sdk).Path
    $gradleCommand = Join-Path $Gradle 'bin/gradle.bat'
    $options = @('-p','android-app','--console=plain','testDebugUnitTest','assembleDebug')
    if ($Offline) { $options += '--offline' }
    & $gradleCommand @options
    if ($LASTEXITCODE) { throw 'Android build failed' }
    betterleaks dir . --config .gitleaks.toml --redact --regex-engine stdlib --no-banner
    if ($LASTEXITCODE) { throw 'Source scan failed' }
    $apk = Get-ChildItem android-app/build/outputs/apk/debug -Filter '*.apk' -File | Select-Object -First 1
    $tools = Join-Path $Sdk 'build-tools/37.0.0'
    & (Join-Path $tools 'apksigner.bat') verify --verbose $apk.FullName
    if ($LASTEXITCODE) { throw 'APK signature verification failed' }
    New-Item -ItemType Directory -Path dist -Force | Out-Null
    Copy-Item -LiteralPath $apk.FullName -Destination 'dist/charge-vote-board-1.3.0.apk'
    Get-FileHash 'dist/charge-vote-board-1.3.0.apk'
} finally { Pop-Location }
