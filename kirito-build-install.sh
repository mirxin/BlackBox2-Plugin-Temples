#!/usr/bin/env bash
# 构建 plugin-kirito 插件并推送到设备 /sdcard，再让宿主安装。
#
# 用法：box-plugins/kirito-build-install.sh
# 产物：box-plugins/plugin-kirito/build/outputs/plugin/kirito.zip
set -euo pipefail

rootDir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$rootDir"

./gradlew :plugin-kirito:packagePlugin
adb push "$rootDir/plugin-kirito/build/outputs/plugin/kirito.zip" /sdcard

adb shell am broadcast -n xin.micro.blackboxa64/xin.micro.blackboxa.ControlApiReceiver \
  -a xin.micro.blackboxa64.API_CALL --es cmd "install" --es path "/sdcard/kirito.zip"
