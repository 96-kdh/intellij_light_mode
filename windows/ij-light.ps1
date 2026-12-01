[CmdletBinding(DefaultParameterSetName='Folders')]
param(
    [Parameter(Position=0, ValueFromRemainingArguments=$true, ParameterSetName='Folders')][string[]]$Folder,
    [Parameter(Mandatory=$true, ParameterSetName='Group')][string]$Group,
    [Parameter(Mandatory=$true, ParameterSetName='Welcome')][switch]$ShowWelcome,
    [switch]$PrepareOnly
)

. (Join-Path $PSScriptRoot 'common.ps1')
$data = Get-LEData
$installed = Read-LEInstallation
if (-not $installed) { throw 'Install the LightEdit Windows bundle first.' }
$app = Get-LEApp $installed
$executable = Join-Path $app 'LightEdit.exe'
if (-not $Folder -and -not $Group -and -not $ShowWelcome) {
    if ($PrepareOnly) { return [pscustomobject]@{ Mode='Welcome'; Launcher=$executable } }
    Start-Process -FilePath $executable
    return
}
$preferences = Join-Path $data 'User\projects.json'
$projects = if (-not $ShowWelcome -and [IO.File]::Exists($preferences)) { [IO.File]::ReadAllText($preferences) | ConvertFrom-Json }
if ($Group) {
    $entry = if ($projects.groups) { $projects.groups.PSObject.Properties[$Group] }
    if (-not $entry -or -not @($entry.Value).Count) { throw "Unknown or empty LightEdit group: $Group" }
    $Folder = @($entry.Value)
}
$roots = @(foreach ($name in $Folder) {
    $alias = if ($projects.aliases) { $projects.aliases.PSObject.Properties[$name] }
    $path = if ($alias) { [Environment]::ExpandEnvironmentVariables([string]$alias.Value) } else { $name }
    $item = Get-Item -LiteralPath $path -ErrorAction Stop
    if ($item -isnot [IO.DirectoryInfo]) { throw "Expected a folder: $path" }
    $item.FullName
})
$roots = @($roots | Select-Object -Unique)
$profile = Join-Path $data "$(Get-LEProfileVersion $installed)\shared"
$properties = Join-Path $profile 'idea.properties'
if (-not [IO.File]::Exists($installed.launcher)) { throw 'The selected IDEA installation moved. Run install.ps1 again with -IdeHome.' }
if (-not [IO.File]::Exists($properties) -or [IO.File]::Exists((Join-Path $profile 'pending-plugin.txt')) -or
    [IO.File]::Exists((Join-Path $profile 'pending-preset.txt'))) {
    Invoke-LELocked {
        if (-not [IO.File]::Exists($properties)) { Initialize-LEProfile $profile $installed.normalConfig $installed.memoryPreset }
        Complete-LEPendingUpdate $profile $app
        Complete-LEPendingPreset $profile
    }
}
if (-not $PrepareOnly) {
    # An older running plugin cannot handle a folderless activation until its queued update is applied.
    if ($ShowWelcome -and [IO.File]::Exists((Join-Path $profile 'pending-plugin.txt'))) {
        Start-Process -FilePath $executable -ArgumentList '--quick-start'
        return
    }
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = $installed.launcher
    $start.UseShellExecute = $false
    $start.EnvironmentVariables['IDEA_PROPERTIES'] = $properties
    # IDEA can restore LOCALAPPDATA from Windows known folders on startup.
    $start.EnvironmentVariables['LIGHTEDIT_WINDOWS_DATA'] = $data
    $start.WorkingDirectory = if ($ShowWelcome) { $app } else { $roots[0] }
    $quoted = foreach ($root in $roots) {
        $trailing = $root.Length - $root.TrimEnd('\').Length
        '"' + $root + ('\' * $trailing) + '"'
    }
    $start.Arguments = (@('lightedit-folders') + @($quoted) -join ' ').TrimEnd()
    $process = [Diagnostics.Process]::Start($start)
    try {
        if ($process.WaitForExit(700) -and $process.ExitCode -ne 0) { throw "LightEdit exit $($process.ExitCode)" }
    } finally { $process.Dispose() }
}
if ($ShowWelcome -and $PrepareOnly) { return [pscustomobject]@{ Mode='IdeaWelcome'; Settings=$properties } }
foreach ($root in $roots) { [pscustomobject]@{ Folder=$root; Settings=$properties } }
