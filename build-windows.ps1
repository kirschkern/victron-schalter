param(
    [ValidatePattern('^[a-zA-Z0-9._-]+\.exe$')]
    [string]$OutputName = 'Inverter-Schalter.exe'
)

$ErrorActionPreference = 'Stop'

$framework = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319'
$compiler = Join-Path $framework 'csc.exe'
$metadataRoot = Join-Path ${env:ProgramFiles(x86)} 'Windows Kits\10\UnionMetadata'
$metadata = Get-ChildItem $metadataRoot -Directory -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+\.\d+$' } |
    Sort-Object { [version]$_.Name } -Descending |
    ForEach-Object { Join-Path $_.FullName 'Windows.winmd' } |
    Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
$runtimePath = Join-Path $env:WINDIR 'Microsoft.NET\assembly\GAC_MSIL\System.Runtime.WindowsRuntime'
$runtime = Get-ChildItem $runtimePath -Filter 'System.Runtime.WindowsRuntime.dll' -Recurse -ErrorAction SilentlyContinue |
    Select-Object -First 1 -ExpandProperty FullName
if (-not $metadata -or -not $runtime -or -not (Test-Path -LiteralPath $compiler)) {
    throw 'Zum Bauen werden das Windows SDK und .NET Framework 4.8 benötigt.'
}

$output = Join-Path $PSScriptRoot 'windows\output'
New-Item -ItemType Directory -Force -Path $output | Out-Null
$exe = Join-Path $output $OutputName
$sources = Get-ChildItem (Join-Path $PSScriptRoot 'windows') -File -Filter '*.cs' | Select-Object -ExpandProperty FullName

# Die EXE verwendet die Bluetooth-Schnittstelle von Windows.
$options = @(
    '/nologo', '/target:winexe', '/optimize+', '/codepage:65001', "/out:$exe",
    '/reference:System.Drawing.dll', '/reference:System.Windows.Forms.dll', '/reference:System.Runtime.dll',
    '/reference:System.Runtime.InteropServices.WindowsRuntime.dll',
    "/reference:$metadata", "/reference:$runtime"
)
& $compiler @options @sources
if ($LASTEXITCODE -ne 0) { throw 'Die Windows-App konnte nicht gebaut werden.' }
Write-Output $exe
