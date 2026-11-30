[Setup]
AppId=LightEditFolder.Editor
AppName=LightEdit Folder
AppVersion={#ReleaseVersion}
AppPublisher=LightEdit Folder contributors
VersionInfoVersion={#ReleaseVersion}.0
OutputDir={#DistDir}
OutputBaseFilename=lightedit-folder-{#ReleaseVersion}-setup
SetupIconFile=lightedit.ico
SetupArchitecture=x86
ArchitecturesAllowed=x64os or arm64
ArchitecturesInstallIn64BitMode=win64
MinVersion=10.0.16299
PrivilegesRequired=lowest
DefaultDirName={localappdata}\LightEditWindows\App
AppendDefaultDirName=no
DisableDirPage=no
DisableProgramGroupPage=yes
UsePreviousAppDir=no
UsePreviousTasks=no
DirExistsWarning=no
Uninstallable=no
; install.ps1 registers the per-user uninstaller for both fresh installs and ZIP upgrades.
WizardStyle=modern
Compression=lzma2

[Languages]
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "ko"; MessagesFile: "compiler:Languages\Korean.isl"

[Messages]
en.WindowsVersionNotSupported=LightEdit needs 64-bit Windows 10 (1709 or later) or Windows 11 on x64 or ARM64. The supported IntelliJ IDEA builds have no 32-bit Windows runtime.
ko.WindowsVersionNotSupported=LightEdit에는 x64 또는 ARM64용 64비트 Windows 10(1709 이상) 또는 Windows 11이 필요합니다. 지원하는 IntelliJ IDEA 버전에는 32비트 Windows용 런타임이 없습니다.
en.OnlyOnTheseArchitectures=LightEdit needs 64-bit Windows on x64 or ARM64. The supported IntelliJ IDEA builds have no 32-bit Windows runtime.%n%n%1
ko.OnlyOnTheseArchitectures=LightEdit에는 x64 또는 ARM64용 64비트 Windows가 필요합니다. 지원하는 IntelliJ IDEA 버전에는 32비트 Windows용 런타임이 없습니다.%n%n%1

[CustomMessages]
en.IdeTitle=IntelliJ IDEA installation
en.IdeHint=Choose the IntelliJ IDEA Ultimate installation that will run LightEdit.
en.IdePath=IDEA folder (contains product-info.json)
ko.IdeTitle=IntelliJ IDEA 설치 위치
ko.IdeHint=LightEdit에 사용할 IntelliJ IDEA Ultimate의 설치 폴더를 선택하세요.
ko.IdePath=IDEA 폴더 (product-info.json이 있는 위치)

[Tasks]
; ZIP and Setup share installation.xml as their record of the previous selection.
Name: desktopicon; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked; Check: not HadDesktopShortcut
Name: desktopicon; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Check: HadDesktopShortcut

[Files]
Source: "{#BundleFile}"; DestName: "windows.zip"; Flags: dontcopy
Source: "setup-driver.ps1"; Flags: dontcopy

[Code]
var
  IdePage: TInputDirWizardPage;
  Discovery: TArrayOfString;

function HadDesktopShortcut: Boolean;
begin
  Result := GetArrayLength(Discovery) >= 3;
  if Result then Result := Discovery[2] = '1';
end;

function RunDriver(const Action, AppDir, IdeDir: String): String;
var
  Inputs, Lines: TArrayOfString;
  Params, Reply: String;
  ExitCode, I: Integer;
begin
  Result := '';
  SetArrayLength(Inputs, 4);
  Inputs[0] := AppDir;
  Inputs[1] := IdeDir;
  Inputs[2] := ExpandConstant('{param:PROGRAMSDIR|}');
  if Action = 'Install' then
    if WizardIsTaskSelected('desktopicon') then
      Inputs[3] := ExpandConstant('{param:DESKTOPDIR|{userdesktop}}');
  if not SaveStringsToUTF8FileWithoutBOM(ExpandConstant('{tmp}\request.txt'), Inputs, False) then
    RaiseException('Could not write the setup request.');
  Reply := ExpandConstant('{tmp}\reply.txt');
  DeleteFile(Reply);
  Params := '-NoLogo -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File "' +
    ExpandConstant('{tmp}\setup-driver.ps1') + '" ' + Action;
  if not Exec(ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe'), Params,
      ExpandConstant('{tmp}'), SW_HIDE, ewWaitUntilTerminated, ExitCode) then begin
    Result := SysErrorMessage(ExitCode);
  end else if ExitCode <> 0 then begin
    if LoadStringsFromFile(Reply, Lines) then
      for I := 0 to GetArrayLength(Lines) - 1 do Result := Result + Lines[I] + #13#10;
    if Result = '' then Result := Format('PowerShell returned %d. See the setup log and your Windows script policy.', [ExitCode]);
  end;
  if Result <> '' then Log(Action + ': ' + Result);
end;

procedure InitializeWizard;
var
  ErrorText, Hint, ExplicitDir: String;
begin
  ExtractTemporaryFile('windows.zip');
  ExtractTemporaryFile('setup-driver.ps1');
  ErrorText := RunDriver('Discover', '', ExpandConstant('{param:IDEHOME|}'));
  if ErrorText <> '' then RaiseException(ErrorText);
  if not LoadStringsFromFile(ExpandConstant('{tmp}\reply.txt'), Discovery) or
     (GetArrayLength(Discovery) < 3) then RaiseException('Missing installation details.');
  ExplicitDir := ExpandConstant('{param:DIR|}');
  if ExplicitDir = '' then WizardForm.DirEdit.Text := Discovery[0];
  Hint := CustomMessage('IdeHint');
  if (GetArrayLength(Discovery) > 3) and (Discovery[3] <> '') then Hint := Hint + #13#10#13#10 + Discovery[3];
  IdePage := CreateInputDirPage(wpSelectDir, CustomMessage('IdeTitle'), CustomMessage('IdeHint'), Hint, False, '');
  IdePage.Add(CustomMessage('IdePath'));
  IdePage.Values[0] := Discovery[1];
end;

function NextButtonClick(CurPageID: Integer): Boolean;
var
  ErrorText: String;
begin
  Result := True;
  if CurPageID = IdePage.ID then begin
    ErrorText := RunDriver('Validate', '', IdePage.Values[0]);
    Result := ErrorText = '';
    if not Result then SuppressibleMsgBox(ErrorText, mbError, MB_OK, IDOK);
  end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := RunDriver('Install', WizardDirValue, IdePage.Values[0]);
end;
