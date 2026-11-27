[CmdletBinding()]
param()

. (Join-Path $PSScriptRoot 'common.ps1')
Invoke-LELocked {
    $settings = Read-LEInstallation
    if (-not $settings) { Write-Output 'LightEdit is not installed.'; return }
    $data = Get-LEData
    $app = Join-Path $data 'App'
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
    $pinned = Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar'
    if ([IO.Directory]::Exists($pinned)) {
        foreach ($link in (Get-ChildItem -LiteralPath $pinned -File -Filter '*.lnk')) {
            if ((Get-LEShortcutItem $shell $link.FullName).GetLink.Path -eq $exe) { [IO.File]::Delete($link.FullName) }
        }
    }
    if ($settings.installCommand -eq 'true') { Remove-LECommandShim (Join-Path $env:USERPROFILE 'bin\ij-light.ps1') }
    foreach ($size in 16,20,24,32,40,48,64,128,256) {
        $name = if ($size -eq 256) { 'lightedit.png' } else { "lightedit-$size.png" }
        $path = Join-Path $app "window-icons\$name"
        if ([IO.File]::Exists($path)) { [IO.File]::Delete($path) }
    }
    $icons = Join-Path $app 'window-icons'
    if ([IO.Directory]::Exists($icons)) {
        foreach ($file in (Get-ChildItem -LiteralPath $icons -File -Filter 'badge-*.ico' | Where-Object Name -CMatch '^badge-[0-9a-f]{16}\.ico$')) {
            [IO.File]::Delete($file.FullName)
        }
        Remove-LEEmptyDir $icons
    }
    foreach ($file in (Get-ChildItem -LiteralPath $app -File | Where-Object { $_.Name -cmatch '^lightedit-folder-\d+\.\d+\.\d+\.(zip|jar)$' })) {
        [IO.File]::Delete($file.FullName)
    }
    foreach ($name in 'LightEdit.exe','LightEdit-corner.ico','ij-light.ps1','common.ps1','uninstall.ps1','LICENSE','installation.xml') {
        [IO.File]::Delete((Join-Path $app $name))
    }
    Remove-LEEmptyDir $app
    Write-Output "LightEdit uninstalled. Your preferences and sessions remain in $data."
}
