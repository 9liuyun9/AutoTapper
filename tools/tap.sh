#!/system/bin/sh
# ============================================================
#  明日之后 连点器 · 设备端脚本（不需要电脑常驻）
#
#  用法：
#    1. 把本文件推到手机： adb push tap.sh /sdcard/tap.sh
#    2. 进 shell：       adb shell
#    3. 运行：           sh /sdcard/tap.sh 540 1200 0.10
#
#  参数： $1=X  $2=Y  $3=间隔秒（可小数）
#  停止： Ctrl+C 或另开一个终端 pkill -f tap.sh
# ============================================================

X=${1:-540}
Y=${2:-1200}
GAP=${3:-0.10}

echo "连点中 坐标=($X,$Y) 间隔=${GAP}s  —— Ctrl+C 停止"

while true; do
    input tap "$X" "$Y"
    sleep "$GAP"
done
