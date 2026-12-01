<#
  Prepara el DATA LAKE en IBM Cloud Object Storage (una sola vez). Las llaves nunca se imprimen ni se escriben en disco.

    1. Bucket privado (por defecto logs-datalake-grupo4) en la misma instancia lab4-cos de fotos y PDFs.
    2. Regla de retencion: borra a los 30 dias los datos REALES (prefijo "year="). Los simulados van en
       "simulado/" y no los toca la regla: duran hasta la sustentacion.
    3. Dos Service IDs con minimo privilegio sobre ESE bucket:
         sid-datalake-recolector  Writer  (solo el recolector escribe)
         sid-datalake-analista    Reader  (quien analiza solo lee)
    4. Llave HMAC del recolector -> secreto "collector-secrets" de Code Engine.
       Token de ingesta y sal del hash (aleatorios) -> secreto "datalake-ingest" (lo usan los 5 modulos).

  Requisitos: "ibmcloud login" hecho y el proyecto de Code Engine creado.
  Uso (desde deploy\ibm):
    .\configurar-datalake.ps1 -Bucket logs-datalake-grupo4 -Project lab4-grupoN
  Luego: .\desplegar-cambios.ps1   (crea la app datalake-collector y conecta los modulos)
#>
param(
    [string]$Bucket = "logs-datalake-grupo4",
    [string]$CosInstance = "lab4-cos",
    [string]$Project = "lab4-grupoN",
    [int]$RetencionDias = 30
)
$ErrorActionPreference = "Stop"
function Paso([string]$t) { Write-Host "`n==> $t" -ForegroundColor Cyan }
function Aleatorio([int]$n) { -join ((48..57) + (65..90) + (97..122) | Get-Random -Count $n | ForEach-Object { [char]$_ }) }

ibmcloud target -r us-south -g Default | Out-Null
if ($LASTEXITCODE -ne 0) { throw "No hay sesion en IBM Cloud: ejecute 'ibmcloud login' primero" }

Paso "Instancia de Object Storage $CosInstance"
$cosJson = ibmcloud resource service-instance $CosInstance --output json | ConvertFrom-Json
$cosGuid = $cosJson[0].guid
$cosCrn = $cosJson[0].crn
if (-not $cosGuid) { throw "No existe la instancia $CosInstance" }

Paso "Bucket $Bucket (us-south, privado)"
ibmcloud plugin show cloud-object-storage 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) { ibmcloud plugin install cloud-object-storage -f | Out-Null }
ibmcloud cos config crn --crn $cosCrn --force | Out-Null
ibmcloud cos bucket-head --bucket $Bucket --region us-south 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) {
    ibmcloud cos bucket-create --bucket $Bucket --ibm-service-instance-id $cosGuid --region us-south --class smart
    if ($LASTEXITCODE -ne 0) { throw "No se pudo crear el bucket (el nombre debe ser unico en todo IBM Cloud)" }
} else { Write-Host "Ya existia." }

Paso "Regla de retencion: $RetencionDias dias para los datos reales (prefijo year=)"
$regla = @{ Rules = @(@{ ID = "retencion-datos-reales"; Status = "Enabled"; Filter = @{ Prefix = "year=" }; Expiration = @{ Days = $RetencionDias } }) } |
    ConvertTo-Json -Depth 6 -Compress
$tmp = Join-Path $env:TEMP "lifecycle-datalake.json"
[IO.File]::WriteAllText($tmp, $regla)
ibmcloud cos bucket-lifecycle-configuration-put --bucket $Bucket --region us-south --lifecycle-configuration "file://$tmp"
Remove-Item $tmp
if ($LASTEXITCODE -ne 0) { Write-Host "No se pudo poner la regla por CLI: hagalo en la consola (bucket > Configuration > Expiration rules, prefijo year=, $RetencionDias dias)" -ForegroundColor Yellow }

Paso "Service IDs con permiso SOLO sobre el bucket"
foreach ($sid in @(@{ n = "sid-datalake-recolector"; r = "Writer"; d = "Recolector del data lake: escribe Parquet" },
                   @{ n = "sid-datalake-analista"; r = "Reader"; d = "Analistas: solo leen el data lake" })) {
    ibmcloud iam service-id $sid.n 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { ibmcloud iam service-id-create $sid.n -d $sid.d | Out-Null }
    # resource-type debe ser la palabra "bucket" y resource el NOMBRE del bucket
    ibmcloud iam service-policy-create $sid.n --roles $sid.r --service-name cloud-object-storage `
        --service-instance $cosGuid --resource-type bucket --resource $Bucket 2>$null | Out-Null
    Write-Host ("  {0}: {1}" -f $sid.n, $sid.r)
}

Paso "Llave HMAC del recolector -> secreto collector-secrets (sin mostrarla)"
$raw = ibmcloud resource service-key hmac-datalake-recolector --output json 2>$null
if ($LASTEXITCODE -ne 0) {
    $raw = ibmcloud resource service-key-create hmac-datalake-recolector --instance-name $CosInstance `
        --service-id sid-datalake-recolector --parameters '{\"HMAC\":true}' --output json
    if ($LASTEXITCODE -ne 0) { throw "No se pudo crear la llave HMAC" }
}
$key = ($raw | ConvertFrom-Json); if ($key -is [array]) { $key = $key[0] }
$hmac = $key.credentials.cos_hmac_keys
if (-not $hmac.access_key_id) { throw "La llave no trae cos_hmac_keys (debe crearse con HMAC=true)" }

ibmcloud ce project select --name $Project | Out-Null
if ($LASTEXITCODE -ne 0) { throw "No existe el proyecto de Code Engine '$Project'" }
$lit = @("--from-literal", "DATALAKE_CLOUD=ibm", "--from-literal", "DATALAKE_BUCKET=$Bucket",
         "--from-literal", "COS_ENDPOINT=https://s3.us-south.cloud-object-storage.appdomain.cloud",
         "--from-literal", "COS_ACCESS_KEY=$($hmac.access_key_id)", "--from-literal", "COS_SECRET_KEY=$($hmac.secret_access_key)")
ibmcloud ce secret get --name collector-secrets 2>$null | Out-Null
if ($LASTEXITCODE -eq 0) { ibmcloud ce secret update --name collector-secrets @lit | Out-Null } else { ibmcloud ce secret create --name collector-secrets @lit | Out-Null }
if ($LASTEXITCODE -ne 0) { throw "No se pudo guardar collector-secrets" }

Paso "Token de ingesta y sal del hash -> secreto datalake-ingest"
ibmcloud ce secret get --name datalake-ingest 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) {
    ibmcloud ce secret create --name datalake-ingest --from-literal "DATALAKE_INGEST_TOKEN=$(Aleatorio 40)" `
        --from-literal "DATALAKE_HASH_SALT=$(Aleatorio 32)" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "No se pudo crear datalake-ingest" }
} else { Write-Host "Ya existia (no se cambia: cambiar la sal cambiaria los hash de los usuarios)." }
Remove-Variable raw, key, hmac, lit

Write-Host "`nListo. Bucket $Bucket con retencion de $RetencionDias dias en year=, Service IDs y secretos creados." -ForegroundColor Green
Write-Host "La llave de LECTURA (sid-datalake-analista) se crea cuando alguien vaya a analizar: consola > lab4-cos > Service credentials >"
Write-Host "New credential > Service ID sid-datalake-analista, Include HMAC Credential. Se usa con download.py (COS_ACCESS_KEY / COS_SECRET_KEY)."
Write-Host "Siguiente paso: .\desplegar-cambios.ps1"
