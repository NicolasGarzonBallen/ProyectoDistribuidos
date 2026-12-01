#!/usr/bin/env bash
# Version bash/curl de medir-cache.ps1 (Linux, macOS o Git Bash).
# Uso: ./medir-cache.sh https://api-gateway.xxxx.codeengine.appdomain.cloud 'PASSWORD_ADMIN' [N]
set -euo pipefail
GW="${1%/}"; PASS="$2"; N="${3:-50}"

TOKEN=$(curl -s -X POST "$GW/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"admin\",\"password\":\"$PASS\"}" | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')

QUERIES=("/api/materias?pageNumber=0&pageSize=10&sortBy=name"
         "/api/materias?pageNumber=1&pageSize=10&sortBy=name"
         "/api/materias?pageNumber=0&pageSize=20&sortBy=credits&sortDirection=DESC"
         "/api/materias?name=Calculo&pageSize=10"
         "/api/materias?semester=5&pageSize=10")

run() { # $1 = etiqueta, $2 = cabecera extra
  local times=() hits=0 misses=0 other=0
  for ((i=0; i<N; i++)); do
    q="${QUERIES[$((i % ${#QUERIES[@]}))]}"
    out=$(curl -s -o /dev/null -D - -w 'TIME:%{time_total}\n' -H "Authorization: Bearer $TOKEN" ${2:+-H "$2"} "$GW$q")
    t=$(echo "$out" | sed -n 's/^TIME://p'); times+=("$(awk -v t="$t" 'BEGIN{printf "%.1f", t*1000}')")
    c=$(echo "$out" | tr -d '\r' | sed -n 's/^[Xx]-[Cc]ache: //p')
    case "$c" in HIT) hits=$((hits+1));; MISS) misses=$((misses+1));; *) other=$((other+1));; esac
  done
  printf '%s\n' "${times[@]}" | sort -n | awk -v l="$1" -v n="$N" -v h="$hits" -v m="$misses" -v o="$other" \
    '{a[NR]=$1; s+=$1} END {printf "%-28s n=%d prom=%.1fms p50=%.1fms p95=%.1fms min=%.1fms max=%.1fms HIT=%d MISS=%d otros=%d\n",
      l, n, s/n, a[int(n*0.5)+1], a[int(n*0.95)], a[1], a[n], h, m, o}'
}

curl -s -o /dev/null -X POST -H "Authorization: Bearer $TOKEN" "$GW/api/cache/stats/reset"
run "Sin cache (X-Cache-Bypass)" "X-Cache-Bypass: true"
run "Con cache (Redis)" ""
echo "Estadisticas del Gateway:"; curl -s -H "Authorization: Bearer $TOKEN" "$GW/api/cache/stats"; echo
