$ErrorActionPreference = 'Stop'

function Get-LEData {
    Join-Path $env:LOCALAPPDATA 'LightEditWindows'
}

function Get-LEApp($Settings) {
    if ($Settings -and $Settings.installDir) { return [string]$Settings.installDir }
    Join-Path (Get-LEData) 'App'
}

function Test-LEAppFiles([string]$Directory) {
    if (-not [IO.Directory]::Exists($Directory)) { return $false }
    $names = 'LightEdit.exe','LightEdit-corner.ico','ij-light.ps1','common.ps1','uninstall.ps1','LICENSE','window-icons','.lightedit-install'
    foreach ($entry in [IO.Directory]::GetFileSystemEntries($Directory)) {
        $name = [IO.Path]::GetFileName($entry)
        if ($name -in $names -or $name -match '^lightedit-folder-.*\.(zip|jar)$') { return $true }
    }
    $false
}

function Assert-LEAppOwner($Settings) {
    # Older ZIPs always installed at the default and predate the ownership marker.
    if (-not $Settings.installDir) { return }
    $marker = Join-Path $Settings.installDir '.lightedit-install'
    # A removed application directory or an interrupted uninstall can leave just the stable manifest.
    if (-not [IO.File]::Exists($marker) -and -not (Test-LEAppFiles $Settings.installDir)) { return }
    if (-not [IO.File]::Exists($marker) -or [IO.File]::ReadAllText($marker) -ne (Get-LEData)) {
        throw "The recorded LightEdit directory does not belong to this installation: $($Settings.installDir)"
    }
}

function Read-LEInstallation {
    $path = Join-Path (Get-LEData) 'App\installation.xml'
    if ([IO.File]::Exists($path)) {
        $document = New-Object Xml.XmlDocument
        $document.XmlResolver = $null
        $document.Load($path)
        return $document.DocumentElement
    }
}

function Write-LEFile([string]$Path, [byte[]]$Bytes) {
    if ([IO.File]::Exists($Path) -and [Collections.StructuralComparisons]::StructuralEqualityComparer.Equals(
        [IO.File]::ReadAllBytes($Path), $Bytes)) { return }
    [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($Path))
    $temp = "$Path.$([guid]::NewGuid().ToString('N')).tmp"
    try {
        [IO.File]::WriteAllBytes($temp, $Bytes)
        if ([IO.File]::Exists($Path)) { [IO.File]::Replace($temp, $Path, [NullString]::Value) }
        else { [IO.File]::Move($temp, $Path) }
    } finally { [IO.File]::Delete($temp) }
}

function Write-LEText([string]$Path, [string]$Text) {
    Write-LEFile $Path ([Text.UTF8Encoding]::new($false).GetBytes($Text))
}

function Get-LEInstallKey {
    $sha = [Security.Cryptography.SHA256]::Create()
    try { [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes((Get-LEData).ToUpperInvariant()))).Replace('-','') }
    finally { $sha.Dispose() }
}

function Get-LEUninstallKey {
    'Software\Microsoft\Windows\CurrentVersion\Uninstall\LightEditFolder-' + (Get-LEInstallKey)
}

function Invoke-LELocked([scriptblock]$Action) {
    $mutex = [Threading.Mutex]::new($false, "Local\LightEditFolder-$(Get-LEInstallKey)")
    $held = $false
    try {
        try { $held = $mutex.WaitOne([TimeSpan]::FromMinutes(2)) }
        catch [Threading.AbandonedMutexException] { $held = $true }
        if (-not $held) { throw 'Another LightEdit installation or startup is taking longer than expected.' }
        & $Action
    } finally {
        if ($held) { $mutex.ReleaseMutex() }
        $mutex.Dispose()
    }
}

function Get-LESupportedIdes($Properties) {
    foreach ($pair in $Properties.supportedIdes.Split(',')) {
        $version, $build = $pair.Split(':')
        [pscustomobject]@{ version=$version; build=$build }
    }
}

function Get-LEProfileVersion($Settings) {
    if ($Settings.profileVersion) { return $Settings.profileVersion }
    $Settings.ideVersion
}

function Get-LEShortcutItem($Shell, [string]$Path) {
    if ([IO.File]::Exists($Path)) {
        $folder = $Shell.NameSpace([IO.Path]::GetDirectoryName($Path))
        if ($folder) { $folder.ParseName([IO.Path]::GetFileName($Path)) }
    }
}

function Test-LEDesktopShortcut($Shell, [string]$Path, [string[]]$Targets, [string]$AppId) {
    if ([IO.Path]::GetExtension($Path) -ine '.lnk') { return $false }
    $item = Get-LEShortcutItem $Shell $Path
    if (-not $item -or -not $item.IsLink -or $item.ExtendedProperty('System.AppUserModel.ID') -cne $AppId) { return $false }
    $shortcut = $item.GetLink
    return $shortcut.Path -in $Targets -and -not $shortcut.Arguments
}

function Get-LEWindowsArchitectures {
    if (-not [Environment]::Is64BitOperatingSystem) { throw 'LightEdit requires 64-bit Windows (x64 or ARM64). These IDEA versions have no 32-bit Windows runtime.' }
    # IsWow64Process2 reports the native machine even from an x86 shell or an emulated x64 process.
    if (-not ('LightEdit.NativeMachine' -as [type])) {
        Add-Type -Namespace LightEdit -Name NativeMachine -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("kernel32.dll", SetLastError=true)]
public static extern bool IsWow64Process2(System.IntPtr process, out ushort guest, out ushort native);
'@
    }
    [uint16]$guest = 0
    [uint16]$native = 0
    if (-not [LightEdit.NativeMachine]::IsWow64Process2([IntPtr](-1), [ref]$guest, [ref]$native)) { throw 'Could not identify the native Windows architecture.' }
    switch ([int]$native) {
        0x8664 { 'amd64' }
        0xaa64 {
            'aarch64'
            if ([Environment]::OSVersion.Version.Build -ge 22000) { 'amd64' }
        }
        default { throw 'LightEdit requires x64 or ARM64 Windows.' }
    }
}

function Find-LEIde([string]$IdeHome, [object[]]$SupportedIdes, [string]$PreferredHome) {
    $architectures = @(Get-LEWindowsArchitectures)
    if (-not $IdeHome) { $IdeHome = $env:LIGHTEDIT_IDEA_HOME }
    if ($IdeHome) { $candidates = @($IdeHome) }
    else {
        $nativePrograms = if ($env:ProgramW6432) { $env:ProgramW6432 } else { $env:ProgramFiles }
        $candidates = @(foreach ($root in @("$nativePrograms\JetBrains", "$env:LOCALAPPDATA\Programs", "$env:LOCALAPPDATA\JetBrains\Toolbox\apps")) {
            if (-not [IO.Directory]::Exists($root)) { continue }
            foreach ($dir in (Get-ChildItem -LiteralPath $root -Directory -ErrorAction SilentlyContinue)) {
                $dir.FullName
                if ($dir.Name -match '^(IDEA|IntelliJ)') {
                    Get-ChildItem -Path (Join-Path $dir.FullName 'ch-*\*') -Directory -ErrorAction SilentlyContinue | ForEach-Object FullName
                }
            }
        })
        foreach ($scope in 'CurrentUser','LocalMachine') {
            foreach ($view in 'Registry64','Registry32') {
                $hive = [Microsoft.Win32.RegistryKey]::OpenBaseKey($scope, $view)
                $uninstall = $hive.OpenSubKey('Software\Microsoft\Windows\CurrentVersion\Uninstall')
                try {
                    if ($uninstall) {
                        foreach ($name in $uninstall.GetSubKeyNames()) {
                            try { $product = $uninstall.OpenSubKey($name) }
                            catch [Security.SecurityException] { continue }
                            catch [UnauthorizedAccessException] { continue }
                            if (-not $product) { continue }
                            try {
                                if ($product.GetValue('DisplayName') -like '*IntelliJ IDEA*') { $candidates += $product.GetValue('InstallLocation') }
                            } finally { $product.Dispose() }
                        }
                    }
                } finally { if ($uninstall) { $uninstall.Dispose() }; $hive.Dispose() }
            }
        }
        $candidates += @(Get-Process -Name idea64 -ErrorAction SilentlyContinue | Where-Object Path |
            ForEach-Object { Split-Path -Parent (Split-Path -Parent $_.Path) })
        if ($PreferredHome) { $candidates += $PreferredHome }
    }
    $versions = @{}
    foreach ($target in $SupportedIdes) { $versions[$target.build] = $target.version }
    $detected = [Collections.Generic.List[string]]::new()
    $found = @(foreach ($dir in @($candidates | Where-Object { $_ } | ForEach-Object { [IO.Path]::GetFullPath($_).TrimEnd('\','/') } | Sort-Object -Unique)) {
        $infoFile = Join-Path $dir 'product-info.json'
        if (-not [IO.File]::Exists($infoFile)) { continue }
        try { $info = [IO.File]::ReadAllText($infoFile) | ConvertFrom-Json -ErrorAction Stop } catch { continue }
        $launch = $null
        foreach ($architecture in $architectures) {
            $launch = $info.launch | Where-Object { $_.os -eq 'Windows' -and $_.arch -eq $architecture } | Select-Object -First 1
            if ($launch) { break }
        }
        if ($info.productCode -in 'IU','IC' -or $IdeHome) {
            $arch = @($info.launch | Where-Object os -eq 'Windows' | ForEach-Object arch) -join ', '
            $detected.Add("$($info.productCode)-$($info.buildNumber) ($($info.version), $arch) in $dir")
        }
        if ($info.productCode -ne 'IU' -or -not $launch -or -not $versions.ContainsKey([string]$info.buildNumber) -or
            $versions[[string]$info.buildNumber] -cne $info.version) { continue }
        $exe = Join-Path $dir $launch.launcherPath
        $java = Join-Path $dir $launch.javaExecutablePath
        if ([IO.File]::Exists($exe) -and [IO.File]::Exists($java)) {
            [pscustomobject]@{ Home=$dir; Launcher=$exe; Java=$java; Version=$info.version; DataDirectory=$info.dataDirectoryName; Arch=$launch.arch }
        }
    })
    if ($found.Count -eq 1) { return $found[0] }
    if (-not $IdeHome -and $PreferredHome) {
        $preferred = $found | Where-Object Home -eq $PreferredHome | Select-Object -First 1
        if ($preferred) { return $preferred }
    }
    if ($found.Count -gt 1) { throw "Several compatible IDEA installations were found. Select one with -IdeHome: $($found.Home -join ', ')" }
    $expected = ($SupportedIdes | ForEach-Object { "$($_.version) (IU-$($_.build))" }) -join ' or '
    $details = if ($detected.Count) { "Detected: $($detected -join '; ')." }
        elseif ($IdeHome) { "No valid product-info.json found in $IdeHome." }
        else { 'No IntelliJ IDEA installation found in the search locations.' }
    throw "LightEdit requires IntelliJ IDEA Ultimate for Windows ($($architectures -join ' or ')): $expected. $details Select the folder containing product-info.json."
}

function Initialize-LEProfile([string]$Profile, [string]$NormalConfig, [string]$Preset) {
    $config = Join-Path $Profile 'config'
    [void][IO.Directory]::CreateDirectory($config)
    $properties = Join-Path $Profile 'idea.properties'
    $lines = @(foreach ($kind in 'config','system','plugins','log') { "idea.$kind.path=$((Join-Path $Profile $kind).Replace('\','/'))" })
    $lines += 'lightedit.folder.shared=true'
    if (-not [IO.File]::Exists($properties)) {
        # Java properties files use ISO-8859-1. Escaped UTF-16 code units also cover non-ASCII user names.
        $encoded = [regex]::Replace(($lines -join [Environment]::NewLine), '[^\x00-\x7f]', {
            param($m) '\u{0:X4}' -f [int][char]$m.Value
        })
        Write-LEText $properties $encoded
    }
    $marker = Join-Path $config 'lightedit-launcher-initialized'
    if (-not [IO.File]::Exists($marker)) {
        $files = @('disabled_plugins.txt','options\editor-font.xml','options\colors.scheme.xml','options\laf.xml','options\keymap.xml','options\ui.lnf.xml','options\markdown.xml')
        foreach ($dir in 'colors','keymaps') {
            $path = Join-Path $NormalConfig $dir
            if ([IO.Directory]::Exists($path)) {
                $files += @(Get-ChildItem -LiteralPath $path -File | ForEach-Object { Join-Path $dir $_.Name })
            }
        }
        foreach ($relative in $files) {
            $source = Join-Path $NormalConfig $relative
            $target = Join-Path $config $relative
            if ([IO.File]::Exists($source) -and -not [IO.File]::Exists($target)) { Write-LEFile $target ([IO.File]::ReadAllBytes($source)) }
        }
        Write-LEFile $marker ([byte[]]@())
    }
    $disabled = Join-Path $config 'disabled_plugins.txt'
    $module = 'com.intellij.modules.ultimate'
    $plugins = @(if ([IO.File]::Exists($disabled)) { [IO.File]::ReadAllLines($disabled) })
    if ($Preset -eq 'Light' -and $module -cnotin $plugins) {
        Write-LEText $disabled ((($plugins + $module) -join [Environment]::NewLine) + [Environment]::NewLine)
    } elseif ($Preset -eq 'Standard' -and $module -cin $plugins) {
        Write-LEText $disabled ((@($plugins | Where-Object { $_ -cne $module }) -join [Environment]::NewLine))
    }
}

function Get-LEJarFiles([string]$Plugins) {
    $lib = Join-Path $Plugins 'lightedit-folder\lib'
    if ([IO.Directory]::Exists($lib)) {
        Get-ChildItem -LiteralPath $lib -File | Where-Object { $_.Name -cmatch '^lightedit-folder-\d+\.\d+\.\d+\.jar$' }
    }
}

function Test-LEProfileOpen([string]$Config) {
    $lock = Join-Path $Config '.lock'
    if (-not [IO.File]::Exists($lock)) { return $false }
    $processId = 0
    if (-not [int]::TryParse([IO.File]::ReadAllText($lock).Trim(), [ref]$processId)) { return $true }
    return (Get-Process -Id $processId -ErrorAction SilentlyContinue).ProcessName -eq 'idea64'
}

function Remove-LEEmptyDir([string]$Path) {
    if ([IO.Directory]::Exists($Path) -and [IO.Directory]::GetFileSystemEntries($Path).Length -eq 0) { [IO.Directory]::Delete($Path) }
}

# Remove only files installed by this product. The stable installation.xml is managed separately.
function Remove-LEAppFiles([string]$App) {
    $icons = Join-Path $App 'window-icons'
    if ([IO.Directory]::Exists($icons)) {
        foreach ($file in (Get-ChildItem -LiteralPath $icons -File | Where-Object Name -CMatch '^(badge-[0-9a-f]{16}\.ico|lightedit(-(?:16|20|24|32|40|48|64|128))?\.png)$')) {
            [IO.File]::Delete($file.FullName)
        }
        Remove-LEEmptyDir $icons
    }
    if (-not [IO.Directory]::Exists($App)) { return }
    foreach ($file in (Get-ChildItem -LiteralPath $App -File | Where-Object Name -CMatch '^lightedit-folder-\d+\.\d+\.\d+\.(zip|jar)$')) {
        [IO.File]::Delete($file.FullName)
    }
    foreach ($name in 'LightEdit.exe','LightEdit-corner.ico','ij-light.ps1','common.ps1','uninstall.ps1','LICENSE','.lightedit-install') {
        [IO.File]::Delete((Join-Path $App $name))
    }
    Remove-LEEmptyDir $App
}

function Remove-LEPlugin([string]$Plugins) {
    foreach ($jar in (Get-LEJarFiles $Plugins)) { [IO.File]::Delete($jar.FullName) }
    $dir = Join-Path $Plugins 'lightedit-folder'
    Remove-LEEmptyDir (Join-Path $dir 'lib')
    Remove-LEEmptyDir $dir
}

function Get-LECommandShim([string]$App) {
    $template = @'
# LightEdit Folder managed command
[CmdletBinding(DefaultParameterSetName='Folders')]
param(
    [Parameter(Position=0, ValueFromRemainingArguments=$true, ParameterSetName='Folders')][string[]]$Folder,
    [Parameter(Mandatory=$true, ParameterSetName='Group')][string]$Group,
    [switch]$PrepareOnly
)
& (Join-Path $env:LOCALAPPDATA 'LightEditWindows\App\ij-light.ps1') @PSBoundParameters
'@
    if (-not $App -or $App -eq (Get-LEApp)) { return $template }
    $scriptPath = (Join-Path $App 'ij-light.ps1').Replace("'", "''")
    $template.Replace('(Join-Path $env:LOCALAPPDATA ''LightEditWindows\App\ij-light.ps1'')', "'$scriptPath'")
}

function Remove-LECommandShim([string]$Path, [string]$App) {
    if ([IO.File]::Exists($Path) -and [IO.File]::ReadAllText($Path) -eq (Get-LECommandShim $App)) { [IO.File]::Delete($Path) }
}

function Assert-LENoQueuedUpdate([string]$System) {
    $marker = Join-Path $System 'plugins\lightedit-folder.pending'
    if ([IO.File]::Exists($marker) -and [IO.File]::Exists((Join-Path $System 'plugins\action.script'))) {
        throw 'A LightEdit upgrade is queued. Start and close this IDEA profile once before removing its plugin.'
    }
    if ([IO.File]::Exists($marker)) { [IO.File]::Delete($marker) }
}

function Set-LEPluginFiles([string]$Plugins, [string]$JarName, [byte[]]$Bytes) {
    if ($JarName -cnotmatch '^lightedit-folder-\d+\.\d+\.\d+\.jar$') { throw 'Invalid pending LightEdit plugin file.' }
    Write-LEFile (Join-Path $Plugins "lightedit-folder\lib\$JarName") $Bytes
    foreach ($old in (Get-LEJarFiles $Plugins | Where-Object { $_.Name -ne $JarName })) { [IO.File]::Delete($old.FullName) }
}

function Complete-LEPendingUpdate([string]$Profile, [string]$App) {
    $pending = Join-Path $Profile 'pending-plugin.txt'
    if (-not [IO.File]::Exists($pending) -or (Test-LEProfileOpen (Join-Path $Profile 'config'))) { return }
    $jar = [IO.File]::ReadAllText($pending).Trim()
    if ($jar -cnotmatch '^lightedit-folder-\d+\.\d+\.\d+\.jar$') { throw 'Invalid pending LightEdit plugin file.' }
    Set-LEPluginFiles (Join-Path $Profile 'plugins') $jar ([IO.File]::ReadAllBytes((Join-Path $App $jar)))
    [IO.File]::Delete($pending)
}

function Get-LEPendingPreset([string]$Profile) {
    $path = Join-Path $Profile 'pending-preset.txt'
    if (-not [IO.File]::Exists($path)) { return }
    $value = [IO.File]::ReadAllText($path).Trim()
    if ($value -cnotin 'Light','Standard') { throw 'Invalid pending LightEdit memory preset.' }
    $value
}

function Complete-LEPendingPreset([string]$Profile) {
    $value = Get-LEPendingPreset $Profile
    if (-not $value -or (Test-LEProfileOpen (Join-Path $Profile 'config'))) { return }
    $file = Join-Path (Get-LEData) 'App\installation.xml'
    $document = [Xml.XmlDocument]::new()
    $document.XmlResolver = $null
    $document.Load($file)
    Initialize-LEProfile $Profile $document.installation.normalConfig $value
    $document.installation.memoryPreset = $value
    Write-LEText $file $document.OuterXml
    [IO.File]::Delete((Join-Path $Profile 'pending-preset.txt'))
}
