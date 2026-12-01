[CmdletBinding()]
param([string]$IdeHome, [string]$Profile, [string[]]$Projects, [string]$TestDir, [string]$CommandPath)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath $TestDir).Path
$marker = Join-Path $root '.lightedit-test'
if (-not [IO.File]::Exists($marker) -or [IO.File]::ReadAllText($marker) -ne 'isolated-release-smoke' -or
    -not $Profile.StartsWith($root + '\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Expected a private smoke-test profile.' }
$utf8 = [Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllLines((Join-Path $root 'folders.txt'), [string[]]$Projects, $utf8)
$desktopBytes = Get-ItemPropertyValue 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\VirtualDesktops' VirtualDesktopIDs -ErrorAction SilentlyContinue
$desktopIds = @(for ($i = 0; $i + 16 -le $desktopBytes.Length; $i += 16) {
    [Guid]::new([byte[]]$desktopBytes[$i..($i + 15)]).ToString('B')
})
[IO.File]::WriteAllLines((Join-Path $root 'desktops.txt'), [string[]]$desktopIds, $utf8)
$linkedFolder = [IO.Directory]::CreateDirectory((Join-Path $root 'clipboard-link-source'))
$linkTarget = [IO.Directory]::CreateDirectory((Join-Path $root 'clipboard-link-target'))
[void](New-Item -ItemType Junction -Path (Join-Path $linkedFolder.FullName 'junction') -Target $linkTarget.FullName)
[IO.File]::WriteAllText((Join-Path $Projects[1] 'saved.txt'), "initial value")
$first = $Projects[0]
function Invoke-TestGit([string[]]$Arguments) {
    & git -C $first -c core.autocrlf=false -c commit.gpgsign=false -c user.name=Fixture -c user.email=fixture@example.invalid @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Fixture Git command failed: $($Arguments[0])" }
}
Invoke-TestGit @('init','-q')
$note = Join-Path $first 'note.txt'
[IO.File]::WriteAllText($note, "committed value" + [char]10, $utf8)
[IO.File]::WriteAllText((Join-Path $first 'kept.dev-local'), 'tracked before adding the ignore rule')
Invoke-TestGit @('add','README.md','note.txt','kept.dev-local')
Invoke-TestGit @('commit','-qm','fixture')
[IO.File]::WriteAllText($note, "staged value" + [char]10, $utf8)
Invoke-TestGit @('add','note.txt')
[IO.File]::WriteAllText($note, "working value" + [char]10, $utf8)

$classes = Join-Path $root 'test classes'
[void][IO.Directory]::CreateDirectory((Join-Path $classes 'META-INF'))
$fixtureBuild = ([IO.File]::ReadAllText((Join-Path $IdeHome 'product-info.json')) | ConvertFrom-Json).buildNumber
$xml = '<idea-plugin><id>lightedit.release.fixture</id><name>Release fixture</name><vendor>Fixture</vendor><version>1</version><idea-version since-build="{0}" until-build="{0}"/><depends>com.intellij.modules.platform</depends><depends>org.lighteditfolder</depends><extensions defaultExtensionNs="com.intellij"><appStarter id="lightedit-release-smoke" implementation="lighteditfixture.FixtureCommand"/></extensions></idea-plugin>' -f $fixtureBuild
[IO.File]::WriteAllText((Join-Path $classes 'META-INF\plugin.xml'), $xml, $utf8)
$jar = Get-ChildItem -LiteralPath (Join-Path $Profile 'plugins\lightedit-folder\lib') -Filter '*.jar' | Select-Object -First 1
$java = Join-Path $IdeHome 'jbr\bin\java.exe'
$compilerPath = (Get-ChildItem -LiteralPath (Join-Path $IdeHome 'lib') -File -Filter '*.jar' | ForEach-Object FullName) -join ';'
$fixtureSources = Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'editor') -Filter '*.java' | Where-Object Name -ne 'ApplyTestQueue.java' | ForEach-Object FullName
& $java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -encoding UTF-8 -classpath $compilerPath -d $classes @fixtureSources
if ($LASTEXITCODE -ne 0) { throw 'Test plugin compilation failed.' }
$testLib = Join-Path $Profile 'plugins\release-fixture\lib'
[void][IO.Directory]::CreateDirectory($testLib)
Add-Type -AssemblyName System.IO.Compression.FileSystem
$testJar = [IO.Compression.ZipFile]::Open((Join-Path $testLib 'release-fixture.jar'), 'Create')
try {
    foreach ($dir in 'META-INF/','lighteditfixture/') { [void]$testJar.CreateEntry($dir) }
    foreach ($file in (Get-ChildItem -LiteralPath $classes -Recurse -File)) {
        $relative = $file.FullName.Substring($classes.Length + 1).Replace('\','/')
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($testJar, $file.FullName, $relative)
    }
} finally { $testJar.Dispose() }
$launcher = (& $CommandPath -PrepareOnly).Launcher
$log = Join-Path $Profile 'log\idea.log'
$env:IDEA_PROPERTIES = Join-Path $Profile 'idea.properties'
# Keep first-run data-sharing prompts out of the disposable UI test.
[IO.File]::AppendAllText($env:IDEA_PROPERTIES, ([Environment]::NewLine + 'jb.consents.confirmation.enabled=false' + [Environment]::NewLine), $utf8)
try {
    foreach ($phase in 'welcome','first','restore','without-git') {
        if ($phase -eq 'without-git') {
            [IO.File]::AppendAllText((Join-Path $Profile 'config\disabled_plugins.txt'), ([Environment]::NewLine + 'Git4Idea' + [Environment]::NewLine), $utf8)
        }
        $offset = if ([IO.File]::Exists($log)) { (Get-Item -LiteralPath $log).Length } else { 0 }
        if ($phase -eq 'welcome') {
            # The native Projects tree must also route a recent entry supplied only by ordinary IDEA.
            $normalOptions = Join-Path (Read-LEInstallation).normalConfig 'options'
            if (-not $normalOptions.StartsWith($root + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'Expected a fixture-owned normal profile.' }
            [void][IO.Directory]::CreateDirectory($normalOptions)
            $recent = '<application><component name="RecentProjectsManager"><option name="recentPaths"><list><option value="' + [Security.SecurityElement]::Escape($Projects[2]) + '"/></list></option></component></application>'
            [IO.File]::WriteAllText((Join-Path $normalOptions 'recentProjects.xml'), $recent)
            $icon = Start-Process -FilePath $launcher -PassThru
            try { if (-not $icon.WaitForExit(15000) -or $icon.ExitCode -ne 0) { throw 'Cold icon launch failed.' } }
            finally { $icon.Dispose() }
        } else { & $CommandPath -Group all | Out-Null }
        $dataRoot = (Get-Item -LiteralPath $Profile).Parent.Parent.FullName
        $currentPreset = ([xml][IO.File]::ReadAllText((Join-Path $dataRoot 'App\installation.xml'))).installation.memoryPreset
        $expectedPreset = if ($phase -eq 'restore') { 'Standard' } else { 'Light' }
        if ($currentPreset -cne $expectedPreset) { throw "Expected Settings preset $expectedPreset at startup, found $currentPreset." }
        $deadline = (Get-Date).AddSeconds(120)
        do {
            Start-Sleep -Milliseconds 500
            if (-not [IO.File]::Exists($log)) { continue }
            $stream = [IO.File]::Open($log, 'Open', 'Read', 'ReadWrite')
            try {
                if ($stream.Length -ge $offset) { $stream.Position = $offset }
                $reader = [IO.StreamReader]::new($stream)
                try { $tail = $reader.ReadToEnd() } finally { $reader.Dispose() }
            } finally { $stream.Dispose() }
            if ($phase -eq 'welcome') {
                if ($tail -match 'LightEdit window AppUserModelID verified:') { break }
            } elseif ($tail -match 'Opened shared LightEdit window: .*\(3 visible\)') { break }
        } until ((Get-Date) -gt $deadline)
        if ((Get-Date) -gt $deadline) { throw "LightEdit did not start during $phase. Log: $log" }
        if ($tail -notmatch 'Loaded custom plugins: [^\r\n]*Release fixture') { throw "Test-only plugin did not load. Log: $log" }
        $oldJar = Join-Path $jar.DirectoryName 'lightedit-folder-0.0.1.jar'
        if ($phase -eq 'first') {
            # Exercise the IDE's startup queue while the dedicated profile owns a live lock.
            [IO.File]::Copy($jar.FullName, $oldJar)
            & (Join-Path $root 'Unpacked bundle\install.ps1')
            if (-not [IO.File]::Exists($oldJar)) { throw 'The installer modified a live plugin directory.' }
        } elseif ([IO.File]::Exists($oldJar)) { throw 'The queued update did not remove the previous plugin JAR.' }
        $processId = [int][IO.File]::ReadAllText((Join-Path $Profile 'config\.lock')).Trim()
        if ($phase -eq 'first') {
            $normalConfig = Join-Path $root 'Custom IDEA config'
            $normalSystem = Join-Path $root 'Custom IDEA system'
            $normalLib = Join-Path $root 'Custom IDEA plugins\lightedit-folder\lib'
            [void][IO.Directory]::CreateDirectory($normalLib)
            $previousRegularJar = Join-Path $normalLib 'lightedit-folder-0.0.1.jar'
            [IO.File]::Copy($jar.FullName, $previousRegularJar)
            $normalLock = Join-Path $normalConfig '.lock'
            [IO.File]::WriteAllText($normalLock, [string]$processId)
            try { & (Join-Path $root 'Unpacked bundle\install.ps1') -IntegrateIdea }
            finally { [IO.File]::Delete($normalLock) }
            if (-not [IO.File]::Exists((Join-Path $normalSystem 'plugins\action.script'))) { throw 'Regular IDEA update queue was not written to the selected system directory.' }
            & $java "-Didea.home.path=$IdeHome" "-Didea.system.path=$normalSystem" -cp "$IdeHome\lib\*" (Join-Path $PSScriptRoot 'editor\ApplyTestQueue.java') $root
            if ($LASTEXITCODE -ne 0 -or [IO.File]::Exists($previousRegularJar) -or -not [IO.File]::Exists((Join-Path $normalLib $jar.Name))) {
                throw 'Regular IDEA queued upgrade did not replace its previous JAR.'
            }
            & (Join-Path $root 'Unpacked bundle\install.ps1') -IntegrateIdea:$false
        }
        $editor = Get-Process -Id $processId
        try {
            if ($editor.ProcessName -ne 'idea64') { throw 'Unexpected fixture process.' }
            # The executable and the command resolve the same three windows in this dedicated process.
            $openInfo = [Diagnostics.ProcessStartInfo]::new($launcher, ('"' + $Projects[0] + '"'))
            $openInfo.UseShellExecute = $false
            $openInfo.EnvironmentVariables['LOCALAPPDATA'] = Join-Path $env:USERPROFILE 'AppData\Local'
            if ($phase -eq 'welcome') { $openInfo.Arguments = '' }
            $warm = [Diagnostics.Process]::Start($openInfo)
            try { if (-not $warm.WaitForExit(15000) -or $warm.ExitCode -ne 0) { throw 'Warm launch failed.' } } finally { $warm.Dispose() }
            $info = [Diagnostics.ProcessStartInfo]::new((Join-Path $IdeHome 'bin\idea64.exe'), ('lightedit-release-smoke "' + $root + '" ' + $phase))
            $info.UseShellExecute = $false
            $client = [Diagnostics.Process]::Start($info)
            try { if (-not $client.WaitForExit(20000) -or $client.ExitCode -ne 0) { throw 'IDE smoke command failed.' } } finally { $client.Dispose() }
            $finish = (Get-Date).AddSeconds(160)
            while (-not $editor.WaitForExit(150) -and (Get-Date) -lt $finish) {
                if ($phase -ne 'first') { continue }
                foreach ($stage in 'before','open','closed') {
                    $sampleFile = Join-Path $root "tree-sample-$stage"
                    $ack = Join-Path $root "tree-ack-$stage"
                    if ([IO.File]::Exists($sampleFile) -and -not [IO.File]::Exists($ack)) {
                        $editor.Refresh()
                        $heap = [long][IO.File]::ReadAllText($sampleFile)
                        Write-Output ('Tree menu {0}: live heap {1:N1} MiB, private {2:N1} MiB, working set {3:N1} MiB' -f $stage, ($heap/1MB), ($editor.PrivateMemorySize64/1MB), ($editor.WorkingSet64/1MB))
                        [IO.File]::WriteAllText($ack,'ok')
                    }
                }
                foreach ($sample in 'before','preview','closed') {
                    $ack = Join-Path $root "search-ack-$sample"
                    if ([IO.File]::Exists((Join-Path $root "search-sample-$sample")) -and -not [IO.File]::Exists($ack)) {
                        $editor.Refresh()
                        Write-Output ('Search {0}: private {1:N1} MiB, working set {2:N1} MiB' -f $sample, ($editor.PrivateMemorySize64/1MB), ($editor.WorkingSet64/1MB))
                        [IO.File]::WriteAllText($ack,'ok')
                    }
                }
            }
            if (-not $editor.HasExited) { throw "Fixture editor did not finish $phase." }
            $failure = Join-Path $root "$phase.error"
            if ([IO.File]::Exists($failure)) { throw [IO.File]::ReadAllText($failure) }
            $ok = Join-Path $root "$phase.ok"
            if (-not [IO.File]::Exists($ok) -or [int][IO.File]::ReadAllText($ok) -ne $processId) { throw "Missing result from the expected IDE process for $phase." }
            $phaseLog = [IO.File]::Open($log, 'Open', 'Read', 'ReadWrite')
            try {
                if ($phaseLog.Length -ge $offset) { $phaseLog.Position = $offset }
                $phaseReader = [IO.StreamReader]::new($phaseLog)
                try {
                    if ($phaseReader.ReadToEnd() -match 'Plugin to blame: LightEdit Folder version:') { throw "IDE reported a LightEdit Folder exception during $phase. See $log" }
                } finally { $phaseReader.Dispose() }
            } finally { $phaseLog.Dispose() }
            if ($phase -eq 'first') { Get-Content -LiteralPath (Join-Path $root 'native-search-times.txt') }
            if ($phase -eq 'without-git') { Get-Content -LiteralPath (Join-Path $root 'desktop-result.txt') }
            Write-Output "PASS: editor phase $phase"
        } finally { $editor.Dispose() }
    }
} finally {
    $lock = Join-Path $Profile 'config\.lock'
    if ([IO.File]::Exists($lock)) {
        $testProcessId = 0
        if ([int]::TryParse([IO.File]::ReadAllText($lock).Trim(), [ref]$testProcessId)) {
            $process = Get-CimInstance Win32_Process -Filter "ProcessId=$testProcessId" -ErrorAction SilentlyContinue
            if ($process -and $process.Name -eq 'idea64.exe' -and $process.CommandLine.Contains($root + '\')) {
                $owned = Get-Process -Id $testProcessId -ErrorAction SilentlyContinue
                if ($owned) {
                    try {
                        [void]$owned.CloseMainWindow()
                        if (-not $owned.WaitForExit(2500)) { $owned.Kill(); [void]$owned.WaitForExit(5000) }
                    } finally { $owned.Dispose() }
                }
            }
        }
    }
}
