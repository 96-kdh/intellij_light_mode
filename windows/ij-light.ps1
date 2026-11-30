[CmdletBinding(DefaultParameterSetName='Folders')]
param(
    [Parameter(Position=0, ValueFromRemainingArguments=$true, ParameterSetName='Folders')][string[]]$Folder,
    [Parameter(Mandatory=$true, ParameterSetName='Group')][string]$Group,
    [switch]$PrepareOnly
)

. (Join-Path $PSScriptRoot 'common.ps1')
$data = Get-LEData
$installed = Read-LEInstallation
if (-not $installed) { throw 'Install the LightEdit Windows bundle first.' }
$executable = Join-Path $data 'App\LightEdit.exe'
if (-not $Folder -and -not $Group) {
    if ($PrepareOnly) { return [pscustomobject]@{ Mode='Welcome'; Launcher=$executable } }
    Start-Process -FilePath $executable
    return
}
$preferences = Join-Path $data 'User\projects.json'
$projects = if ([IO.File]::Exists($preferences)) { [IO.File]::ReadAllText($preferences) | ConvertFrom-Json }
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
        Complete-LEPendingUpdate $profile (Join-Path $data 'App')
        Complete-LEPendingPreset $profile (Join-Path $data 'App')
    }
}
if (-not $PrepareOnly) {
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = $installed.launcher
    $start.UseShellExecute = $false
    $start.EnvironmentVariables['IDEA_PROPERTIES'] = $properties
    # IDEA can restore LOCALAPPDATA from Windows known folders on startup.
    $start.EnvironmentVariables['LIGHTEDIT_WINDOWS_DATA'] = $data
    $start.WorkingDirectory = $roots[0]
    $quoted = foreach ($root in $roots) {
        $trailing = $root.Length - $root.TrimEnd('\').Length
        '"' + $root + ('\' * $trailing) + '"'
    }
    $start.Arguments = 'lightedit-folders ' + ($quoted -join ' ')
    $process = [Diagnostics.Process]::Start($start)
    try {
        if ($process.WaitForExit(700) -and $process.ExitCode -ne 0) { throw "LightEdit exit $($process.ExitCode)" }
    } finally { $process.Dispose() }
}
foreach ($root in $roots) { [pscustomobject]@{ Folder=$root; Settings=$properties } }
