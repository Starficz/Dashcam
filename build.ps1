# Builds jars/Dashcam.jar from src/ with IntelliJ's bundled kotlinc (same setup as the IntelliJ artifact).
#   powershell -NoProfile -ExecutionPolicy Bypass -File build.ps1
param(
    [string]$JdkBin = 'C:\Program Files\Java\jdk-17\bin',
    [string]$KotlinHome = "$env:LOCALAPPDATA\Programs\IntelliJ IDEA Ultimate\plugins\Kotlin\kotlinc"
)
$ErrorActionPreference = 'Stop'
function Fail([string]$m) { [Console]::Error.WriteLine($m); exit 1 }

$Project = $PSScriptRoot
$Mods = Split-Path -Parent $Project
$Core = Join-Path (Split-Path -Parent $Mods) 'starsector-core'
$KLib = Join-Path $KotlinHome 'lib'
$Java = Join-Path $JdkBin 'java.exe'
$JarExe = Join-Path $JdkBin 'jar.exe'

function Find-ModFolder([string]$id) {
    # Newest copy first when several versions of a mod are installed side by side.
    foreach ($d in Get-ChildItem -LiteralPath $Mods -Directory | Sort-Object Name -Descending) {
        $info = Join-Path $d.FullName 'mod_info.json'
        if (-not (Test-Path -LiteralPath $info)) { continue }
        $text = [regex]::Replace((Get-Content -Raw -LiteralPath $info), '"dependencies"\s*:\s*\[.*?\]', '', 'Singleline')
        if ($text -match ('"id"\s*:\s*"' + [regex]::Escape($id) + '"')) { return $d.FullName }
    }
    Fail "Mod '$id' not found in $Mods"
}
$LazyLib = Find-ModFolder 'lw_lazylib'
$PatchLib = Find-ModFolder 'patchlib'
$MagicLib = Find-ModFolder 'MagicLib'
$LunaLib = Find-ModFolder 'lunalib'

$cpJars = @('starfarer.api.jar', 'lwjgl.jar', 'lwjgl_util.jar', 'log4j-1.2.9.jar', 'json.jar') | ForEach-Object { Join-Path $Core $_ }
# Kotlin stdlib comes from LazyLib at runtime (2.1.20 in LazyLib 3.0, 2.4.21 in 3.1); compiled with api-version 2.1, which any newer runtime loads.
# MagicLib 1.6 ships its Kotlin extensions inside MagicLib.jar.
$cpJars += @((Join-Path $LazyLib 'jars\internal\Kotlin-Runtime.jar'), (Join-Path $LazyLib 'jars\LazyLib.jar'),
    (Join-Path $LazyLib 'jars\LazyLib-Kotlin.jar'), (Join-Path $MagicLib 'jars\MagicLib.jar'),
    (Join-Path $LunaLib 'jars\LunaLib.jar'),
    (Join-Path $PatchLib 'jars\PatchLibAPI.jar'))
foreach ($f in @($Java, $JarExe, (Join-Path $KLib 'kotlin-compiler.jar')) + $cpJars) {
    if (-not (Test-Path -LiteralPath $f)) { Fail "Missing prerequisite: $f" }
}

$Classes = Join-Path $Project 'out\build-classes'
if (Test-Path -LiteralPath $Classes) { Remove-Item -Recurse -Force -LiteralPath $Classes }
New-Item -ItemType Directory -Force -Path $Classes, (Join-Path $Project 'jars') | Out-Null

$sources = @(Get-ChildItem -LiteralPath (Join-Path $Project 'src') -Recurse -Filter *.kt -File | ForEach-Object { $_.FullName })
$argFile = Join-Path $Project 'out\kotlinc.args'
$ktArgs = @('-no-stdlib', '-no-reflect', '-jvm-target', '17', '-api-version', '2.1', '-language-version', '2.2',
    '-module-name', 'Dashcam', '-cp', ($cpJars -join ';'), '-d', $Classes) + $sources
($ktArgs | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }) | Set-Content -Encoding ASCII -LiteralPath $argFile
& $Java -Xmx1g "-Dkotlin.home=$KotlinHome" -cp (Join-Path $KLib 'kotlin-preloader.jar') org.jetbrains.kotlin.preloading.Preloader `
    -cp (Join-Path $KLib 'kotlin-compiler.jar') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler "@$argFile"
if ($LASTEXITCODE) { Fail 'kotlinc failed' }

$Jar = Join-Path $Project 'jars\Dashcam.jar'
if (Test-Path -LiteralPath $Jar) { Remove-Item -Force -LiteralPath $Jar }
& $JarExe --create --file $Jar -C $Classes .
if ($LASTEXITCODE) { Fail 'jar failed' }
Write-Host "Built $Jar"
