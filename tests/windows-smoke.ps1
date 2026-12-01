[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Bundle,
    [Parameter(Mandatory=$true)][string]$IdeHome,
    [switch]$WithEditor, [string]$Setup, [string]$LegacyBundle
)
$ErrorActionPreference = 'Stop'
$bundlePath = (Resolve-Path -LiteralPath $Bundle).Path
if ($Setup) { $Setup = (Resolve-Path -LiteralPath $Setup).Path }
if ($LegacyBundle) { $LegacyBundle = (Resolve-Path -LiteralPath $LegacyBundle).Path }
$IdeHome = (Resolve-Path -LiteralPath $IdeHome).Path
$testDir = Join-Path ([IO.Path]::GetTempPath()) ('lightedit-smoke-' + [guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($testDir)
$marker = Join-Path $testDir '.lightedit-test'
[IO.File]::WriteAllText($marker, 'isolated-release-smoke')
$envNames = @('USERPROFILE','LOCALAPPDATA','APPDATA','LIGHTEDIT_IDEA_HOME','IDEA_PROPERTIES')
$saved = @{}
foreach ($name in $envNames) { $saved[$name] = [Environment]::GetEnvironmentVariable($name) }
function Assert-That($Test, [string]$Message) { if (-not $Test) { throw $Message } }
function Assert-WelcomeWindow([string]$EntryPoint, [switch]$Quick) {
    if (-not $WithEditor -and -not $Quick) {
        # The installer matrix also runs on fresh CI accounts without an initialized IDEA license.
        # Capture the actual icon invocation at the PowerShell boundary; -WithEditor exercises the real frame.
        $app = Get-LEApp (Read-LEInstallation)
        $script = Join-Path $app 'ij-light.ps1'
        $capture = Join-Path $app 'welcome-test-argument'
        $original = [IO.File]::ReadAllBytes($script)
        try {
            [IO.File]::WriteAllText($script, '[IO.File]::WriteAllText((Join-Path $PSScriptRoot "welcome-test-argument"), ($args -join " "))')
            $client = Start-Process -FilePath $EntryPoint -PassThru
            try { Assert-That ($client.WaitForExit(20000) -and $client.ExitCode -eq 0) 'Welcome launcher did not finish.' }
            finally { $client.Dispose() }
            Assert-That ([IO.File]::ReadAllText($capture) -ceq '-ShowWelcome') 'Shortcut did not request IDEA Welcome.'
        } finally {
            [IO.File]::WriteAllBytes($script, $original)
            [IO.File]::Delete($capture)
        }
        Assert-That ((& $script -ShowWelcome -PrepareOnly).Settings -eq (Join-Path $profile 'idea.properties')) 'Welcome selected the wrong IDE profile.'
        return
    }
    if (-not $Quick) {
        # Each fresh test profile has no data-sharing choice. Keep the smoke test noninteractive.
        [IO.File]::AppendAllText((Join-Path $profile 'idea.properties'), "`njb.consents.confirmation.enabled=false`n")
    }
    $client = Start-Process -FilePath $EntryPoint -PassThru
    $welcome = if ($Quick) { $client }
    try {
        $deadline = (Get-Date).AddSeconds(120)
        do {
            Start-Sleep -Milliseconds 250
            if (-not $welcome) {
                $lock = Join-Path $profile 'config\.lock'
                if ([IO.File]::Exists($lock)) {
                    $idText = [IO.File]::ReadAllText($lock).Trim()
                    if ($idText -match '^\d+$') { $welcome = Get-Process -Id ([int]$idText) -ErrorAction SilentlyContinue }
                }
            }
            if ($welcome) { $welcome.Refresh() }
        } until ($welcome.MainWindowTitle -eq 'Welcome to LightEdit' -or (Get-Date) -gt $deadline)
        Assert-That ($welcome.MainWindowTitle -eq 'Welcome to LightEdit') "The welcome screen did not open from $EntryPoint."
        Assert-That ($Quick -or $welcome.ProcessName -eq 'idea64') 'Expected the native IDEA welcome frame.'
        [void]$welcome.CloseMainWindow()
        Assert-That ($welcome.WaitForExit(30000)) 'Welcome screen did not close.'
    } finally {
        if ($Quick -and -not $client.HasExited -and $client.MainModule.FileName -eq (Join-Path (Get-LEApp (Read-LEInstallation)) 'LightEdit.exe')) {
            $client.Kill()
        }
        if ($welcome -and -not $Quick) {
            if (-not $welcome.HasExited -and $welcome.ProcessName -eq 'idea64' -and
                $profile.StartsWith($testDir + '\', [StringComparison]::OrdinalIgnoreCase) -and
                [IO.File]::ReadAllText((Join-Path $profile 'config\.lock')).Trim() -eq [string]$welcome.Id) {
                $welcome.Kill()
                [void]$welcome.WaitForExit(10000)
            }
            $welcome.Dispose()
        }
        $client.Dispose()
    }
}
# Windows PowerShell 5.1's filesystem provider truncates some IDEA cache paths.
# Walk only this validated fixture. Remove junctions as entries, without following them.
function Remove-TestEntry([string]$Entry) {
    $attrs = [IO.File]::GetAttributes($Entry)
    $dir = ($attrs -band [IO.FileAttributes]::Directory) -ne 0
    $link = ($attrs -band [IO.FileAttributes]::ReparsePoint) -ne 0
    if ($dir -and -not $link) {
        foreach ($child in [IO.Directory]::GetFileSystemEntries($Entry)) { Remove-TestEntry $child }
    }
    if (-not $link -and ($attrs -band [IO.FileAttributes]::ReadOnly)) {
        [IO.File]::SetAttributes($Entry, $attrs -band (-bnot [IO.FileAttributes]::ReadOnly))
    }
    if ($dir) { [IO.Directory]::Delete($Entry) } else { [IO.File]::Delete($Entry) }
}
$complete = $false
try {
    $env:USERPROFILE = Join-Path $testDir 'Test 사용자 🧪'
    $env:LOCALAPPDATA = Join-Path $env:USERPROFILE 'Local Data'
    $env:APPDATA = Join-Path $env:USERPROFILE 'Roaming Data'
    $env:LIGHTEDIT_IDEA_HOME = $IdeHome
    $programs = Join-Path $env:USERPROFILE 'Start Menu'
    $kit = Join-Path $testDir 'Unpacked bundle'
    $normal = Join-Path $testDir 'Custom IDEA config'
    $normalSystem = Join-Path $testDir 'Custom IDEA system'
    $normalPlugins = Join-Path $testDir 'Custom IDEA plugins'
    [void][IO.Directory]::CreateDirectory($normal)
    [IO.File]::WriteAllText((Join-Path $normal 'disabled_plugins.txt'), 'example.disabled')
    Expand-Archive -LiteralPath $bundlePath -DestinationPath $kit
    $install = Join-Path $kit 'install.ps1'
    $manifest = Get-Content -Raw -LiteralPath (Join-Path $kit 'release.json') | ConvertFrom-Json
    $actual = [IO.File]::ReadAllText((Join-Path $IdeHome 'product-info.json')) | ConvertFrom-Json
    . (Join-Path $kit 'common.ps1')
    $wrong = Join-Path $testDir 'Unsupported IDEA'
    [void][IO.Directory]::CreateDirectory($wrong)
    $launch = @{os='Windows'; arch='amd64'; launcherPath='placeholder'; javaExecutablePath='placeholder'}
    [IO.File]::WriteAllBytes((Join-Path $wrong 'placeholder'), [byte[]]@())
    $unsupported = @{productCode='IU'; version=$actual.version; buildNumber='252.0.0'; launch=@($launch)}
    [IO.File]::WriteAllText((Join-Path $wrong 'product-info.json'), ($unsupported | ConvertTo-Json -Depth 8))
    $mismatch = ''
    try { $null = Find-LEIde $wrong $manifest.supportedIdes } catch { $mismatch = $_.Exception.Message }
    Assert-That ($mismatch.Contains('Detected: IU-252.0.0') -and $mismatch.Contains("IU-$($actual.buildNumber)")) 'Build mismatch did not identify the installed and supported builds.'
    $unsupported.buildNumber = $actual.buildNumber
    $launch.arch = 'x86'
    [IO.File]::WriteAllText((Join-Path $wrong 'product-info.json'), ($unsupported | ConvertTo-Json -Depth 8))
    $mismatch = ''
    try { $null = Find-LEIde $wrong $manifest.supportedIdes } catch { $mismatch = $_.Exception.Message }
    Assert-That ($mismatch.Contains('x86') -and $mismatch.Contains('Detected: IU-')) 'A 32-bit IDEA runtime was accepted.'
    $argsInstall = @{ ProgramsDirectory=$programs; IdeaConfigPath=$normal; IdeaSystemPath=$normalSystem; IdeaPluginsPath=$normalPlugins; InstallCommand=$true }
    & $install @argsInstall
    $data = Join-Path $env:LOCALAPPDATA 'LightEditWindows'
    $profile = Join-Path $data "$($actual.version)\shared"
    $settings = Read-LEInstallation
    Assert-That ($settings.ideVersion -ceq $actual.version -and $settings.profileVersion -ceq $actual.version) 'Wrong runtime or shared profile selected.'
    $privatePlugins = Join-Path $profile 'config\disabled_plugins.txt'
    $jar = "lightedit-folder\lib\lightedit-folder-$($manifest.pluginVersion).jar"
    $command = Join-Path $env:USERPROFILE 'bin\ij-light.ps1'
    $exe = Join-Path $data 'App\LightEdit.exe'
    Assert-That ((& $command -PrepareOnly).Mode -eq 'Welcome') 'Empty CLI did not select the welcome screen.'
    Assert-That ((Test-Path -LiteralPath (Join-Path $profile "plugins\$jar")) -and -not (Test-Path $normalPlugins)) 'Default profile isolation failed.'
    Assert-That ('com.intellij.modules.ultimate' -cin [IO.File]::ReadAllLines($privatePlugins)) 'Light preset missing.'
    Assert-That ([IO.File]::ReadAllText((Join-Path $normal 'disabled_plugins.txt')) -ceq 'example.disabled') 'The normal plugin list changed.'
    Assert-That (Test-Path -LiteralPath (Join-Path $programs 'LightEdit.lnk')) 'Start menu shortcut missing.'
    $shell = New-Object -ComObject Shell.Application
    $shortcut = $shell.NameSpace($programs).ParseName('LightEdit.lnk')
    Assert-That ($shortcut.GetLink.Path -ceq $exe) 'Unicode shortcut target did not round-trip.'
    Assert-That ($shortcut.ExtendedProperty('System.AppUserModel.ID') -ceq 'LightEditFolder.Editor') 'Wrong shortcut application identity.'
    $windowIcons = Join-Path $data 'App\window-icons'
    $defaultIcon = Join-Path $windowIcons $settings.shellIcon
    $shortcutIcon = ''
    $iconIndex = $shortcut.GetLink.GetIconLocation([ref]$shortcutIcon)
    Assert-That ($shortcutIcon -ceq $defaultIcon -and $iconIndex -eq 0 -and $settings.shellIcon -cmatch '^badge-[0-9a-f]{16}\.ico$') 'Start shortcut does not use the versioned icon.'
    Assert-That (-not [IO.File]::Exists((Join-Path $data 'User\icon.ico'))) 'Generated icon was persisted as a personal override.'
    $mint = [Drawing.Color]::FromArgb(108,229,195).ToArgb()
    $letter = [Drawing.Color]::FromArgb(14,53,49).ToArgb()
    $large = [Drawing.Bitmap]::new((Join-Path $windowIcons 'lightedit.png'))
    $base = [Drawing.Icon]::new((Join-Path $IdeHome 'bin\idea.ico'), 256, 256)
    $baseHandle = [Drawing.Icon]::FromHandle($base.Handle)
    $baseImage = $baseHandle.ToBitmap()
    try {
        $blue = $baseImage.GetPixel([int]($baseImage.Width*0.83),[int]($baseImage.Height*0.11))
        Assert-That ($large.Width -eq 256 -and $large.GetPixel(213,28).ToArgb() -eq $blue.ToArgb()) 'Editor icon lost the installed IDEA artwork.'
        Assert-That ($large.GetPixel(150,174).ToArgb() -eq $mint -and $large.GetPixel(181,184).ToArgb() -eq $letter) 'Mint L badge is missing from the editor icon.'
    } finally { $baseImage.Dispose(); $baseHandle.Dispose(); $base.Dispose(); $large.Dispose() }
    Assert-That ((Get-FileHash -LiteralPath $exe).Hash -eq (Get-FileHash -LiteralPath (Join-Path $kit 'LightEdit.exe')).Hash) 'Installer modified the distributed launcher.'
    $pins = Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar'
    [void][IO.Directory]::CreateDirectory($pins)
    $pinPath = Join-Path $pins 'LightEdit.lnk'
    [IO.File]::Copy((Join-Path $programs 'LightEdit.lnk'), $pinPath)
    $pin = (Get-LEShortcutItem $shell $pinPath).GetLink
    $pin.SetIconLocation((Join-Path $data 'App\LightEdit-corner.ico'), 0)
    $pin.Save($pinPath)
    & $install
    $pinIcon = ''
    $index = (Get-LEShortcutItem $shell $pinPath).GetLink.GetIconLocation([ref]$pinIcon)
    Assert-That ($pinIcon -ceq $defaultIcon -and $index -eq 0) 'The existing 0.8.1 pinned icon was not refreshed.'
    $roots = @(foreach ($name in 'First project','두 번째','Third') {
        $root = Join-Path $testDir $name
        [void][IO.Directory]::CreateDirectory($root)
        [IO.File]::WriteAllText((Join-Path $root 'README.md'), "# Fixture $name")
        $root
    })
    $preferences = Join-Path $data 'User\projects.json'
    [void][IO.Directory]::CreateDirectory((Split-Path $preferences -Parent))
    $prefs = @{aliases=@{one=$roots[0]}; groups=@{all=@('one',$roots[1],$roots[2])}} | ConvertTo-Json -Depth 4
    [IO.File]::WriteAllText($preferences, $prefs)
    $opened = @(& $command -Group all -PrepareOnly)
    Assert-That ($opened.Count -eq 3 -and $opened[1].Folder -ceq $roots[1]) 'Multiple folders or non-ASCII path lost.'
    $request = Join-Path $profile 'pending-preset.txt'
    foreach ($preset in 'Standard','Light') {
        [IO.File]::WriteAllText($request, $preset)
        $null = & $command one -PrepareOnly
        $disabled = [IO.File]::ReadAllLines($privatePlugins)
        Assert-That ((Read-LEInstallation).memoryPreset -ceq $preset -and -not [IO.File]::Exists($request)) 'Cold launcher did not consume the Settings preset.'
        Assert-That (('com.intellij.modules.ultimate' -cin $disabled) -eq ($preset -eq 'Light') -and 'example.disabled' -cin $disabled) 'Preset changed unrelated plugin preferences.'
    }
    Push-Location -LiteralPath $roots[0]
    try { Assert-That ((& $command . -PrepareOnly).Folder -eq $roots[0]) 'Current folder was not preserved.' }
    finally { Pop-Location }
    [void][IO.Directory]::CreateDirectory((Join-Path $normal 'options'))
    $recents = '<application><component name="RecentProjectsManager"><option name="recentPaths"><list><option value="' + [Security.SecurityElement]::Escape($roots[2]) + '"/></list></option></component></application>'
    [IO.File]::WriteAllText((Join-Path $normal 'options\recentProjects.xml'), $recents)
    $catalog = [xml]((& $exe --list-recent | Out-String))
    Assert-That ($catalog.projects.project.path -eq $roots[2]) 'Custom regular IDEA recent projects were not read.'
    Assert-WelcomeWindow $exe
    $quick = Join-Path $data 'User\quick-start'
    [IO.File]::WriteAllText($quick, '')
    try { Assert-WelcomeWindow $exe -Quick } finally { [IO.File]::Delete($quick) }
    & $install -IntegrateIdea -MemoryPreset Standard -IconPath (Join-Path $kit 'lightedit.ico')
    Assert-That ((Test-Path (Join-Path $data 'User\icon.ico')) -and (Test-Path (Join-Path $data 'App\window-icons\lightedit.png'))) 'Personal icon did not reach the editor.'
    $pin = (Get-LEShortcutItem $shell $pinPath).GetLink
    $pinIcon = ''
    $index = $pin.GetIconLocation([ref]$pinIcon)
    $personalIcon = Join-Path $windowIcons (Read-LEInstallation).shellIcon
    Assert-That ($pin.Path -ceq $exe -and $pinIcon -ceq $personalIcon -and $index -eq 0 -and $personalIcon -cne $defaultIcon) 'Pinned shortcut lost its Unicode target or personal icon.'
    Assert-That ((Get-FileHash -LiteralPath $personalIcon).Hash -eq (Get-FileHash -LiteralPath (Join-Path $kit 'lightedit.ico')).Hash) 'Personal icon was changed.'
    Assert-That ((Get-LEShortcutItem $shell (Join-Path $programs 'LightEdit.lnk')).ExtendedProperty('System.AppUserModel.ID') -ceq 'LightEditFolder.Editor') 'Shortcut update lost the taskbar group.'

    Assert-That ((Test-Path -LiteralPath (Join-Path $normalPlugins $jar)) -and 'com.intellij.modules.ultimate' -cnotin [IO.File]::ReadAllLines($privatePlugins)) 'Opt-in normal integration or Standard preset failed.'
    & $install -IntegrateIdea:$false -MemoryPreset Light
    Assert-That ((Join-Path $windowIcons (Read-LEInstallation).shellIcon) -ceq $personalIcon) 'Reinstallation overwrote the personal icon.'
    [IO.File]::Delete((Join-Path $data 'User\icon.ico'))
    & $install
    Assert-That ((Join-Path $windowIcons (Read-LEInstallation).shellIcon) -ceq $defaultIcon) 'Removing the personal icon did not restore the mint badge.'
    Assert-That (-not (Test-Path -LiteralPath (Join-Path $normalPlugins $jar))) 'Opt-out left the regular plugin installed.'
    if ($WithEditor -and -not $Setup) {
        & (Join-Path $PSScriptRoot 'editor-smoke.ps1') -IdeHome $IdeHome -Profile $profile -Projects $roots -TestDir $testDir -CommandPath $command
    }
    $shim = [IO.File]::ReadAllBytes($command)
    [IO.File]::WriteAllText($command, '# user-owned replacement')
    $refused = $false
    try { & $install -InstallCommand } catch { $refused = $_.Exception.Message -like '*already belongs*' }
    Assert-That ($refused -and [IO.File]::ReadAllText($command) -eq '# user-owned replacement') 'A colliding command was overwritten.'
    [IO.File]::WriteAllBytes($command, $shim)
    # Leave real-looking user data and an unrelated sibling file to verify uninstall ownership.
    [IO.File]::WriteAllText((Join-Path $data 'App\user-note.txt'), 'keep')
    & (Join-Path $kit 'uninstall.ps1')
    Assert-That (-not (Test-Path $exe) -and -not (Test-Path $command) -and -not (Test-Path (Join-Path $programs 'LightEdit.lnk'))) 'Owned launcher, command or shortcut remains.'
    Assert-That (-not (Test-Path -LiteralPath $pinPath)) 'Owned pinned shortcut remains.'
    Assert-That (-not (Test-Path -LiteralPath $windowIcons)) 'Generated icon files remain.'
    Assert-That (-not (Test-Path -LiteralPath (Join-Path $profile "plugins\$jar"))) 'Owned plugin remains.'
    Assert-That ((Test-Path $preferences) -and (Test-Path (Join-Path $data 'App\user-note.txt')) -and (Test-Path (Join-Path $normal 'disabled_plugins.txt'))) 'User-owned settings were removed.'
    if ($Setup) { & (Join-Path $PSScriptRoot 'setup-checks.ps1') }
    $complete = $true
    Write-Output "PASS: clean install, recent projects, three paths, profile presets, shortcut, integration and uninstall."
} catch {
    Write-Warning $_.ScriptStackTrace
    throw
} finally {
    foreach ($name in $envNames) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    $resolved = (Resolve-Path -LiteralPath $testDir).Path
    $tempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
    if ($complete -and [IO.Path]::GetDirectoryName($resolved) -eq $tempRoot -and [IO.Path]::GetFileName($resolved) -cmatch '^lightedit-smoke-[0-9a-f]{32}$' -and [IO.File]::ReadAllText($marker) -ceq 'isolated-release-smoke') {
        for ($attempt = 0; $attempt -lt 4; $attempt++) {
            try { Remove-TestEntry ('\\?\' + $resolved); break }
            catch { if ($attempt -eq 3) { throw }; Start-Sleep -Milliseconds 300 }
        }
    } elseif (-not $complete) { Write-Warning "Diagnostic fixture retained: $testDir" }
}
