# Called only from the isolated windows-smoke.ps1 fixture with its per-user folders.
$chosen = Join-Path $testDir "Installed 앱 O'Brien"
$setupLog = Join-Path $testDir 'inno.log'
$testDesktop = Join-Path $env:USERPROFILE "OneDrive O'Brien\바탕 화면"
$desktopLink = Join-Path $testDesktop 'LightEdit.lnk'
function Invoke-TestSetup([string]$Dir, [string]$HomePath, [switch]$ExpectFailure, [string]$Tasks) {
    $arguments = @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART',('/LOG="{0}"' -f $setupLog),('/PROGRAMSDIR="{0}"' -f $programs))
    $arguments += ('/DESKTOPDIR="{0}"' -f $testDesktop)
    if ($Tasks) { $arguments += ('/MERGETASKS="{0}"' -f $Tasks) }
    if ($Dir) { $arguments += ('/DIR="{0}"' -f $Dir) }
    if ($HomePath) { $arguments += ('/IDEHOME="{0}"' -f $HomePath) }
    $process = Start-Process -FilePath $Setup -ArgumentList $arguments -WindowStyle Hidden -PassThru
    try {
        if (-not $process.WaitForExit(90000)) { throw "Setup timed out. See $setupLog" }
        if (($process.ExitCode -ne 0) -ne [bool]$ExpectFailure) {
            throw ("Unexpected Setup exit {0}: {1}" -f $process.ExitCode, ((Get-Content -LiteralPath $setupLog -Tail 18) -join [Environment]::NewLine))
        }
    } finally { $process.Dispose() }
}

$hive = [Microsoft.Win32.RegistryKey]::OpenBaseKey('CurrentUser', 'Registry64')
try {
    $regPath = Get-LEUninstallKey
    Assert-That (-not $hive.OpenSubKey($regPath)) 'Test uninstall registration already exists.'
    Invoke-TestSetup $chosen $wrong -ExpectFailure
    Assert-That (-not (Read-LEInstallation) -and -not (Test-Path -LiteralPath $chosen)) 'Incompatible IDEA produced a partial installation.'
    $occupied = Join-Path $testDir 'Other application'
    [void][IO.Directory]::CreateDirectory($occupied)
    [IO.File]::WriteAllText((Join-Path $occupied 'LICENSE'), 'keep')
    Invoke-TestSetup $occupied $IdeHome -ExpectFailure
    Assert-That ([IO.File]::ReadAllText((Join-Path $occupied 'LICENSE')) -eq 'keep' -and -not (Read-LEInstallation)) 'Setup overwrote another application.'
    Invoke-TestSetup $chosen
    $target = Join-Path $chosen 'LightEdit.exe'
    Assert-That ((Get-LEApp (Read-LEInstallation)) -ceq $chosen -and (Test-Path -LiteralPath $target)) 'Fresh Setup ignored the selected directory.'
    Assert-That ((Get-LEShortcutItem $shell (Join-Path $programs 'LightEdit.lnk')).GetLink.Path -ceq $target) 'Setup shortcut has the wrong target.'
    Assert-That (-not (Test-Path -LiteralPath $desktopLink) -and -not (Read-LEInstallation).desktopShortcut) 'Fresh Setup selected the desktop shortcut by default.'
    Invoke-TestSetup -Tasks 'desktopicon'
    $desktopItem = Get-LEShortcutItem $shell $desktopLink
    Assert-That ($desktopItem.GetLink.Path -ceq $target -and $desktopItem.ExtendedProperty('System.AppUserModel.ID') -ceq 'LightEditFolder.Editor') 'The desktop shortcut has the wrong target or taskbar identity.'
    $icon = ''
    $index = $desktopItem.GetLink.GetIconLocation([ref]$icon)
    Assert-That ($index -eq 0 -and $icon -ceq (Join-Path $chosen ('window-icons\' + (Read-LEInstallation).shellIcon))) 'The desktop shortcut lost the installed badge.'
    Assert-WelcomeWindow $desktopLink
    $null = [xml]((& $target --list-recent | Out-String))
    Assert-That ($LASTEXITCODE -eq 0) 'Custom-location executable could not read its profile.'
    # A subsequent ZIP update follows the GUI install to the same location.
    & $install @argsInstall
    Assert-That ((Read-LEInstallation).desktopShortcut -ceq $desktopLink -and (Test-Path -LiteralPath $desktopLink)) 'ZIP update lost the desktop shortcut.'
    # A Western Windows PowerShell 5.1 host falls back to Windows-1252 when the script has no BOM.
    $westernEncoding = [Text.Encoding]::GetEncoding(1252)
    $shimText = Get-LECommandShim $chosen
    Assert-That ([IO.File]::ReadAllText($command, $westernEncoding) -ceq $shimText) 'The new command loses its installation path under Windows-1252.'
    # Recreate the previous installer's command and verify Setup repairs it on upgrade.
    [IO.File]::WriteAllText($command, $shimText, [Text.UTF8Encoding]::new($false))
    Invoke-TestSetup
    Assert-That ([IO.File]::ReadAllText($command, $westernEncoding) -ceq $shimText) 'Setup did not repair the previous BOM-less command under Windows-1252.'
    Assert-That ((& $command -PrepareOnly).Launcher -ceq $target) 'Upgrade or CLI lost the custom directory.'
    $uninstall = Join-Path $chosen 'uninstall.ps1'
    $key = $hive.OpenSubKey($regPath)
    try {
        $registeredCommand = $key.GetValue('UninstallString')
        Assert-That ($key.GetValue('InstallLocation') -ceq $chosen -and $registeredCommand.Contains($uninstall)) 'Windows app registration has the wrong uninstall location.'
    } finally { $key.Dispose() }
    $parts = [regex]::Match($registeredCommand, '^"([^"]+)" (.+)$')
    Assert-That $parts.Success 'Invalid Windows uninstall command.'
    $record = Join-Path $data 'App\installation.xml'
    $installedRecord = [IO.File]::ReadAllBytes($record)
    $remover = Start-Process -FilePath $parts.Groups[1].Value -ArgumentList $parts.Groups[2].Value -WindowStyle Hidden -PassThru
    try { Assert-That ($remover.WaitForExit(30000) -and $remover.ExitCode -eq 0) 'Windows registered uninstall failed.' }
    finally { $remover.Dispose() }
    Assert-That (-not $hive.OpenSubKey($regPath) -and -not (Test-Path -LiteralPath $target) -and -not (Test-Path -LiteralPath $desktopLink)) 'EXE, Windows app entry or desktop shortcut survived uninstall.'
    Write-LEFile $record $installedRecord
    Invoke-TestSetup
    Assert-That ((Test-Path -LiteralPath $target) -and (Test-Path -LiteralPath $desktopLink)) 'Repair did not restore the installation and the selected desktop shortcut.'
    Invoke-TestSetup -Tasks '!desktopicon'
    Assert-That (-not (Test-Path -LiteralPath $desktopLink) -and -not (Read-LEInstallation).desktopShortcut) 'Deselecting the task kept the managed link.'
    & $uninstall

    $oldInstall = $install
    if ($LegacyBundle) {
        $legacy = Join-Path $testDir 'Previous release'
        Expand-Archive -LiteralPath $LegacyBundle -DestinationPath $legacy
        $oldInstall = Join-Path $legacy 'install.ps1'
    }
    & $oldInstall @argsInstall
    [IO.File]::Copy((Join-Path $programs 'LightEdit.lnk'), $pinPath)
    # A personal or synced desktop entry can already use the preferred name.
    [IO.File]::WriteAllText($desktopLink, 'user-owned')
    Invoke-TestSetup -Tasks 'desktopicon'
    $alternateLink = Join-Path $testDesktop 'LightEdit (2).lnk'
    Assert-That ((Read-LEInstallation).desktopShortcut -ceq $alternateLink -and [IO.File]::ReadAllText($desktopLink) -ceq 'user-owned') 'Setup overwrote an existing desktop entry.'
    Assert-That ((Get-LEApp (Read-LEInstallation)) -ceq (Join-Path $data 'App')) 'ZIP upgrade changed the previous directory.'
    Invoke-TestSetup $chosen $IdeHome
    Assert-That ((Get-LEShortcutItem $shell $pinPath).GetLink.Path -ceq $target -and (& $command -PrepareOnly).Launcher -ceq $target) 'Moving an installation lost the pin or CLI.'
    Assert-That ((Read-LEInstallation).desktopShortcut -ceq $alternateLink -and (Get-LEShortcutItem $shell $alternateLink).GetLink.Path -ceq $target) 'Moving an installation lost the selected desktop shortcut.'
    Assert-That (-not (Test-Path -LiteralPath $exe) -and (Test-Path -LiteralPath $preferences)) 'Move left the previous launcher or removed preferences.'
    if ($WithEditor) {
        & (Join-Path $PSScriptRoot 'editor-smoke.ps1') -IdeHome $IdeHome -Profile $profile -Projects $roots -TestDir $testDir -CommandPath $command
    }
    $repurposed = (Get-LEShortcutItem $shell $alternateLink).GetLink
    $repurposed.Arguments = '--user-customized'
    $repurposed.Save($alternateLink)
    & $uninstall
    Assert-That ((Test-Path -LiteralPath $alternateLink) -and [IO.File]::ReadAllText($desktopLink) -ceq 'user-owned') 'Uninstall removed a personal desktop shortcut.'
    Assert-That (-not (Read-LEInstallation) -and (Test-Path (Join-Path $data 'App\user-note.txt'))) 'Uninstall removed unrelated data.'
    Write-Output "PASS: Setup.exe, IDE validation, custom path, ZIP upgrades, relocation, desktop shortcut, taskbar pin and Windows uninstall registration."
} finally { $hive.Dispose() }
