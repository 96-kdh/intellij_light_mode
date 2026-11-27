$ErrorActionPreference = 'Stop'

function Get-LEData {
    Join-Path $env:LOCALAPPDATA 'LightEditWindows'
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

function Invoke-LELocked([scriptblock]$Action) {
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $key = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes((Get-LEData).ToUpperInvariant()))).Replace('-','') }
    finally { $sha.Dispose() }
    $mutex = [Threading.Mutex]::new($false, "Local\LightEditFolder-$key")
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

function Find-LEIde([string]$IdeHome, [string]$Build) {
    if (-not $IdeHome) { $IdeHome = $env:LIGHTEDIT_IDEA_HOME }
    if ($IdeHome) { $candidates = @($IdeHome) }
    else {
        $candidates = @(foreach ($root in @("$env:ProgramFiles\JetBrains", "$env:LOCALAPPDATA\Programs", "$env:LOCALAPPDATA\JetBrains\Toolbox\apps")) {
            if (-not [IO.Directory]::Exists($root)) { continue }
            foreach ($dir in (Get-ChildItem -LiteralPath $root -Directory -ErrorAction SilentlyContinue)) {
                $dir.FullName
                if ($dir.Name -match '^(IDEA|IntelliJ)') {
                    Get-ChildItem -Path (Join-Path $dir.FullName 'ch-*\*') -Directory -ErrorAction SilentlyContinue | ForEach-Object FullName
                }
            }
        })
        foreach ($hive in 'HKCU:', 'HKLM:') {
            $candidates += @(Get-ItemProperty -Path "$hive\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*" -ErrorAction SilentlyContinue |
                Where-Object { $_.DisplayName -like '*IntelliJ IDEA*' -and $_.InstallLocation } | ForEach-Object InstallLocation)
        }
    }
    $found = @(foreach ($dir in @($candidates | Where-Object { $_ } | ForEach-Object { [IO.Path]::GetFullPath($_).TrimEnd('\','/') } | Sort-Object -Unique)) {
        $infoFile = Join-Path $dir 'product-info.json'
        if (-not [IO.File]::Exists($infoFile)) { continue }
        try { $info = [IO.File]::ReadAllText($infoFile) | ConvertFrom-Json -ErrorAction Stop } catch { continue }
        $launch = $info.launch | Where-Object { $_.os -eq 'Windows' -and $_.arch -eq 'amd64' } | Select-Object -First 1
        if ($info.productCode -ne 'IU' -or $info.buildNumber -cne $Build -or -not $launch) { continue }
        $exe = Join-Path $dir $launch.launcherPath
        $java = Join-Path $dir $launch.javaExecutablePath
        if ([IO.File]::Exists($exe) -and [IO.File]::Exists($java)) {
            [pscustomobject]@{ Home=$dir; Launcher=$exe; Java=$java; Version=$info.version; DataDirectory=$info.dataDirectoryName }
        }
    })
    if ($found.Count -eq 1) { return $found[0] }
    if ($found.Count -gt 1) { throw "Several compatible IDEA installations were found. Select one with -IdeHome: $($found.Home -join ', ')" }
    throw "IntelliJ IDEA Ultimate IU-$Build for Windows x64 was not found. Pass its installation folder with -IdeHome."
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

function Remove-LEPlugin([string]$Plugins) {
    foreach ($jar in (Get-LEJarFiles $Plugins)) { [IO.File]::Delete($jar.FullName) }
    $dir = Join-Path $Plugins 'lightedit-folder'
    Remove-LEEmptyDir (Join-Path $dir 'lib')
    Remove-LEEmptyDir $dir
}

function Get-LECommandShim {
    @'
# LightEdit Folder managed command
[CmdletBinding(DefaultParameterSetName='Folders')]
param(
    [Parameter(Position=0, ValueFromRemainingArguments=$true, ParameterSetName='Folders')][string[]]$Folder,
    [Parameter(Mandatory=$true, ParameterSetName='Group')][string]$Group,
    [switch]$PrepareOnly
)
& (Join-Path $env:LOCALAPPDATA 'LightEditWindows\App\ij-light.ps1') @PSBoundParameters
'@
}

function Remove-LECommandShim([string]$Path) {
    if ([IO.File]::Exists($Path) -and [IO.File]::ReadAllText($Path) -eq (Get-LECommandShim)) { [IO.File]::Delete($Path) }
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
