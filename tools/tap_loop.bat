@echo off
chcp 65001 >nul
REM ============================================================
REM   明日之后 连点器 · ADB 免安装版
REM   手机开「开发者选项 → USB调试」，USB 连电脑后双击本文件
REM   Ctrl+C 停止
REM
REM   说明：用设备端的 shell 循环，只建一次 adb 连接。
REM   但由于 `input tap` 每次都要 fork 一个 Java 进程，
REM   实测单点周期下限约 130~200ms（约 5~7 次/秒），
REM   想要更快请看 README 的 minitouch 方案。
REM ============================================================

set X=540
set Y=1200
set INTERVAL=0.10

echo.
echo   目标坐标: (%X%, %Y%)
echo   间隔: %INTERVAL%s
echo   正在连接…
echo.

adb devices
adb shell "while true; do input tap %X% %Y%; sleep %INTERVAL%; done"
