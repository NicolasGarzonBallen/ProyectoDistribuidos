#!/bin/sh
# Genera la configuracion de credenciales de SeaweedFS desde variables de entorno y arranca el S3 local.
set -e
sed -e "s/__ACCESS__/$S3_ACCESS_KEY/" -e "s/__SECRET__/$S3_SECRET_KEY/" /cfg/s3.json.template > /tmp/s3.json
exec weed server -dir=/data -s3 -s3.port=9000 -s3.config=/tmp/s3.json -master.volumeSizeLimitMB=64 -master.volumePreallocate=false -volume.max=40
