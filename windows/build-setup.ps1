[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$Bundle, [Parameter(Mandatory=$true)][string]$Version, [string]$InnoCompiler)
$ErrorActionPreference = 'Stop'
$dist = [IO.Path]::GetDirectoryName($Bundle)
if (-not $InnoCompiler) {
    # NuGet's published SHA-512 for Tools.InnoSetup 7.1.1. Only the build machine needs this compiler.
    $hash = '9C41B199181E64F9514B963B87B441CE92DDDD40D6F5C5C765532B38A53173BCE5927DF3BEF2EB7BFE856D206528295850FAF26BFE325484BB00621712EE2D6D'
    $toolsDir = Join-Path (Split-Path $dist -Parent) 'tools'
    $pkg = Join-Path $toolsDir 'tools.innosetup.7.1.1.nupkg'
    $compilerDir = Join-Path $toolsDir 'innosetup-7.1.1'
    [void][IO.Directory]::CreateDirectory($toolsDir)
    if (-not [IO.File]::Exists($pkg) -or (Get-FileHash -LiteralPath $pkg -Algorithm SHA512).Hash -ne $hash) {
        $download = "$pkg.$([guid]::NewGuid().ToString('N')).tmp"
        try {
            Invoke-WebRequest -UseBasicParsing 'https://api.nuget.org/v3-flatcontainer/tools.innosetup/7.1.1/tools.innosetup.7.1.1.nupkg' -OutFile $download
            if ((Get-FileHash -LiteralPath $download -Algorithm SHA512).Hash -ne $hash) { throw 'Inno Setup compiler package checksum mismatch.' }
            [IO.File]::Copy($download, $pkg, $true)
        } finally { [IO.File]::Delete($download) }
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::OpenRead($pkg)
    try {
        foreach ($entry in $archive.Entries) {
            if (-not $entry.Name -or -not $entry.FullName.StartsWith('tools/')) { continue }
            $path = [IO.Path]::GetFullPath((Join-Path $compilerDir $entry.FullName.Substring(6)))
            if (-not $path.StartsWith($compilerDir + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'Unexpected compiler package entry.' }
            [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($path))
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $path, $true)
        }
    } finally { $archive.Dispose() }
    $InnoCompiler = Join-Path $compilerDir 'ISCC.exe'
}
& $InnoCompiler '/Qp' "/DReleaseVersion=$Version" "/DBundleFile=$Bundle" "/DDistDir=$dist" (Join-Path $PSScriptRoot 'setup.iss') | Out-Host
if ($LASTEXITCODE -ne 0) { throw 'Inno Setup compilation failed.' }
$exe = Join-Path $dist "lightedit-folder-$Version-setup.exe"
if (-not [IO.File]::Exists($exe)) { throw "Missing installer: $exe" }
$exe
