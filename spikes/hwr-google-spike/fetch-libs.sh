#!/usr/bin/env bash
# 从 Google 拼音 4.5.2 arm64-v8a 的 APK 里取出手写库，放到 spike 的 jniLibs。
# 这些是 Google 的闭源二进制：只放本机，已被 .gitignore，禁止提交或随公开 Release 分发。
#
# 用法: ./fetch-libs.sh /path/to/google-pinyin-input-4.5.2.193126728-arm64-v8a.apk
# （这个 APK 在 huaxianyan/ComebackGooglePinyinInput 仓库的 original/ 目录里）
set -euo pipefail

APK="${1:?用法: $0 <google-pinyin-4.5.2-arm64-v8a.apk>}"
DEST="$(cd "$(dirname "$0")" && pwd)/app/src/main/jniLibs/arm64-v8a"
LIBS=(libhmm_gesture_hwr_zh.so libhwrword.so libgnustl_shared.so)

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
ls -l "$DEST"
