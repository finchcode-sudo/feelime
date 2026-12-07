#!/usr/bin/env bash
# 取回 Gboard 手写引擎和中文手写模型（来自 finchcode-sudo/feelime 的 models release），
# 放进 spike 的 jniLibs 与 assets。这些是 Google 的闭源文件：只放本机，已被 .gitignore，
# 禁止提交进仓库。
#
# 用法: ./fetch-libs.sh
set -euo pipefail

BASE="https://github.com/finchcode-sudo/feelime/releases/download/models"
SO_NAME="libintegrated_shared_object.so"
SO_SIZE=33995120
ZIP_NAME="handwriting.zip"
ZIP_SIZE=32723834

HERE="$(cd "$(dirname "$0")" && pwd)"
SO_DEST="$HERE/app/src/main/jniLibs/arm64-v8a"
HWR_DEST="$HERE/app/src/main/assets/hwr"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

size_of() { wc -c < "$1" | tr -d ' '; }

mkdir -p "$SO_DEST" "$HWR_DEST"

echo "下载 $SO_NAME"
curl -fL --retry 3 -o "$TMP/$SO_NAME" "$BASE/$SO_NAME"
[ "$(size_of "$TMP/$SO_NAME")" = "$SO_SIZE" ] || { echo "$SO_NAME 大小不对" >&2; exit 1; }
cp "$TMP/$SO_NAME" "$SO_DEST/$SO_NAME"

echo "下载 $ZIP_NAME"
curl -fL --retry 3 -o "$TMP/$ZIP_NAME" "$BASE/$ZIP_NAME"
[ "$(size_of "$TMP/$ZIP_NAME")" = "$ZIP_SIZE" ] || { echo "$ZIP_NAME 大小不对" >&2; exit 1; }

if command -v unzip >/dev/null 2>&1; then
    unzip -o -q "$TMP/$ZIP_NAME" -d "$HWR_DEST"
else
    python3 - "$TMP/$ZIP_NAME" "$HWR_DEST" <<'PY'
import sys, zipfile
zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])
PY
fi

# 手势包（可选）：Gboard 的 scribe_chinese_* 两个文件夹，打成 handwriting2.zip 传到同一 release
echo "下载 handwriting2.zip（手势包，没有就跳过）"
if curl -fL --retry 3 -o "$TMP/handwriting2.zip" "$BASE/handwriting2.zip"; then
    python3 - "$TMP/handwriting2.zip" "$HWR_DEST" <<'PY'
import sys, zipfile
zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])
PY
else
    echo "没有 handwriting2.zip，跳过"
fi

ls -l "$SO_DEST"
find "$HWR_DEST" -type f -exec ls -l {} \;
