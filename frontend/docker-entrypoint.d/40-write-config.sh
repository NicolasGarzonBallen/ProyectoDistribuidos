#!/bin/sh
# Genera config.js con la URL publica del API Gateway al arrancar el contenedor,
# para no reconstruir la imagen cuando cambia la URL (se pasa como variable de entorno).
set -e
cat > /usr/share/nginx/html/config.js <<CFG
window.APP_CONFIG = { API_BASE_URL: "${API_BASE_URL:-http://localhost:8080}" };
CFG
echo "config.js generado con API_BASE_URL=${API_BASE_URL:-http://localhost:8080}"
