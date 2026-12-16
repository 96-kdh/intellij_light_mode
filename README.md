# LightEdit Folder

IntelliJ IDEA의 LightEdit에서 폴더마다 독립된 창과 고정 폴더 트리를 사용합니다. Windows 실행기로 연 창들은 프로젝트를 색인하지 않고 하나의 IDEA 프로세스를 공유합니다. 각 창은 편집 중인 탭과 선택한 파일, 창 위치를 기억합니다.

모든 LightEdit 편집창에 IDEA 테마의 제목 표시줄과 같은 메뉴·상태 표시줄이 표시됩니다. 상태 표시줄의 **Autosave**는 LightEdit 프로필의 모든 편집창에 적용됩니다.

**Windows x64와 ARM64에서 같은 Setup EXE로 아래 두 IntelliJ IDEA Ultimate 빌드를 사용할 수 있습니다.** 설치기는 PC에 설치된 IDEA와 그 Java 런타임을 찾습니다. 정확한 빌드 번호는 IDEA의 **Help → About**에서 확인할 수 있습니다. IntelliJ IDEA는 JetBrains의 제품이며, LightEdit Folder는 독립 프로젝트입니다.

| IDEA 버전 | 빌드 |
| --- | --- |
| 2025.2.5 | `IU-252.28238.7` |
| 2025.2.6.2 | `IU-252.28539.54` |

## Windows 설치

1. GitHub **Releases → Assets**에서 이름이 `-setup.exe`로 끝나는 파일을 받아 더블클릭합니다. 현재 사용자가 쓸 수 있는 설치 폴더를 선택합니다. 기존 설치가 있으면 해당 위치가 기본값으로 표시됩니다.
2. **IntelliJ IDEA 설치 위치**에서 사용할 IDEA를 확인합니다. 자동으로 선택되지 않으면 **찾아보기**로 `product-info.json`이 있는 폴더를 선택합니다. 다음 화면에서 **바탕 화면에 바로 가기 만들기**를 선택하고 설치하면 바탕화면에서도 LightEdit를 열 수 있습니다. 기본값은 해제이며 업데이트 시 이전 선택을 기억합니다.
3. 시작 메뉴의 **LightEdit**를 엽니다. IDEA의 **Welcome → Projects**에서 최근 폴더를 선택하거나, **Open**으로 폴더를 고르거나, 탐색기에서 폴더를 끌어다 놓습니다. 폴더마다 LightEdit 창이 열리고 이미 열린 폴더는 해당 창으로 돌아갑니다. 열린 창의 **File → Recent Projects**에서도 같은 목록을 쓸 수 있습니다.

시작 메뉴나 바탕 화면에서 **LightEdit**를 다시 실행하거나 편집창의 **File → Recent Projects → All Projects…**를 선택하면 편집창을 둔 채 Welcome을 열 수 있습니다. 처음 실행할 때 기본 Welcome은 폴더를 고르기 전에 IDEA를 시작합니다. 폴더 선택 뒤에 IDEA를 시작하려면 **File → LightEdit Folder Settings… → 폴더 기능 → 빠른 시작 사용**을 켜세요. 다음 아이콘 실행부터 기존 Windows 선택창이 열립니다.

설치기는 64비트 Windows 10(1709 이상)과 Windows 11에서 x64와 ARM64를 구분합니다. 64비트 Windows에서 32비트 PowerShell을 써도 같은 설치 파일을 사용합니다. 32비트 Windows용 IDEA 런타임은 제공되지 않습니다. 이 버전의 EXE에는 코드 서명이 없어 다운로드하거나 실행할 때 SmartScreen 경고가 표시될 수 있습니다. 배포 파일의 SHA-256은 같은 릴리스의 `SHA256SUMS`에서 확인할 수 있습니다.

스크립트로 설치하려면 기존 `-windows-x64.zip`을 풀고 PowerShell에서 다음과 같이 실행합니다. ZIP 이름은 이전 배포와의 호환을 위해 유지하며 Setup에 포함된 것과 같은 설치 파일이 들어 있습니다.

```powershell
.\install.ps1 -IdeHome 'D:\Apps\IntelliJ IDEA'
```

GitHub의 **Source code (zip)**을 받았다면 소스 최상위 폴더에서 `.\windows\install.ps1`을 실행합니다. 이 경로는 먼저 플러그인과 실행기를 빌드합니다.

설치에는 관리자 권한이나 별도 Gradle, JDK, C# 컴파일러가 필요하지 않습니다. IDEA의 설정·캐시·플러그인 위치를 직접 변경한 환경에서는 `-IdeaConfigPath`, `-IdeaSystemPath`, `-IdeaPluginsPath`로 실제 위치를 지정합니다. Git 변경 목록과 diff에는 IDEA의 Git 플러그인과 Git 실행 파일이 필요합니다.

| 설치 옵션 | 적용되는 동작 |
| --- | --- |
| 기본값 | LightEdit 전용 프로필에 설치합니다. 기존 IDEA의 최근 목록을 읽고, 첫 실행에 글꼴·테마·키맵을 가져옵니다. |
| `-InstallDir 'D:\Apps\LightEdit'` | 실행기와 프로그램 파일을 둘 폴더를 지정합니다. 사용자 설정과 세션은 기존 Windows 사용자 데이터 폴더에 보관합니다. |
| `-IntegrateIdea` | 일반 IDEA 프로필에도 플러그인을 설치해 기본 LightEdit 창에서 폴더 메뉴를 사용할 수 있게 합니다. `-IntegrateIdea:$false`로 해제할 수 있습니다. |
| `-MemoryPreset Light` | 기본값입니다. 검증된 빌드의 전용 프로필에서 `com.intellij.modules.ultimate`를 끕니다. `Standard`로 다시 설치하면 해당 모듈이 켜집니다. 실제 메모리 사용량은 파일 형식과 열린 탭에 따라 달라집니다. |
| `-InstallCommand` | 사용자 홈의 `bin`에 `ij-light.ps1` 명령을 추가합니다. 해당 디렉터리가 PATH에 있으면 어느 폴더에서나 이름만 입력해 실행할 수 있습니다. |
| `-IconPath 'D:\Art\editor.ico'` | 기본 IJ + L 배지를 개인 ICO 파일로 교체합니다. 시작 메뉴, 작업 표시줄과 LightEdit 창에 적용됩니다. |

**업데이트**할 때는 새 Setup을 실행합니다. ZIP으로 설치한 0.11.0도 바로 업데이트할 수 있습니다. 위치를 바꾸려면 관련 창을 저장하고 닫은 뒤 새 위치를 선택합니다. 기존 시작 메뉴, 설치기가 만든 명령과 작업 표시줄 고정 항목이 새 경로를 가리키게 됩니다. 같은 위치에 업데이트하면 실행 중인 전용 프로필은 다음에 LE 실행기로 시작할 때 갱신됩니다.

**제거**할 때는 관련 창을 저장하고 닫은 뒤 **Windows 설정 → 앱 → 설치된 앱 → LightEdit Folder → 제거**를 선택합니다. 스크립트로 설치했다면 설치 폴더의 `uninstall.ps1`을 실행합니다. 프로젝트와 사용자 설정·세션은 각 PC에 보관합니다. 기본 위치에서 제거하는 명령은 다음과 같습니다.

```powershell
& "$env:LOCALAPPDATA\LightEditWindows\App\uninstall.ps1"
```

플러그인만 필요한 경우에는 IDEA의 **Settings → Plugins → Install Plugin from Disk…**에서 별도 파일 `lightedit-folder-<버전>.zip`을 선택합니다. 일반 IDEA의 기본 LightEdit 창에 고정 트리와 폴더 검색이 추가됩니다. 독립 창, 전용 시작 화면, 작업 표시줄 아이콘과 창별 Changes 패널은 Windows 배포본의 기능입니다.

## 폴더와 Git

| 조작 | 동작 |
| --- | --- |
| `Alt+1` | 왼쪽 폴더 트리를 표시하거나 숨깁니다. 폴더는 Enter 또는 더블클릭으로 펼치고, 파일은 탭에서 엽니다. 이름 옆 빈 곳을 더블클릭해도 같은 행의 파일이 열립니다. 트리에 포커스를 두고 이름을 입력하면 접힌 폴더 안의 파일도 찾습니다. |
| `Ctrl+Shift+N` | 현재 폴더에서 파일 이름이나 경로를 찾습니다. |
| `Ctrl+Shift+F` / `Ctrl+Shift+R` | 현재 창의 폴더에서 IDEA 기본 **Find in Files** / **Replace in Files**를 엽니다. 입력 중 결과와 코드 미리보기가 갱신됩니다. 찾기 결과에서 Enter 또는 더블클릭하면 그 창에 파일이 열립니다. 두 단축키는 사용자의 IDEA 키맵을 따릅니다. |
| `Ctrl+Alt+Shift+O` / `Ctrl+Alt+Shift+E` | 폴더 열기 / 최근 폴더 선택을 엽니다. |
| 트리 우클릭 또는 `Shift+F10` | 선택한 파일을 편집기·기본 앱·탐색기에서 열거나 이름·경로·URI를 복사합니다. 폴더에서는 해당 폴더 안에서 찾기·바꾸기가 가능합니다. 새 파일·폴더 만들기, 이름 바꾸기, 잘라내기, 삭제도 이 메뉴에 있습니다. |
| **Copy** / **Cut** / **Paste** | 트리에 포커스를 두고 `Ctrl+C`, `Ctrl+V`로 파일·폴더를 복사하고 `Ctrl+X`, `Ctrl+V`로 옮깁니다. Windows 탐색기와 파일 목록을 주고받을 수 있습니다. 붙여넣으면 디스크에 저장된 항목을 복사합니다. 대상에 같은 이름이 있으면 기존 항목은 두고 새 항목 이름에 `(1)` 같은 번호를 붙일지 묻습니다. 옮긴 파일의 열린 탭과 저장하지 않은 변경 내용은 그대로 유지됩니다. |
| 끌어다 놓기 | 트리 안에서 끌어다 놓으면 옮기고, `Ctrl`을 누른 채 놓으면 복사합니다. 탐색기나 다른 창에서 끌어온 파일은 복사합니다. |
| 상태 표시줄 경로 복사 | 하단 경로 옆의 **Copy Absolute Path**는 현재 파일의 절대 경로를, **Copy Path from Root**는 열린 폴더 루트 기준 경로를 복사합니다. 탭이 없으면 루트 폴더가 대상입니다. |
| **Delete** | 선택한 파일·폴더를 휴지통으로 옮기거나 영구 삭제합니다. 삭제한 파일의 탭은 닫힙니다. 열린 폴더의 루트는 삭제할 수 없습니다. |
| **Reload from Disk** 또는 트리에서 `F5` | 선택한 파일이나 폴더를 디스크와 동기화합니다. 트리의 빈 공간을 우클릭하면 현재 창의 루트 폴더가 대상입니다. |
| **Compare Files** / **File Properties…** | 파일 두 개 또는 폴더 두 개를 선택해 IDEA diff로 비교합니다. 파일 한 개는 현재 편집 탭이나 직접 고른 파일과, 파일 세 개는 3방향으로 비교할 수 있습니다. 파일 속성에서 읽기 전용, 텍스트 인코딩, 줄 바꿈 형식을 바꿉니다. |
| **Changes** 또는 `Alt+0` | 미커밋 파일을 모아 봅니다. 파일을 한 번 누르면 IDEA diff가 열립니다. **Staged**는 HEAD와 인덱스, **Unstaged**는 인덱스와 편집 중인 파일을 비교합니다. `Esc`로 미리보기를 닫습니다. |
| **Git → Compare with HEAD…** | 현재 파일과 마지막 커밋을 비교합니다. 브랜치와 변경 상태 색상도 각 창에 표시됩니다. |

파일 목록은 Git 저장소에서 `git ls-files`를 사용하고, 그 외 폴더에서는 디스크를 읽습니다.

### 단어와 키워드 완성 (0.17.0부터)

편집기에서 단어 앞부분을 입력하고 **`Ctrl+Space`**를 누르세요. 예를 들어 Python 파일에서 `ret`을 입력하면 `return`이, TSX 파일에서 `inte`를 입력하면 `interface`가 표시됩니다. 방향키와 `Enter`로 선택하거나 `Esc`로 취소할 수 있습니다. 단축키는 IDEA의 **Basic Completion** 키맵을 따릅니다. Windows 실행기로 연 창에서는 **Edit → Basic Completion**도 사용할 수 있습니다.

- 일반 텍스트나 TextMate로 열린 JS·JSX·TS·TSX·Python 파일에서 현재 문서의 단어와 언어별 키워드를 제안합니다. 아직 저장하지 않은 내용도 포함합니다.
- `.env`, `.env.local`, `.env.production.local`, `*.env`에서는 `NAME=value` 또는 `export NAME=value`의 변수 이름만 제안합니다. 값과 주석은 후보에서 제외합니다.
- 한 번 요청할 때 커서 주변 최대 131,072자에서 후보를 100개까지 찾습니다. 환경 변수 파일은 여러 줄 값을 구분하기 위해 파일 처음부터 같은 한도까지 읽습니다. 다른 탭이나 폴더는 검색하지 않습니다. 프로젝트의 타입 추론과 정의 이동은 전체 IDEA에서 사용할 수 있습니다.

**File → LightEdit Folder Settings… → 폴더 기능**에서 **현재 파일의 단어와 키워드 완성**을 끄면 기존 IDEA 완성으로 돌아갑니다. 이때 IDEA의 기본 단어 완성은 환경 변수 값도 제안할 수 있습니다.

### 파일 아이콘과 문법 강조 (0.16.0부터)

폴더 트리, 파일 검색, 편집 탭과 **Changes**에서 JavaScript·TypeScript(`.jsx`, `.tsx`, `.mjs`, `.cts` 등), Python, `.env`, Vue, SCSS, SQL, Dockerfile 등을 아이콘으로 구분합니다. IDEA에서 제공하는 전용 아이콘을 우선 사용하고, 알 수 없는 파일은 일반 문서 아이콘으로 표시합니다. 파일 목록을 그릴 때는 이름만 확인합니다.

Windows 실행기로 연 창에서는 선택한 탭의 언어를 상태 표시줄에서 확인할 수 있습니다. **Light** 프리셋에서도 IDEA의 내장 문법 강조와 **TextMate Bundles**를 사용합니다. 일반 텍스트로 열린 `.env.local`, `.env.production.local`, `*.env`에는 `.env`의 강조 규칙을, `Dockerfile.dev` 같은 파일에는 Dockerfile 규칙을 적용합니다. Vue 플러그인이 없으면 `.vue`의 HTML 태그를 강조합니다. 설정에서 직접 연결한 파일 형식은 유지합니다.

아이콘은 보이지만 TSX나 Python 코드에 색상이 없다면 **Settings → Plugins → Installed → TextMate Bundles**가 켜져 있는지 확인하세요. 사용할 수 있는 문법은 **Settings → Editor → TextMate Bundles**에서 확인합니다.

**Project** 트리는 기본으로 Git 무시 항목을 표시합니다. `.env.local` 같은 파일은 더블클릭해 편집할 수 있습니다. 숨기려면 트리 오른쪽 위 **⋯ → Git 무시 항목 표시**를 끕니다. 선택은 폴더마다 기억합니다. 0.13은 켠 폴더만 기록했으므로 업그레이드하면 모든 폴더가 표시로 시작합니다. Git 상태 색상이 켜져 있으면 IDEA 테마의 **Ignored** 색상을 사용합니다. `build`나 `node_modules`는 펼친 한 단계만 읽고 접으면 하위 목록을 해제합니다. Git이 무시하지 않는 파일은 처음부터 모두 읽으므로 트리에서 이름을 입력해 찾을 수 있습니다. 다른 프로그램에서 바꾼 파일은 펼친 폴더 범위에서 트리에 자동으로 반영됩니다. 폴더 검색·일괄 바꾸기와 **Changes**에서는 Git 무시 파일을 제외합니다.

찾기·바꾸기 창은 바깥의 편집기나 폴더 트리를 클릭하면 닫힙니다. 오른쪽 위 핀을 켜면 다른 곳을 클릭해도 창이 열려 있습니다.

LightEdit 창을 닫으면 Windows가 다음 포커스를 정합니다. 이미 열려 있는 폴더를 최근 목록이나 실행기에서 직접 선택하면 해당 창이 앞으로 옵니다.

폴더 바꾸기에서 **Replace**는 선택한 결과에, **Replace All**은 미리보기 한도를 넘어 현재 폴더의 모든 일치 항목에 적용됩니다. 일괄 변경은 한 번의 실행 취소로 되돌릴 수 있습니다. 이미 수정 중이던 문서는 미저장 상태를 유지합니다. Git 저장소에서는 추적 파일과 무시되지 않은 새 파일이 대상이며, 일반 폴더에서는 `node_modules`, `build` 등 의존성·빌드 폴더를 건너뜁니다.

## LightEdit 기능 설정 (0.9.0부터)

LightEdit 창에서 **File → LightEdit Folder Settings…**를 선택합니다. 기본 키맵에서는 `Ctrl+Alt+S`를 누른 뒤 **Tools → LightEdit Folder**로 들어갈 수도 있습니다.

| 선택할 곳 | 바꿀 수 있는 것 |
| --- | --- |
| **폴더 기능** | 폴더 트리, Git 변경 목록·diff, 브랜치·파일 상태 색상을 각각 켜거나 끕니다. 0.10.0부터 폴더 찾기의 기본값은 **IDEA 기본 검색**입니다. 기존에 저장한 빠른 검색·옵션 검색 선택도 사용할 수 있습니다. **사용 안 함**을 선택하면 폴더 찾기와 바꾸기가 함께 꺼집니다. `Ctrl+Shift+N`은 파일 이름·경로, 이름만, 끄기 중에서 선택합니다. |
| **IDEA 기능 목록 → IDEA 명령** | 이름·ID·단축키로 검색합니다. **사용**은 LightEdit에서 해당 명령의 실행을 제어하고 **고정**은 **IDE Menus → 고정한 명령**에 추가합니다. **제한·관리 항목**을 선택하면 전체 프로젝트가 필요하거나 다른 화면에서 관리하는 명령도 볼 수 있습니다. |
| **IDEA 기능 목록 → 내장 플러그인** | 설치된 플러그인의 로드 상태를 확인합니다. 플러그인을 선택하고 **Plugins에서 활성화·비활성화…**를 누르면 IDEA의 플러그인 관리 화면에서 의존성과 재시작 필요 여부를 확인하며 바꿀 수 있습니다. 도구 창·자동 확장·메뉴 그룹은 등록 상태를 조회할 수 있습니다. |
| **폴더 기능 → Windows 실행 프리셋** | Windows 전용 프로필의 Ultimate 모듈 사용 여부를 Light 또는 Standard로 선택합니다. 모든 LightEdit 창을 닫고 LE 아이콘에서 폴더를 열면 적용됩니다. |

**Apply** 또는 **OK**를 누르면 같은 프로필에 열린 LightEdit 창에 폴더 기능과 명령 설정이 함께 적용됩니다. 이 설정은 해당 PC의 프로필에 저장됩니다. 일반 IDEA와 전용 LightEdit 실행기는 각자의 프로필에 플러그인 상태를 보관합니다.

## 내 PC의 프로젝트와 아이콘

`ij-light.ps1`만 실행하면 최근 프로젝트 화면이 열립니다. 명령을 PATH에 추가하지 않은 환경에서는 아래처럼 설치 폴더의 스크립트를 직접 호출할 수 있습니다. 예시는 기본 설치 경로입니다.

```powershell
$lightEdit = "$env:LOCALAPPDATA\LightEditWindows\App\ij-light.ps1"
& $lightEdit .
& $lightEdit 'D:\Projects\Editor' 'D:\Projects\Docs'
& $lightEdit -Group daily
```

그룹과 별칭은 선택 사항입니다. 각 PC에서 `%LOCALAPPDATA%\LightEditWindows\User\projects.json`을 만들고 그 컴퓨터에 있는 폴더를 지정합니다. 예를 들어 다음 설정은 `daily`를 두 창으로 엽니다.

```json
{
  "aliases": {
    "editor": "%USERPROFILE%/Projects/Editor",
    "docs": "%USERPROFILE%/Projects/Docs"
  },
  "groups": { "daily": ["editor", "docs"] }
}
```

기본 설치는 PC에 설치된 IDEA의 아이콘 오른쪽 아래에 민트색 **L** 배지를 붙입니다. 0.8.1 사용자도 새 버전의 `.\install.ps1`을 실행하면 기존 시작 메뉴와 작업 표시줄 고정 항목에 적용됩니다. 열려 있던 LightEdit 창은 저장하고 다시 열면 새 아이콘을 사용합니다.

`-IconPath`로 지정한 개인 아이콘은 같은 `User` 디렉터리의 `icon.ico`에 저장되며 업데이트 후에도 우선합니다. 이 파일을 제거하고 설치기를 다시 실행하면 기본 L 배지로 돌아갑니다. 최근 목록, 실제 경로, 프로필, 캐시, 로그와 개인 아이콘은 각 사용자의 Windows 데이터 디렉터리에 있습니다. 사용에 계정이나 API 키가 필요하지 않습니다.

## 빌드와 검증

소스 빌드는 Java 21과 Gradle Wrapper를 사용합니다. 배포본의 컴파일 기준은 2025.2.5입니다. `-IdeHome`이 이 버전이면 로컬 SDK를 쓰고, 2025.2.6.2이면 Gradle이 컴파일용 2025.2.5 SDK를 받습니다. Windows 패키징 시에는 .NET Framework의 64비트 C# 컴파일러를 사용합니다.

```powershell
.\gradlew.bat buildPlugin verifyPluginProjectConfiguration verifyPluginStructure verifyPlugin
.\windows\package.ps1 -IdeHome 'D:\Apps\IntelliJ IDEA'
.\tests\windows-smoke.ps1 -Bundle '.\build\distributions\lightedit-folder-0.17.0-windows-x64.zip' -IdeHome 'D:\Apps\IntelliJ IDEA' -WithEditor
.\tests\windows-smoke.ps1 -Bundle '.\build\distributions\lightedit-folder-0.17.0-windows-x64.zip' -Setup '.\build\distributions\lightedit-folder-0.17.0-setup.exe' -IdeHome 'D:\Apps\IntelliJ IDEA'
```

Setup EXE, Windows ZIP, 플러그인 ZIP과 체크섬은 `build/distributions/`에 생성됩니다. 패키징은 SHA-512를 고정한 Inno Setup 컴파일러를 빌드 폴더에 받습니다. 오프라인 빌드에서는 `-InnoCompiler`로 설치된 Inno Setup 7의 `ISCC.exe` 경로를 줄 수 있습니다.

새 버전을 배포하려면 `gradle.properties`의 `pluginVersion`을 올리고 변경 사항을 커밋한 뒤 `git push origin main`을 실행합니다. GitHub Actions는 같은 EXE를 두 지원 IDEA 버전에서 x64와 Windows 11 ARM64 각각에 설치해 검증합니다. 모두 통과하면 검증한 커밋에 버전 태그를 만들고 EXE·두 ZIP·`SHA256SUMS`를 게시합니다. 같은 버전의 공개 릴리스는 한 번만 생성됩니다. 릴리스 설명은 `.github/release-notes/<버전>.md`에서 읽고, 해당 파일이 없으면 GitHub가 생성합니다.

편집기 검증은 JetBrains 최초 실행 절차를 마친 Windows 계정에서 합니다. 위 `-WithEditor` 명령을 각 빌드에 실행하면 실제 창 세 개에서 Git diff, 저장, 재시작 후 탭 복원과 Git 비활성 상태의 편집을 확인합니다. 별도 테스트 플러그인과 프로젝트는 임시 프로필에서만 사용합니다.

독립 창과 최근 프로젝트 메뉴는 IDEA의 내부 LightEdit·메뉴 API를 사용합니다. `gradle.properties`의 `supportedIdes`에 검증 대상을 오래된 순서로 기록합니다. 배포 플러그인은 가장 오래된 대상에서 컴파일하며 IDEA 플러그인 설명자의 호환 범위는 첫 빌드부터 마지막 빌드까지입니다. Windows 설치기는 목록에 있는 정확한 버전·빌드 조합을 선택합니다. Plugin Verifier는 각 빌드에서 바이너리 호환성과 `verification/internal-api-baseline.txt`의 내부 API 사용 지점을 검사합니다. [JetBrains Plugin Verifier](https://plugins.jetbrains.com/docs/intellij/verifying-plugin-compatibility.html)

## English quick start

LightEdit Folder opens one window per folder in a shared IntelliJ IDEA process, with a persistent tree, fast file search, and staged and unstaged Git diffs. One Windows installer targets **x64 and ARM64** and supports **IntelliJ IDEA Ultimate 2025.2.5 (IU-252.28238.7)** and **2025.2.6.2 (IU-252.28539.54)**.

In 0.17.0, press **Ctrl+Space** or choose **Edit → Basic Completion** in a Windows folder window. In plain-text and TextMate editors, LightEdit suggests words from the current JS, JSX, TS, TSX or Python document and keywords for its language. Dotenv suggestions include variable names only. Disable the option under **LightEdit Folder Settings…** to restore the IDE's original suggestions.

Version 0.16.0 adds file icons for JavaScript, TypeScript, JSX, TSX, Python, dotenv and other common files. The Windows editor shows the selected file’s language in the status bar. Keep **TextMate Bundles** enabled for syntax highlighting in the Light preset. Files such as `.env.local` use the dotenv highlighting available for `.env` without changing your IDE file associations.

The installer adds a mint **L** to the lower-right corner of your installed IntelliJ IDEA icon. Existing LightEdit taskbar pins are updated automatically. A personal ICO supplied with `-IconPath` takes precedence on later upgrades.

From 0.9.0, open **File → LightEdit Folder Settings…** or **Settings → Tools → LightEdit Folder** to configure folder search, the sidebar, Git indicators and native action availability. You can pin compatible commands in **IDE Menus** and manage bundled plugins through the linked IDEA Plugins page.

Version 0.10.0 adds IDEA's native **Find in Files** and **Replace in Files** dialogs to LightEdit. Each dialog searches its own folder. Replace All uses a single undo command and preserves unsaved edits. Existing explicit search preferences carry over on upgrade.

The LightEdit icon opens IDEA's Welcome screen. Select a recent project, click **Open**, or drop folders from Explorer to open them in LightEdit. To defer starting the IDE until you select a folder, enable **빠른 시작 사용** under **LightEdit Folder Settings… → 폴더 기능**.

The Project tree shows Git-ignored entries by default. Clear **Git 무시 항목 표시** in the tree's **⋯** menu to hide them for that folder. The tree reads one directory level on expansion and releases its children on collapse. Folder search, bulk replace and Git Changes continue to exclude ignored files.

Download the `-setup.exe` asset, choose the application directory and your installed IDEA, and open **LightEdit** from Start. Select **Create a desktop shortcut** during setup to also open LightEdit from your desktop. The checkbox is initially clear and remembers your choice on upgrades. The installer runs per user and is unsigned. Existing ZIP installations can be upgraded in place. To uninstall, close the affected IDE windows and select **Settings → Apps → Installed apps → LightEdit Folder**. For scripted installation, the Windows ZIP supports `-InstallDir` for LightEdit and `-IdeHome` for IDEA. Use `-IntegrateIdea` for regular IDEA integration or `-MemoryPreset Standard` to enable the Ultimate module in the dedicated profile. Open **Changes** or press `Alt+0` and select a file to see its diff.

## 라이선스

이 프로젝트의 소스, LE 폴더 그림과 L 배지 디자인은 MIT 라이선스로 배포합니다. 설치기는 사용자의 IntelliJ IDEA 설치본에서 IJ 아이콘을 읽어 배지를 합성합니다. IntelliJ IDEA와 그 아이콘은 JetBrains의 자산입니다. Gradle Wrapper는 Apache License 2.0을 따릅니다. [MIT 라이선스](LICENSE) · [Gradle Wrapper 라이선스](gradle/wrapper/LICENSE)
