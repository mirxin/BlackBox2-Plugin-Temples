#!/usr/bin/env bash
# 构建 plugin-xposed 插件并推送到设备 /sdcard，再让宿主安装。
#
# 用法：box-plugins/xposed-build-install.sh
# 产物：box-plugins/plugin-xposed/build/outputs/plugin/xposed.zip
set -euo pipefail

rootDir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$rootDir"

./gradlew :plugin-xposed:packagePlugin
adb push "$rootDir/plugin-xposed/build/outputs/plugin/xposed.zip" /sdcard

adb shell am broadcast -n xin.micro.blackboxa64/xin.micro.blackboxa.ControlApiReceiver \
  -a xin.micro.blackboxa64.API_CALL --es cmd "install" --es path "/sdcard/xposed.zip"
