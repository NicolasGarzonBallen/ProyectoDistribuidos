# Recolector del data lake: recibe las lineas de los modulos, escribe Parquet limpio y lo sube al bucket.
FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY *.py redaction_policy.json ./
RUN useradd -m app && mkdir -p /data && chown app /data
USER app
ENV DATALAKE_ROOT=/data PYTHONUNBUFFERED=1 PORT=8090
EXPOSE 8090
CMD ["python", "service.py"]
