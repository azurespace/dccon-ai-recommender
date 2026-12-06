#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APK_PATH="$SCRIPT_DIR/app/build/outputs/apk/debug/app-debug.apk"

echo "=== 디시콘 AI 추천 (DCCon AI Helper) — Galaxy Z Fold 8 설치 스크립트 ==="

if ! command -v adb >/dev/null 2>&1; then
  echo "[오류] adb를 찾을 수 없습니다. Android SDK Platform-Tools가 설치되어 있는지 확인하세요."
  exit 1
fi

if [ ! -f "$APK_PATH" ]; then
  echo "[정보] APK가 아직 빌드되지 않았습니다. 빌드를 시작합니다..."
  (cd "$SCRIPT_DIR" && ./gradlew :app:assembleDebug --no-daemon)
fi

echo "[정보] 연결된 Android 기기를 확인합니다 (USB 디버깅 또는 무선 디버깅 필요)..."
DEVICES=$(adb devices | awk 'NR>1 && $2=="device" {print $1}')

if [ -z "$DEVICES" ]; then
  echo "[대기] 연결된 기기가 없습니다. Galaxy Z Fold 8을 USB로 연결하고 'USB 디버깅 허용'을 눌러주세요..."
  adb wait-for-device
  DEVICES=$(adb devices | awk 'NR>1 && $2=="device" {print $1}')
fi

FIRST_DEVICE=$(echo "$DEVICES" | head -n 1)
MODEL=$(adb -s "$FIRST_DEVICE" shell getprop ro.product.model 2>/dev/null | tr -d '\r')
ANDROID_VER=$(adb -s "$FIRST_DEVICE" shell getprop ro.build.version.release 2>/dev/null | tr -d '\r')

echo "[확인] 대상 기기: ${MODEL:-Unknown} (Android ${ANDROID_VER:-?}, serial: $FIRST_DEVICE)"
echo "[설치] APK 설치 중: $APK_PATH"
adb -s "$FIRST_DEVICE" install -r -g "$APK_PATH"

echo ""
echo "✅ 설치 완료!"
echo ""
echo "다음 순서로 설정해 주세요:"
echo "  1) 앱 실행: adb -s $FIRST_DEVICE shell am start -n com.dccon.aihelper/.MainActivity"
echo "  2) '설정 & 연동' 탭에서 [Sign in with ChatGPT] 버튼으로 ChatGPT 계정 로그인"
echo "  3) '다른 앱 위에 표시' 권한 허용 + '접근성 → 설치된 앱 → 디시콘 AI 추천' 활성화"
echo "  4) '내 디시콘' 탭에서 평소 자주 쓰는 디시콘 리스트 등록 (또는 JSON 가져오기)"
echo "  5) 디시인사이드 앱을 열면 플로팅 버튼이 나타나며, 현재 글/댓글에 맞는 디시콘을 추천합니다."
