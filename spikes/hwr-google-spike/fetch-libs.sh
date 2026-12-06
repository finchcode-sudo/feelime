#!/usr/bin/env bash
# 从 Google 拼音 4.5.2 arm64-v8a 的 APK 里取出手写库，放到 spike 的 jniLibs。
# 这些是 Google 的闭源二进制：只放本机，已被 .gitignore，禁止提交或随公开 Release 分发。
#
# 用法:
#   ./fetch-libs.sh                 # 不带参数：从 huaxianyan/ComebackGooglePinyinInput 公开仓库下载 APK
#   ./fetch-libs.sh /path/to.apk    # 或指定本地 APK
set -euo pipefail

URL="https://raw.githubusercontent.com/huaxianyan/ComebackGooglePinyinInput/master/original/google-pinyin-input-4.5.2.193126728-arm64-v8a.apk"
APK_SIZE=19148368
DEST="$(cd "$(dirname "$0")" && pwd)/app/src/main/jniLibs/arm64-v8a"
LIBS=(libhmm_gesture_hwr_zh.so libhwrword.so libgnustl_shared.so)

APK="${1:-}"
TMP=""
if [ -z "$APK" ]; then
    TMP="$(mktemp -d)"
    trap 'rm -rf "$TMP"' EXIT
    APK="$TMP/google-pinyin.apk"
    echo "下载 $URL"
    curl -fL --retry 3 -o "$APK" "$URL"
    GOT="$(wc -c < "$APK" | tr -d ' ')"
    if [ "$GOT" != "$APK_SIZE" ]; then
        echo "APK 大小不对：期望 $APK_SIZE，实际 $GOT（可能下载被截断或不是真文件）" >&2
        exit 1
    fi
fi

mkdir -p "$DEST"
if command -v unzip >/dev/null 2>&1; then
    for l in "${LIBS[@]}"; do
        unzip -o -j "$APK" "lib/arm64-v8a/$l" -d "$DEST" >/dev/null
    done
else
    python3 - "$APK" "$DEST" "${LIBS[@]}" <<'PY'
import sys, zipfile, os
apk, dest, *libs = sys.argv[1:]
z = zipfile.ZipFile(apk)
for l in libs:
    with open(os.path.join(dest, l), "wb") as f:
        f.write(z.read("lib/arm64-v8a/" + l))
PY
fi

# 核对主库大小（6926712 字节），防止拿到占位文件
SZ="$(wc -c < "$DEST/libhmm_gesture_hwr_zh.so" | tr -d ' ')"
if [ "$SZ" != "6926712" ]; then
    echo "libhmm_gesture_hwr_zh.so 大小不对：期望 6926712，实际 $SZ" >&2
    exit 1
fi
ls -l "$DEST"
