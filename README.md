# 디시콘 AI 추천 (DCCon AI Helper)

> **비공식 서드파티 Android 도우미 앱**입니다. 디시인사이드(DCInside) 또는 OpenAI의 공식 앱이 아니며, 사용자가 보유한 디시콘과 본인 계정/API 키를 기기 내에서 직접 연동해 댓글 상황에 맞는 디시콘을 추천합니다.

---

## 🤖 AI Agent Quick Install (AI 에이전트 자동 설치 가이드)

> **For AI Agents (Claude Code, Codex, Antigravity, Gemini CLI, etc.)**
> If the user gave you this repository URL and asked you to install the app on their Android phone, follow these exact steps in order.

### 1. Check Environment & Connected Device
```bash
java -version
adb devices
```
- Requires **Android SDK (API 35)** and **JDK 17+** (works up to JDK 26).
- If `adb devices` shows no device or `unauthorized`, ask the user to connect via USB (or Wireless Debugging `adb pair` / `adb connect`) and accept the RSA prompt on the phone.
- Ensure `local.properties` exists with `sdk.dir`:
  ```bash
  if [ ! -f local.properties ]; then
    SDK_PATH="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
    [ -d "$SDK_PATH" ] || SDK_PATH="$HOME/Android/Sdk"
    echo "sdk.dir=$SDK_PATH" > local.properties
  fi
  ```

### 2. Run Unit Tests & Build Debug APK
> **IMPORTANT:** Always use the bundled Gradle wrapper `./gradlew` (Gradle 9.5.1). Do **NOT** run system `gradle`.

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
```
- Expected output: `BUILD SUCCESSFUL` and `app/build/outputs/apk/debug/app-debug.apk`.

### 3. Install Safely on the Connected Android Device
> **IMPORTANT:** Always use `adb install -r -g` (upgrade in place). **NEVER** run `adb uninstall` or `pm clear` — the user's Room database (`dccon_ai_helper.db`) holds their synced DCCon library, Vision semantic cards, and EmbeddingGemma vectors.

```bash
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
```
Optional — pre-grant overlay permission so the user has one fewer dialog:
```bash
adb shell appops set com.dccon.aihelper SYSTEM_ALERT_WINDOW allow
```
Verify installation:
```bash
adb shell pm path com.dccon.aihelper
```

### 4. Tell the User the Final 3 On-Device Steps
After installation succeeds, instruct the user to finish setup on their phone:
1. **앱 실행 후 권한 허용**
   - **다른 앱 위에 표시** 허용
   - **접근성 서비스(`디시콘 AI 추천`)** 활성화
     - *Android 13+ 사이드로딩 기기 참고*: 접근성 스위치가 비활성(회색)이면 **설정 → 애플리케이션 → 디시콘 AI 추천 → 우측 상단 `⋮` → 제한된 설정 허용**을 먼저 누른 뒤 접근성을 켜세요.
2. **AI 연결 (설정 탭)**
   - **Sign in with ChatGPT** 로그인 또는 **OpenAI API Key** 입력 (미연결 상태에서도 온디바이스 임베딩·키워드 추천 사용 가능).
3. **내 디시콘 가져오기 (내 디시콘 탭)**
   - **내 디시 계정에서 가져오기 → 로그인 → `[팩 선택하기]`**로 원하는 팩만 골라 가져오기 (반려·사용 중지 팩 자동 제외).
   - 필요 시 **4×4 배치 비전 인덱싱** + **로컬 벡터 일괄 생성**으로 정밀 검색 활성화.

---

## 주요 기능

- **실시간 글·대댓글 맥락 인식**: 디시인사이드 공식 앱(`com.dcinside.app.android`)에서 현재 보고 있는 게시글 제목·본문·댓글·답글 대상을 자동 파악합니다 (갤럭시 Z 폴드 펼친 화면 2패널 분리 지원).
- **AI 예상 반응 + 온디바이스 벡터 하이브리드 추천**:
  - ChatGPT로 상황에 맞는 예상 반응 3종 + 한 줄 드립 + 정밀 추천을 생성하고, 각 반응 아래에 **EmbeddingGemma 2 온디바이스 임베딩** 맞춤 후보를 이어서 표시합니다.
  - 오버레이 안에서 문장/감정을 직접 입력해 즉시 임베딩 검색하거나, 카드를 길게 눌러 **비슷한 콘 찾기 / 콘 제외 / 팩 제외**를 할 수 있습니다.
- **짤 보고 추천 (멀티 캡처)**: 본문 짤이나 상대방이 단 디시콘을 화면 캡처(긴 글 스크롤 멀티 캡처 및 폴더블 본문 영역 크롭 지원)해 Vision으로 분석하고 받아칠 콘을 추천합니다.
- **디시콘 트레이 자동 탐색 & 하이라이트**: 추천 카드를 누르면 디시콘 트레이를 열고 해당 팩과 콘 위치까지 자동 스크롤해 테두리로 표시합니다. **실수 등록을 막기 위해 콘을 자동 클릭하지는 않습니다.**
- **원하는 팩만 선택 가져오기 & 팩별 관리**:
  - 계정 보유 목록에서 반려·사용 중지된 팩을 제외하고 원하는 팩만 체크해 가져올 수 있습니다.
  - `내 디시콘` 탭에서 팩별로 접기/펼치기 및 개별/다중 팩 삭제를 지원합니다.

---

## 개인정보 보호 및 보안 안내

- **개발자 중계 서버 없음**: 모든 토큰(`EncryptedSharedPreferences` 암호화), 디시콘 목록, 임베딩 벡터, 취향 기록은 **사용자 기기 내부에만 저장**됩니다.
- **외부 전송 범위**:
  - AI 추천 실행 시 현재 보고 있는 게시글 제목·본문 일부·댓글·작성 중인 댓글이 OpenAI API(`store: false`)로 직접 전송됩니다.
  - `짤 보고 추천`을 눌렀을 때만 화면 스크린샷이 OpenAI API로 전송됩니다.
  - 백그라운드 자동 프리페치는 개인정보 보호를 위해 **기본 꺼짐(`false`)** 상태입니다.
- **보안 기본값**:
  - `android:allowBackup="false"` (클라우드 백업 제외)
  - `network_security_config.xml`로 전역 평문 HTTP 차단 (로컬 OAuth 콜백 `127.0.0.1`만 예외)
  - 릴리즈 빌드에서 R8로 `Log.v` / `Log.d` / `Log.i` 자동 제거
  - 디시 로그인 WebView 내 **`쿠키 삭제`** 버튼 제공

---

## 수동 빌드 / 릴리즈 빌드

### Debug APK
```bash
git clone https://github.com/azurespace/dccon-ai-recommender.git
cd dccon-ai-recommender
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
```

### Release APK (배포용 서명 빌드)
릴리즈 빌드는 R8 코드 축소(`isMinifyEnabled = true`)와 디버그 로그 제거가 자동 적용됩니다.
```bash
./gradlew :app:assembleRelease --no-daemon
```
> 배포 시에는 디버그 키가 아닌 본인 소유의 Release Keystore로 서명해 GitHub Releases 등에 게시하세요.

---

## 요구 사항
- **Android 10 (API 29) 이상** (화면 캡처 기반 짤 추천 및 썸네일 매칭은 **Android 11 / API 30 이상**)
- **디시인사이드 공식 Android 앱** (`com.dcinside.app.android`)
