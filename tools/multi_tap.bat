@echo off
chcp 65001 >nul
REM ============================================================
REM   多点轮询版：几个坐标轮流点（例：采集物 + 确认按钮）
REM   格式：每个点一行，TAP 一下加 sleep
REM   Ctrl+C 停止
REM ============================================================

set INTERVAL=0.10

echo   多点轮询中，Ctrl+C 停止

adb shell "while true; do ^
 input tap 540 1200; sleep %INTERVAL%; ^
 input tap 620 1180; sleep %INTERVAL%; ^
 input tap 800 1400; sleep %INTERVAL%; ^
 done"
