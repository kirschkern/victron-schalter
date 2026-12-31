param(
    [Parameter(Mandatory = $true)][string]$Jdk,
    [Parameter(Mandatory = $true)][string]$PlatformJar,
    [Parameter(Mandatory = $true)][string]$BuildTools
)

$ErrorActionPreference = 'Stop'
function Invoke-BuildTool {
    param([string]$File, [string[]]$Arguments)
    & $File @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Fehler in $File (Exitcode $LASTEXITCODE)." }
}

$jdkBin = Join-Path (Resolve-Path $Jdk) 'bin'
$env:JAVA_HOME = (Resolve-Path $Jdk).Path
$PlatformJar = (Resolve-Path $PlatformJar).Path
$BuildTools = (Resolve-Path $BuildTools).Path
$src = Join-Path $PSScriptRoot 'src/main'
$build = Join-Path $PSScriptRoot 'build'
$stage = Join-Path $build ([guid]::NewGuid().ToString())
$classes = Join-Path $stage 'classes'
New-Item -ItemType Directory -Path $classes -Force | Out-Null

# Ressourcen und Java-Code getrennt bauen; die App hat keine externen Bibliotheken.
$aapt = Join-Path $BuildTools 'aapt2.exe'
$res = Join-Path $stage 'res.zip'
$unsigned = Join-Path $stage 'unsigned.apk'
$generated = Join-Path $stage 'generated'
$manifestPath = Join-Path $stage 'AndroidManifest.xml'
[xml]$manifest = Get-Content -LiteralPath (Join-Path $src 'AndroidManifest.xml') -Raw
$manifest.DocumentElement.SetAttribute('package', 'local.victronschalter')
$manifest.Save($manifestPath)
Invoke-BuildTool $aapt @('compile', '--dir', (Join-Path $src 'res'), '-o', $res)
Invoke-BuildTool $aapt @('link', '-I', $PlatformJar, '--manifest', $manifestPath, '--min-sdk-version', '31', '--target-sdk-version', '34', '--version-code', '29', '--version-name', '0.29', '--java', $generated, '-o', $unsigned, $res)

$javaFiles = @(Get-ChildItem -LiteralPath (Join-Path $src 'java'), $generated -Recurse -Filter '*.java' | ForEach-Object FullName)
Invoke-BuildTool (Join-Path $jdkBin 'javac.exe') (@('--release', '17', '-encoding', 'UTF-8', '-classpath', $PlatformJar, '-d', $classes) + $javaFiles)
$tests = @('PhoenixModeTest', 'DailySwitchTimesTest', 'VictronReadoutTest', 'SolarHistoryTest')
$testFiles = @($tests | ForEach-Object { Join-Path $PSScriptRoot "test/$_.java" })
Invoke-BuildTool (Join-Path $jdkBin 'javac.exe') (@('--release', '17', '-encoding', 'UTF-8', '-classpath', $classes, '-d', $stage) + $testFiles)
foreach ($test in $tests) {
    Invoke-BuildTool (Join-Path $jdkBin 'java.exe') @('-classpath', "$classes;$stage", "local.victronschalter.$test")
}

$jar = Join-Path $jdkBin 'jar.exe'
$compiled = Join-Path $stage 'classes.jar'
Invoke-BuildTool $jar @('cf', $compiled, '-C', $classes, '.')
Invoke-BuildTool (Join-Path $BuildTools 'd8.bat') @('--lib', $PlatformJar, '--min-api', '31', '--output', $stage, $compiled)
Invoke-BuildTool $jar @('uf', $unsigned, '-C', $stage, 'classes.dex')

$aligned = Join-Path $stage 'aligned.apk'
Invoke-BuildTool (Join-Path $BuildTools 'zipalign.exe') @('-p', '-f', '4', $unsigned, $aligned)

# Der bestehende Schlüssel signiert auch die APK für GitHub, damit installierte Versionen Updates annehmen.
$key = Join-Path $build 'debug.keystore'
if (-not (Test-Path -LiteralPath $key)) {
    Invoke-BuildTool (Join-Path $jdkBin 'keytool.exe') @('-genkeypair', '-keystore', $key, '-storepass', 'android', '-keypass', 'android', '-alias', 'androiddebugkey', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-dname', 'CN=Victron Schalter Local Debug')
}

$apk = Join-Path $build 'Inverter-Schalter.apk'
$signer = Join-Path $BuildTools 'apksigner.bat'
Invoke-BuildTool $signer @('sign', '--ks', $key, '--ks-pass', 'pass:android', '--out', $apk, $aligned)
Invoke-BuildTool $signer @('verify', '--verbose', $apk)
Write-Output $apk
