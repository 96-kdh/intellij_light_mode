[CmdletBinding()]
param([Parameter(Mandatory=$true)][ValidateSet('Discover','Validate','Install')][string]$Action)
$ErrorActionPreference = 'Stop'
$reply = Join-Path $PSScriptRoot 'reply.txt'
try {
    $kit = Join-Path $PSScriptRoot 'bundle'
    if ($Action -eq 'Discover') {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        [IO.Compression.ZipFile]::ExtractToDirectory((Join-Path $PSScriptRoot 'windows.zip'), $kit)
    }
    . (Join-Path $kit 'common.ps1')
    $manifest = [IO.File]::ReadAllText((Join-Path $kit 'release.json')) | ConvertFrom-Json
    $prior = Read-LEInstallation
    $fields = [IO.File]::ReadAllLines((Join-Path $PSScriptRoot 'request.txt'))
    if ($Action -eq 'Discover') {
        $homePath = $fields[1]
        $details = ''
        try { $homePath = (Find-LEIde $homePath $manifest.supportedIdes $prior.ideaHome).Home }
        catch { $details = $_.Exception.Message }
        $desktopSelected = if ($prior.desktopShortcut) { '1' } else { '0' }
        [IO.File]::WriteAllLines($reply, [string[]]@((Get-LEApp $prior), $homePath, $desktopSelected, $details), [Text.Encoding]::UTF8)
    } elseif ($Action -eq 'Validate') {
        $null = Find-LEIde $fields[1] $manifest.supportedIdes $prior.ideaHome
    } else {
        $options = @{ InstallDir=$fields[0]; IdeHome=$fields[1]; DesktopDirectory=$fields[3]; RegisterUninstall=$true }
        if ($fields[2]) { $options.ProgramsDirectory = $fields[2] }
        & (Join-Path $kit 'install.ps1') @options
    }
} catch {
    [IO.File]::WriteAllText($reply, $_.Exception.Message, [Text.Encoding]::UTF8)
    exit 1
}
