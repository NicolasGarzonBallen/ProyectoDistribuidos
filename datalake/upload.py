"""Sube lake/ (NUNCA raw/) al bucket del data lake.

    python upload.py --root datalake --cloud ibm --bucket logs-datalake-grupo4 [--prefix simulado] [--prune]

  --cloud   ibm | aws | s3 (S3 compatible, p. ej. SeaweedFS local con --endpoint)
  --prefix  carpeta dentro del bucket (los datos simulados van en "simulado/" para no mezclarlos)
  --prune   en cada particion subida, borra del bucket los archivos que ya no existen localmente
            (despues de compactar, los part-* pequenos se reemplazan por el part-compact-*)

Credenciales por variables de entorno (nunca en el repositorio):
  ibm: COS_ACCESS_KEY, COS_SECRET_KEY, COS_ENDPOINT (opcional)   aws: AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY
  s3 : S3_ENDPOINT, S3_ACCESS_KEY, S3_SECRET_KEY
Solo se suben archivos nuevos o cambiados (mismo nombre y tamano = ya esta).
"""
from __future__ import annotations

import argparse
from collections import defaultdict

from common import dirs, list_keys, s3_client


def upload(root, cloud: str, bucket: str, prefix: str = "", prune: bool = False, endpoint: str | None = None,
           partitions: list[str] | None = None, client=None, verbose: bool = True) -> dict:
    lake = dirs(root)["lake"]
    client = client or s3_client(cloud, endpoint)
    pre = (prefix.strip("/") + "/") if prefix else ""
    local = defaultdict(dict)   # particion -> {nombre: tamano}
    for f in lake.glob("year=*/month=*/day=*/service=*/*.parquet"):
        part = str(f.parent.relative_to(lake)).replace("\\", "/")
        if partitions is None or part in partitions:
            local[part][f.name] = f
    stats = {"subidos": 0, "sin_cambios": 0, "borrados_remoto": 0, "particiones": len(local)}
    for part, files in sorted(local.items()):
        remote = list_keys(client, bucket, f"{pre}{part}/")
        for name, path in files.items():
            key = f"{pre}{part}/{name}"
            if remote.get(key) == path.stat().st_size:
                stats["sin_cambios"] += 1
                continue
            client.upload_file(str(path), bucket, key, ExtraArgs={"ContentType": "application/vnd.apache.parquet"})
            stats["subidos"] += 1
        if prune:
            for key in remote:
                if key.rsplit("/", 1)[1] not in files:
                    client.delete_object(Bucket=bucket, Key=key)
                    stats["borrados_remoto"] += 1
    if verbose:
        print(f"Bucket {bucket}/{pre}: {stats['subidos']} subidos, {stats['sin_cambios']} sin cambios, "
              f"{stats['borrados_remoto']} borrados por --prune, {stats['particiones']} particiones")
    return stats


def main():
    ap = argparse.ArgumentParser(description="Sube lake/ al bucket (raw/ nunca se sube)")
    ap.add_argument("--root", default="datalake")
    ap.add_argument("--cloud", required=True, choices=["ibm", "aws", "s3"])
    ap.add_argument("--bucket", required=True)
    ap.add_argument("--prefix", default="")
    ap.add_argument("--prune", action="store_true")
    ap.add_argument("--endpoint", default=None)
    a = ap.parse_args()
    upload(a.root, a.cloud, a.bucket, a.prefix, a.prune, a.endpoint)


if __name__ == "__main__":
    main()
