# Frontend estatico servido por nginx sin privilegios (puerto 8080).
FROM nginxinc/nginx-unprivileged:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --chown=101:101 index.html app.js styles.css config.js /usr/share/nginx/html/
COPY --chmod=755 docker-entrypoint.d/40-write-config.sh /docker-entrypoint.d/40-write-config.sh
EXPOSE 8080
