#!/usr/bin/env bash
# ============================================================
# 我的小窝 HTML → Android APK 本地构建脚本（双轨工作流 · 轨道 A）
# 用法: bash build_life_apk.sh [project_dir]
# 产物: D:/life/<versionName>/life_<versionName>_local_<YYYYMMDD_HHMM>.apk
# 说明: 本地包用于快速安装测试；云端 CI 负责正式发布与留档。
# ============================================================
set -euo pipefail

ROOT="D:/life"
SDK="D:/dev_flutter_lvji/sdk"
GRADLE_BIN="D:/dev_flutter_lvji/cache/gradle/wrapper/dists/gradle-9.1.0-bin/a7zz1zpvyl3jaouarz82m4yky/gradle-9.1.0/bin/gradle.bat"
PROJECT="${1:-$(cd "$(dirname "$0")" && pwd)}"
[ -f "$PROJECT/app/build.gradle" ] || { echo "[ERROR] 未找到工程: $PROJECT/app/build.gradle"; exit 2; }

VER_NAME=$(sed -n "s/^[[:space:]]*versionName[[:space:]]*'\([^']*\)'.*/\1/p" "$PROJECT/app/build.gradle" | head -1)
VER_CODE=$(sed -n "s/^[[:space:]]*versionCode[[:space:]]*\([0-9]*\).*/\1/p" "$PROJECT/app/build.gradle" | head -1)
if [ -z "$VER_NAME" ] || [ -z "$VER_CODE" ]; then
  echo "[ERROR] 无法解析 versionName / versionCode"; exit 2
fi

TS=$(date +%Y%m%d_%H%M)
OUT_DIR="$ROOT/$VER_NAME"
LOG="$OUT_DIR/build_local_${VER_NAME}_${TS}.log"
mkdir -p "$OUT_DIR"

# 统一工具链环境（全部落盘 D: 盘）
export HOME="D:/dev_flutter_lvji/ghome"
export JAVA_HOME="$SDK/jdk17"
export ANDROID_HOME="$SDK/android"
export ANDROID_SDK_ROOT="$SDK/android"
export ANDROID_USER_HOME="$SDK/android/.android"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-D:/dev_flutter_lvji/cache/gradle}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
[ -f "$PROJECT/local.env" ] && set -a && . "$PROJECT/local.env" && set +a
export LIFE_STORE_FILE="${LIFE_STORE_FILE:-$PROJECT/release.keystore}"
export LIFE_KEY_ALIAS="${LIFE_KEY_ALIAS:-life}"
export LIFE_STORE_PASSWORD="${LIFE_STORE_PASSWORD:-}"
export LIFE_KEY_PASSWORD="${LIFE_KEY_PASSWORD:-}"

echo "=== 本地 APK 构建开始 $(date '+%Y-%m-%d %H:%M:%S') ==="
echo "版本: $VER_NAME (versionCode $VER_CODE)  轨道: A-本地"
echo "日志: $LOG"

cd "$PROJECT"
START_EPOCH=$(date +%s)
"$GRADLE_BIN" assembleRelease --no-daemon 2>&1 | tee "$LOG"
RC=${PIPESTATUS[0]}
if [ "$RC" -ne 0 ]; then
  echo "[ERROR] 构建失败，退出码 $RC，详见 $LOG"; exit "$RC"
fi

SRC="$PROJECT/app/build/outputs/apk/release/app-release.apk"
[ -f "$SRC" ] || { echo "[ERROR] 产物缺失: $SRC"; exit 1; }
MTIME=$(stat -c %Y "$SRC")
[ "$MTIME" -ge "$START_EPOCH" ] || { echo "[ERROR] 产物时间戳早于本次构建，疑似旧包"; exit 1; }

JAR="$JAVA_HOME/bin/jar.exe"
APKSIGNER="$ANDROID_HOME/build-tools/36.0.0/apksigner.bat"
"$JAR" tf "$SRC" > /dev/null 2>&1 || { echo "[ERROR] APK ZIP 完整性校验失败"; exit 1; }
"$APKSIGNER" verify --verbose "$SRC" > "$OUT_DIR/apksigner_verify_${VER_NAME}_${TS}.txt" 2>&1 || {
  echo "[ERROR] APK 签名校验失败"; exit 1;
}

DEST="$OUT_DIR/life_${VER_NAME}_local_${TS}.apk"
cp "$SRC" "$DEST"
SIZE=$(du -h "$DEST" | cut -f1)
SHA=$(sha256sum "$DEST" | cut -d' ' -f1)
echo ""
echo "[OK] $DEST  ($SIZE)  SHA256=$SHA"
echo "=== 完成 $(date '+%Y-%m-%d %H:%M:%S') · 轨道 A 本地测试包 ==="
