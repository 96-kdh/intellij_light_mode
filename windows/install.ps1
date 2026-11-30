[CmdletBinding()]
param(
    [string]$IdeHome, [string]$IdeaConfigPath, [string]$IdeaSystemPath, [string]$IdeaPluginsPath,
    [ValidateSet('Light','Standard')][string]$MemoryPreset,
    [switch]$IntegrateIdea, [switch]$InstallCommand,
    [string]$IconPath, [string]$ProgramsDirectory, [string]$InstallDir, [switch]$RegisterUninstall,
    [string]$DesktopDirectory
)

. (Join-Path $PSScriptRoot 'common.ps1')
$requested = @{} + $PSBoundParameters
$releaseFile = Join-Path $PSScriptRoot 'release.json'
if (-not [IO.File]::Exists($releaseFile)) {
    $root = Split-Path $PSScriptRoot -Parent
    $props = ConvertFrom-StringData ([IO.File]::ReadAllText((Join-Path $root 'gradle.properties')))
    $devIde = Find-LEIde $IdeHome (Get-LESupportedIdes $props) (Read-LEInstallation).ideaHome
    & (Join-Path $PSScriptRoot 'package.ps1') -IdeHome $devIde.Home
    $requested['IdeHome'] = $devIde.Home
    & (Join-Path $root "build\windows\bundle\$($props.pluginVersion)\install.ps1") @requested
    return
}
$release = [IO.File]::ReadAllText($releaseFile) | ConvertFrom-Json
if ($release.pluginVersion -cnotmatch '^\d+\.\d+\.\d+$') { throw 'Invalid release version.' }
$data = Get-LEData
$stem = "lightedit-folder-$($release.pluginVersion)"
$archiveName = "$stem.zip"
$jarName = "$stem.jar"
$commandPath = Join-Path $env:USERPROFILE 'bin\ij-light.ps1'

function Invoke-WindowsSetup([string]$SystemPath, [string[]]$SetupArgs) {
    # The JBR 21 Windows launcher decodes command line arguments in the system code page.
    $values = @($ide.Home, $appId, $SystemPath) + $SetupArgs
    $payload = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(($values -join [char]0)))
    Push-Location -LiteralPath $app
    try {
        & $ide.Java '-Xmx160m' '--module-path' $jarName '--module' 'lightedit.folder/org.lighteditfolder.WindowsSetupLauncher' $payload
        if ($LASTEXITCODE -ne 0) { throw "Windows setup failed: $($SetupArgs[0])" }
    } finally { Pop-Location }
}

function Install-Plugin([string]$Config, [string]$System, [string]$Plugins, [switch]$Dedicated) {
    $target = Join-Path $Plugins "lightedit-folder\lib\$jarName"
    $old = @(Get-LEJarFiles $Plugins | Where-Object { $_.Name -ne $jarName })
    $marker = Join-Path $System 'plugins\lightedit-folder.pending'
    $pending = ''
    if ([IO.File]::Exists($marker)) {
        if ([IO.File]::Exists((Join-Path $System 'plugins\action.script'))) { $pending = [IO.File]::ReadAllText($marker).Trim() }
        else { [IO.File]::Delete($marker) }
    }
    $dedicatedPending = $Dedicated -and [IO.File]::Exists((Join-Path $profile 'pending-plugin.txt'))
    if (-not $dedicatedPending -and -not $pending -and -not $old -and [IO.File]::Exists($target) -and [Collections.StructuralComparisons]::StructuralEqualityComparer.Equals(
        [IO.File]::ReadAllBytes($target), $jarBytes)) { return }
    if ($Dedicated -and (Test-LEProfileOpen $Config)) {
        # The next cold launcher owns this directory before it starts the JVM.
        Write-LEText (Join-Path $profile 'pending-plugin.txt') $jarName
        Write-Output "LightEdit plugin update queued for the next start: $Config"
    } elseif ($pending -or (Test-LEProfileOpen $Config)) {
        $stage = @('stage', (Join-Path $app $archiveName), $Plugins)
        if ($pending -and $pending -ne $jarName) { $stage += $pending }
        Invoke-WindowsSetup $System $stage
        Write-LEText $marker $jarName
        Write-Output "Plugin update queued for the next IDEA start: $Config"
    } else {
        Set-LEPluginFiles $Plugins $jarName $jarBytes
        if ($Dedicated) { [IO.File]::Delete((Join-Path $profile 'pending-plugin.txt')) }
    }
}

Invoke-LELocked {
    $prior = Read-LEInstallation
    if ($prior) { Assert-LEAppOwner $prior }
    $ide = Find-LEIde $IdeHome $release.supportedIdes $prior.ideaHome
    $oldApp = Get-LEApp $prior
    $app = if ($InstallDir) { [IO.Path]::GetFullPath($InstallDir).TrimEnd('\','/') } else { $oldApp }
    if (-not [IO.Path]::IsPathRooted($app) -or $app -eq [IO.Path]::GetPathRoot($app).TrimEnd('\')) { throw 'Select a dedicated application folder.' }
    $moving = $prior -and $oldApp -ne $app
    $exe = Join-Path $app 'LightEdit.exe'
    $oldExe = Join-Path $oldApp 'LightEdit.exe'
    $activeIcon = Join-Path $app 'LightEdit-corner.ico'
    $ownership = Join-Path $app '.lightedit-install'
    $claimed = [IO.File]::Exists($ownership) -and [IO.File]::ReadAllText($ownership) -eq $data
    if ((-not $prior -or $moving) -and -not $claimed -and [IO.Directory]::Exists($app)) {
        # The default folder may also contain the stable manifest and unrelated user files.
        $occupied = if ($app -eq (Get-LEApp)) { Test-LEAppFiles $app } else { [IO.Directory]::GetFileSystemEntries($app).Length -gt 0 }
        if ($occupied) { throw "Choose an empty folder for the new installation: $app" }
    }
    $profileVersion = if ($prior) { Get-LEProfileVersion $prior } else { $ide.Version }
    $profile = Join-Path $data "$profileVersion\shared"
    if ($moving) {
        if ((Test-LEProfileOpen (Join-Path $profile 'config')) -or ($prior.integrateIdea -eq 'true' -and (Test-LEProfileOpen $prior.normalConfig))) {
            throw 'Save and close the affected IDEA windows before changing the installation folder.'
        }
        if ($prior.integrateIdea -eq 'true') { Assert-LENoQueuedUpdate $prior.normalSystem }
        if ([IO.File]::Exists($oldExe)) { [IO.File]::Open($oldExe, 'Open', 'Read', 'None').Dispose() }
    }
    if ($prior -and $prior.ideVersion -ne $ide.Version -and (Test-LEProfileOpen (Join-Path $profile 'config'))) {
        throw 'Save and close the running LightEdit windows before switching the shared profile to a different IDEA build.'
    }
    if (-not $IdeaConfigPath) { $IdeaConfigPath = if ($prior) { $prior.normalConfig } else { Join-Path $env:APPDATA "JetBrains\$($ide.DataDirectory)" } }
    if (-not $IdeaSystemPath) { $IdeaSystemPath = if ($prior) { $prior.normalSystem } else { Join-Path $env:LOCALAPPDATA "JetBrains\$($ide.DataDirectory)" } }
    if (-not $IdeaPluginsPath) { $IdeaPluginsPath = if ($prior -and -not $requested.ContainsKey('IdeaConfigPath')) { $prior.normalPlugins } else { Join-Path $IdeaConfigPath 'plugins' } }
    $normalConfig = [IO.Path]::GetFullPath($IdeaConfigPath)
    $normalSystem = [IO.Path]::GetFullPath($IdeaSystemPath)
    $normalPlugins = [IO.Path]::GetFullPath($IdeaPluginsPath)
    foreach ($pair in @(@($normalConfig,'config'),@($normalSystem,'system'),@($normalPlugins,'plugins'))) {
        if ($pair[0].TrimEnd('\') -eq (Join-Path $profile $pair[1])) { throw 'The normal IDEA and LightEdit profile paths must be distinct.' }
    }
    $pendingPreset = Get-LEPendingPreset $profile
    if (-not $MemoryPreset) { $MemoryPreset = if ($pendingPreset) { $pendingPreset } elseif ($prior) { $prior.memoryPreset } else { 'Light' } }
    $integrate = if ($requested.ContainsKey('IntegrateIdea')) { [bool]$IntegrateIdea } else { $prior -and $prior.integrateIdea -eq 'true' }
    $command = if ($requested.ContainsKey('InstallCommand')) { [bool]$InstallCommand } else { $prior -and $prior.installCommand -eq 'true' }
    $detachOld = $prior -and $prior.integrateIdea -eq 'true' -and (-not $integrate -or $prior.normalPlugins -ne $normalPlugins)
    if ($detachOld -and (Test-LEProfileOpen $prior.normalConfig)) { throw 'Close the previously integrated normal IDEA before removing its plugin.' }
    if ($command -and [IO.File]::Exists($commandPath) -and [IO.File]::ReadAllText($commandPath) -notin @((Get-LECommandShim $oldApp), (Get-LECommandShim $app))) {
        throw "The command path already belongs to another script: $commandPath"
    }

    if (-not $ProgramsDirectory) { $ProgramsDirectory = if ($prior) { $prior.programsDirectory } else { [Environment]::GetFolderPath('Programs') } }
    $programs = [IO.Path]::GetFullPath($ProgramsDirectory)
    [void][IO.Directory]::CreateDirectory($programs)
    $shell = New-Object -ComObject Shell.Application
    $link = Join-Path $programs 'LightEdit.lnk'
    $targets = if ($prior) { @($oldExe,$exe) } else { @($exe) }
    if ([IO.File]::Exists($link) -and (Get-LEShortcutItem $shell $link).GetLink.Path -notin $targets) { $link = Join-Path $programs 'LightEdit Folder.lnk' }
    if ([IO.File]::Exists($link) -and (Get-LEShortcutItem $shell $link).GetLink.Path -notin $targets) { throw "Shortcut name in use: $link" }
    $appId = if ($prior) { $prior.appId } else { 'LightEditFolder.Editor' }
    $shortcutId = ''
    if ([IO.File]::Exists($link)) {
        $item = Get-LEShortcutItem $shell $link
        if ($item) { $shortcutId = [string]$item.ExtendedProperty('System.AppUserModel.ID') }
        if (-not $prior -and $shortcutId -cmatch '^[A-Za-z0-9._-]{1,128}$') { $appId = $shortcutId }
    }

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $sourceArchive = Join-Path $PSScriptRoot $archiveName
    $zip = [IO.Compression.ZipFile]::OpenRead($sourceArchive)
    try {
        $entry = $zip.GetEntry("lightedit-folder/lib/$jarName")
        if (-not $entry -or @($zip.Entries | Where-Object { $_.Name }).Count -ne 1) { throw "Unexpected plugin ZIP contents: $archiveName" }
        $stream = $entry.Open()
        $bytes = [IO.MemoryStream]::new()
        try { $stream.CopyTo($bytes); $jarBytes = $bytes.ToArray() }
        finally { $bytes.Dispose(); $stream.Dispose() }
    } finally { $zip.Dispose() }
    $userIcon = Join-Path $data 'User\icon.ico'
    Add-Type -AssemblyName System.Drawing
    if ($IconPath) {
        $inputIcon = (Resolve-Path -LiteralPath $IconPath).Path
        $probe = [Drawing.Icon]::new($inputIcon, 256, 256)
        $probe.Dispose()
        Write-LEFile $userIcon ([IO.File]::ReadAllBytes($inputIcon))
    }
    $bundledExe = Join-Path $PSScriptRoot 'LightEdit.exe'
    $iconArgs = @('--make-icon', $ide.Launcher)
    if ([IO.File]::Exists($userIcon)) { $iconArgs += $userIcon }
    $encoded = & $bundledExe @iconArgs | Out-String
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($encoded)) { throw 'Could not prepare the LightEdit launcher icon.' }
    $raw = [Convert]::FromBase64String($encoded)
    Write-LEText $ownership $data
    # Explorer caches by icon path and index. Give each distinct icon its own shell location.
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $digest = [BitConverter]::ToString($sha.ComputeHash($raw)).Replace('-','').ToLowerInvariant() }
    finally { $sha.Dispose() }
    $shellIconName = "badge-$($digest.Substring(0,16)).ico"
    $shellIcon = Join-Path $app "window-icons\$shellIconName"
    Write-LEFile $shellIcon $raw
    Write-LEFile $activeIcon $raw
    $pngFrames = @{}
    # GDI+ on .NET Framework does not reliably decode PNG-compressed ICO frames.
    $count = [BitConverter]::ToUInt16($raw, 4)
    if (6 + 16 * $count -gt $raw.Length) { throw 'Invalid icon directory.' }
    for ($i = 0; $i -lt $count; $i++) {
        $record = 6 + 16 * $i
        $offset = [BitConverter]::ToUInt32($raw, $record + 12)
        $length = [BitConverter]::ToUInt32($raw, $record + 8)
        if ([long]$offset + $length -gt $raw.Length -or $length -lt 8) { throw 'Invalid icon frame.' }
        if ([BitConverter]::ToUInt32($raw, $offset) -eq 0x474e5089 -and $raw[$record] -eq $raw[$record+1]) {
            $pixels = if ($raw[$record] -eq 0) { 256 } else { [int]$raw[$record] }
            $frame = [byte[]]::new($length)
            [Array]::Copy($raw, $offset, $frame, 0, $length)
            $pngFrames[$pixels] = $frame
        }
    }
    foreach ($size in 16,20,24,32,40,48,64,128,256) {
        $name = if ($size -eq 256) { 'lightedit.png' } else { "lightedit-$size.png" }
        $png = Join-Path $app "window-icons\$name"
        if ($pngFrames.ContainsKey($size)) {
            Write-LEFile $png $pngFrames[$size]
        } else {
            $icon = [Drawing.Icon]::new($activeIcon, $size, $size)
            $nativeIcon = [Drawing.Icon]::FromHandle($icon.Handle)
            $bitmap = $nativeIcon.ToBitmap()
            $scaled = [Drawing.Bitmap]::new($bitmap, $size, $size)
            $bytes = [IO.MemoryStream]::new()
            try { $scaled.Save($bytes, [Drawing.Imaging.ImageFormat]::Png); Write-LEFile $png ($bytes.ToArray()) }
            finally { $bytes.Dispose(); $scaled.Dispose(); $bitmap.Dispose(); $nativeIcon.Dispose(); $icon.Dispose() }
        }
    }
    Write-LEFile $exe ([IO.File]::ReadAllBytes($bundledExe))
    foreach ($name in 'ij-light.ps1','common.ps1','uninstall.ps1','LICENSE') {
        Write-LEFile (Join-Path $app $name) ([IO.File]::ReadAllBytes((Join-Path $PSScriptRoot $name)))
    }
    Write-LEFile (Join-Path $app $archiveName) ([IO.File]::ReadAllBytes($sourceArchive))
    Write-LEFile (Join-Path $app $jarName) $jarBytes
    if ($detachOld) { Assert-LENoQueuedUpdate $prior.normalSystem; Remove-LEPlugin $prior.normalPlugins }
    Initialize-LEProfile $profile $normalConfig $MemoryPreset
    Install-Plugin (Join-Path $profile 'config') (Join-Path $profile 'system') (Join-Path $profile 'plugins') -Dedicated
    if ($integrate) { Install-Plugin $normalConfig $normalSystem $normalPlugins }
    $settings = [ordered]@{
        pluginVersion=$release.pluginVersion; ideaHome=$ide.Home; ideVersion=$ide.Version; profileVersion=$profileVersion; launcher=$ide.Launcher
        normalConfig=$normalConfig; normalSystem=$normalSystem; normalPlugins=$normalPlugins; memoryPreset=$MemoryPreset
        integrateIdea=([bool]$integrate).ToString().ToLowerInvariant(); installCommand=([bool]$command).ToString().ToLowerInvariant()
        appId=$appId; programsDirectory=$programs; shellIcon=$shellIconName; installDir=$app
        registerUninstall=([bool]($RegisterUninstall -or ($prior -and $prior.registerUninstall -eq 'true'))).ToString().ToLowerInvariant()
    }
    if ($pendingPreset -and $requested.ContainsKey('MemoryPreset') -and (Get-LEPendingPreset $profile) -ceq $pendingPreset) {
        [IO.File]::Delete((Join-Path $profile 'pending-preset.txt'))
    }
    if ($command) {
        # Windows PowerShell 5.1 uses the system ANSI code page for scripts without a BOM.
        $encoding = [Text.UTF8Encoding]::new($true)
        $shimText = Get-LECommandShim $app
        Write-LEFile $commandPath ($encoding.GetPreamble() + $encoding.GetBytes($shimText))
    } elseif ($prior -and $prior.installCommand -eq 'true') { Remove-LECommandShim $commandPath $oldApp }
    # WScript.Shell can reject a TargetPath outside the current ANSI code page.
    # IPersistFile and ShellLinkObject write Unicode paths for both the link and its target.
    $tempLink = [IO.Path]::Combine($programs, ("LightEdit-" + [guid]::NewGuid().ToString('N') + '.lnk'))
    try {
        if ([IO.File]::Exists($link)) { [IO.File]::Copy($link, $tempLink) }
        else {
            $shellLink = [Activator]::CreateInstance([type]::GetTypeFromCLSID([guid]'00021401-0000-0000-C000-000000000046'))
            try {
                [void][Runtime.InteropServices.ComTypes.IPersistFile].GetMethod('Save').Invoke($shellLink, [object[]]@($tempLink, $true))
            } finally { [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($shellLink) }
        }
        $shortcut = (Get-LEShortcutItem $shell $tempLink).GetLink
        $shortcut.Path = $exe
        $shortcut.Arguments = ''
        $shortcut.WorkingDirectory = $env:USERPROFILE
        $shortcut.SetIconLocation($shellIcon, 0)
        $shortcut.Description = 'LightEdit'
        $shortcut.Save($tempLink)
        if ($shortcutId -cne $appId) { Invoke-WindowsSetup '' @('shortcut', $tempLink) }
        if ([IO.File]::Exists($link)) { [IO.File]::Replace($tempLink, $link, [NullString]::Value) }
        else { [IO.File]::Move($tempLink, $link) }
    } finally { [IO.File]::Delete($tempLink) }
    $changedItems = @($exe, $link)
    $pinned = Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar'
    if ([IO.Directory]::Exists($pinned)) {
        foreach ($file in (Get-ChildItem -LiteralPath $pinned -File -Filter '*.lnk')) {
            $pin = (Get-LEShortcutItem $shell $file.FullName).GetLink
            if ($pin.Path -notin $targets) { continue }
            $icon = ''
            $index = $pin.GetIconLocation([ref]$icon)
            if ($icon -ne $shellIcon -or $index -ne 0 -or $pin.Path -ne $exe) {
                $pin.Path = $exe
                $pin.SetIconLocation($shellIcon, 0)
                $pin.Save($file.FullName)
                $changedItems += $file.FullName
            }
        }
    }
    $previousDesktopLink = [string]$prior.desktopShortcut
    $ownedDesktopLink = if (Test-LEDesktopShortcut $shell $previousDesktopLink $targets $appId) { $previousDesktopLink }
    if (-not $requested.ContainsKey('DesktopDirectory') -and $previousDesktopLink) {
        $DesktopDirectory = [IO.Path]::GetDirectoryName($previousDesktopLink)
    }
    $desktopLink = ''
    if ($DesktopDirectory) {
        $desktop = [IO.Directory]::CreateDirectory($DesktopDirectory).FullName
        $desktopLink = Join-Path $desktop 'LightEdit.lnk'
        if ($ownedDesktopLink -and [IO.Path]::GetDirectoryName($ownedDesktopLink) -eq [IO.Path]::GetDirectoryName($desktopLink)) {
            $desktopLink = $ownedDesktopLink
            Write-LEFile $desktopLink ([IO.File]::ReadAllBytes($link))
        } else {
            for ($number = 2; Test-Path -LiteralPath $desktopLink; $number++) {
                $desktopLink = Join-Path $desktop "LightEdit ($number).lnk"
            }
        }
        $changedItems += $desktopLink
    }
    if ($ownedDesktopLink -and $ownedDesktopLink -ne $desktopLink) { [IO.File]::Delete($ownedDesktopLink) }
    $settings.desktopShortcut = $desktopLink
    $document = [Xml.XmlDocument]::new()
    $node = $document.AppendChild($document.CreateElement('installation'))
    foreach ($key in $settings.Keys) { $node.AppendChild($document.CreateElement($key)).InnerText = $settings[$key] }
    Write-LEText (Join-Path $data 'App\installation.xml') $document.OuterXml
    if ($settings.registerUninstall -eq 'true') {
        $hive = [Microsoft.Win32.RegistryKey]::OpenBaseKey('CurrentUser', 'Registry64')
        try {
            $key = $hive.CreateSubKey((Get-LEUninstallKey))
            try {
                $key.SetValue('DisplayName','LightEdit Folder')
                $key.SetValue('DisplayVersion',[string]$release.pluginVersion)
                $key.SetValue('DisplayIcon',$shellIcon)
                $key.SetValue('InstallLocation',$app)
                $ps = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
                $key.SetValue('UninstallString', ('"{0}" -NoProfile -WindowStyle Hidden -ExecutionPolicy RemoteSigned -File "{1}" -Interactive' -f $ps,(Join-Path $app 'uninstall.ps1')))
                $key.SetValue('NoModify',1,'DWord')
                $key.SetValue('NoRepair',1,'DWord')
            } finally { $key.Dispose() }
        } finally { $hive.Dispose() }
    }
    # Copy the completed Start menu link, including its AppUserModelID and versioned icon.
    if ($desktopLink -and $desktopLink -ne $ownedDesktopLink) { [IO.File]::Copy($link, $desktopLink, $false) }
    if ($moving) { Remove-LEAppFiles $oldApp }
    & $bundledExe --refresh-shell-icons @changedItems | Out-Null
    Write-Output "LightEdit $($release.pluginVersion) installed. Start menu: $link"
}
