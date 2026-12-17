#!/usr/bin/env bash
# Simulates ultra-low bandwidth (30 kbps) and high latency (1,200 ms RTT -> 600ms each way)
# Usage:
#   sudo ./tools/netem_sim.sh start eth0
#   sudo ./tools/netem_sim.sh stop eth0
set -euo pipefail

ACTION="${1:-start}"
IFACE="${2:-lo}"

if [ "$ACTION" = "start" ]; then
  tc qdisc del dev "$IFACE" root 2>/dev/null || true
  tc qdisc add dev "$IFACE" root netem delay 600ms 50ms rate 30kbit
  echo "[netem] Applied 30 kbps + 1200ms RTT (600ms one-way) on $IFACE"
elif [ "$ACTION" = "stop" ]; then
  tc qdisc del dev "$IFACE" root 2>/dev/null || true
  echo "[netem] Cleared traffic shaping on $IFACE"
else
  echo "Usage: $0 {start|stop} [iface]"
  exit 1
fi
