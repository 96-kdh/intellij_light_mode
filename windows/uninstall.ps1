[CmdletBinding()]
param([switch]$Interactive)

. (Join-Path $PSScriptRoot 'common.ps1')
function Uninstall-LightEdit {
    $settings = Read-LEInstallation
    if (-not $settings) { Write-Output 'LightEdit is not installed.'; return }
    Assert-LEAppOwner $settings
    $data = Get-LEData
    $app = Get-LEApp $settings
    $profile = Join-Path $data "$(Get-LEProfileVersion $settings)\shared"
    $exe = Join-Path $app 'LightEdit.exe'
    $integrated = $settings.integrateIdea -eq 'true'
    if ((Test-LEProfileOpen (Join-Path $profile 'config')) -or ($integrated -and (Test-LEProfileOpen $settings.normalConfig))) {
        throw 'Save your work and close the affected IDEA windows before uninstalling.'
    }
    $owners = @([pscustomobject]@{ Plugins=(Join-Path $profile 'plugins'); System=(Join-Path $profile 'system') })
    if ($integrated) { $owners += [pscustomobject]@{ Plugins=$settings.normalPlugins; System=$settings.normalSystem } }
    foreach ($owner in $owners) { Assert-LENoQueuedUpdate $owner.System }
    if ([IO.File]::Exists($exe)) {
        $handle = [IO.File]::Open($exe, 'Open', 'ReadWrite', 'None')
        $handle.Dispose()
    }
    foreach ($owner in $owners) { Remove-LEPlugin $owner.Plugins }
    [IO.File]::Delete((Join-Path $profile 'pending-plugin.txt'))
    $shell = New-Object -ComObject Shell.Application
    foreach ($name in 'LightEdit.lnk','LightEdit Folder.lnk') {
        $link = Join-Path $settings.programsDirectory $name
        if ((Get-LEShortcutItem $shell $link).GetLink.Path -eq $exe) { [IO.File]::Delete($link) }
    }
    if (Test-LEDesktopShortcut $shell $settings.desktopShortcut @($exe) $settings.appId) {
        [IO.File]::Delete($settings.desktopShortcut)
    }
    $pinned = Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar'
    if ([IO.Directory]::Exists($pinned)) {
        foreach ($link in (Get-ChildItem -LiteralPath $pinned -File -Filter '*.lnk')) {
            if ((Get-LEShortcutItem $shell $link.FullName).GetLink.Path -eq $exe) { [IO.File]::Delete($link.FullName) }
        }
    }
    if ($settings.installCommand -eq 'true') { Remove-LECommandShim (Join-Path $env:USERPROFILE 'bin\ij-light.ps1') $app }
    Remove-LEAppFiles $app
    if ($settings.registerUninstall -eq 'true') {
        $hive = [Microsoft.Win32.RegistryKey]::OpenBaseKey('CurrentUser', 'Registry64')
        try { $hive.DeleteSubKey((Get-LEUninstallKey), $false) } finally { $hive.Dispose() }
    }
    [IO.File]::Delete((Join-Path $data 'App\installation.xml'))
    Remove-LEEmptyDir (Join-Path $data 'App')
    Write-Output "LightEdit uninstalled. Your preferences and sessions remain in $data."
}
try { Invoke-LELocked { Uninstall-LightEdit } } catch {
    if ($Interactive) {
        Add-Type -AssemblyName System.Windows.Forms
        [void][Windows.Forms.MessageBox]::Show($_.Exception.Message, 'LightEdit Folder', 'OK', 'Error')
    }
    throw
}
