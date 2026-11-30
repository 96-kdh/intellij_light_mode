[CmdletBinding()]
param([string]$IdeHome, [switch]$SkipBuild, [string]$InnoCompiler)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$properties = ConvertFrom-StringData ([IO.File]::ReadAllText((Join-Path $root 'gradle.properties')))
. (Join-Path $PSScriptRoot 'common.ps1')
$supportedIdes = @(Get-LESupportedIdes $properties)
$version = $properties.pluginVersion
$stem = "lightedit-folder-$version"
$dist = Join-Path $root 'build\distributions'
$stage = Join-Path $root "build\windows\bundle\$version"
[void][IO.Directory]::CreateDirectory($stage)
if (-not $SkipBuild) {
    $arguments = @('--console=plain','buildPlugin','verifyPluginProjectConfiguration','verifyPluginStructure')
    $previousJava = $env:JAVA_HOME
    try {
        if ($IdeHome) {
            $ide = Find-LEIde $IdeHome $supportedIdes
            $env:JAVA_HOME = Split-Path (Split-Path $ide.Java -Parent) -Parent
            if ($ide.Version -eq $supportedIdes[0].version) { $arguments += "-PideaLocalPath=$($ide.Home)" }
        }
        & (Join-Path $root 'gradlew.bat') '-p' $root @arguments
        if ($LASTEXITCODE -ne 0) { throw 'Plugin build failed.' }
    } finally { $env:JAVA_HOME = $previousJava }
}
$archive = Join-Path $dist "$stem.zip"
if (-not [IO.File]::Exists($archive)) { throw "Missing plugin ZIP: $archive" }
$versionSource = Join-Path $root 'build\windows\AssemblyVersion.cs'
[IO.File]::WriteAllText($versionSource, "[assembly: System.Reflection.AssemblyFileVersion(""$version.0"")]")
$compiler = Join-Path $env:SystemRoot 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
& $compiler /nologo /target:winexe /platform:anycpu /optimize+ /codepage:65001 /reference:System.Windows.Forms.dll /reference:System.Drawing.dll /reference:System.Xml.Linq.dll "/win32icon:$PSScriptRoot\lightedit.ico" "/out:$stage\LightEdit.exe" $versionSource "$PSScriptRoot\LightEdit.cs" "$PSScriptRoot\RecentProjects.cs" "$PSScriptRoot\ProjectChooser.cs" "$PSScriptRoot\CornerIcon.cs"
if ($LASTEXITCODE -ne 0) { throw 'Launcher build failed.' }
$files = @('install.ps1','uninstall.ps1','ij-light.ps1','common.ps1','lightedit.ico')
foreach ($name in $files) { [IO.File]::Copy((Join-Path $PSScriptRoot $name), (Join-Path $stage $name), $true) }
foreach ($name in 'README.md','LICENSE') { [IO.File]::Copy((Join-Path $root $name), (Join-Path $stage $name), $true) }
[IO.File]::Copy($archive, (Join-Path $stage "$stem.zip"), $true)
$manifest = [ordered]@{ pluginVersion=$version; supportedIdes=$supportedIdes }
[IO.File]::WriteAllText((Join-Path $stage 'release.json'), ($manifest | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
$files += @('LightEdit.exe','README.md','LICENSE','release.json',"$stem.zip")
Add-Type -AssemblyName System.IO.Compression.FileSystem
$package = Join-Path $dist "$stem-windows-x64.zip"
$tempZip = "$package.$([guid]::NewGuid().ToString('N')).tmp"
try {
    $zip = [IO.Compression.ZipFile]::Open($tempZip, 'Create')
    try {
        foreach ($name in $files) {
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, (Join-Path $stage $name), $name)
        }
    } finally { $zip.Dispose() }
    if ([IO.File]::Exists($package)) { [IO.File]::Replace($tempZip, $package, [NullString]::Value) }
    else { [IO.File]::Move($tempZip, $package) }
} finally { [IO.File]::Delete($tempZip) }
$setup = & (Join-Path $PSScriptRoot 'build-setup.ps1') -Bundle $package -Version $version -InnoCompiler $InnoCompiler
$hashes = foreach ($file in $archive, $package, $setup) { "$((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant())  $([IO.Path]::GetFileName($file))" }
[IO.File]::WriteAllLines((Join-Path $dist 'SHA256SUMS'), [string[]]$hashes, [Text.Encoding]::ASCII)
Write-Output $package
Write-Output $setup
