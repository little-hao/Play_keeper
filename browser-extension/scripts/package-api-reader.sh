#!/bin/sh
set -eu
script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
extension_dir="$script_dir/../extension"
output_dir="$script_dir/../dist"
mkdir -p "$output_dir"
target="$output_dir/PlayKeeper-Windows-v1.8.14-api-read-test.zip"
if [ -e "$target" ]; then
  echo "测试包已存在，请先核对后再重新生成：$target" >&2
  exit 1
fi
cd "$extension_dir"
node -e 'if (require("./manifest.json").version !== "1.8.14") throw Error("历史打包脚本仅适用于1.8.14源码，请使用当前版本打包脚本");'
zip -q "$target" manifest.json background.js license-config.js license-client.js \
  god-planner-core.js play-keeper-auto-capture.user.js play-keeper-god-planner.js \
  play-keeper-god-transactions.js afk-read-core.js afk-read-panel.js README-v1.8.14.md
shasum -a 256 "$target"
