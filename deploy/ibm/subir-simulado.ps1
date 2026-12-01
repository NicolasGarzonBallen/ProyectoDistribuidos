<#
  Sube el SEMESTRE SIMULADO (carpeta datalake_sim, ya procesada con collector.py y compact.py) al bucket
  del data lake con el prefijo "simulado/", separado de los datos reales y fuera de la regla de retencion.

  Usa la llave del recolector (el unico que escribe) leyendola de IBM Cloud solo en memoria: no se imprime
  ni se guarda en disco. Requiere Python con: pip install -r datalake\requirements.txt

  Uso (desde deploy\ibm):  .\subir-simulado.ps1 -Bucket logs-datalake-grupo4
#>
param(
    [string]$Bucket = "logs-datalake-grupo4",
    [string]$Root = "..\..\datalake_sim"
)
$ErrorActionPreference = "Stop"
ibmcloud target -r us-south -g Default | Out-Null
if ($LASTEXITCODE -ne 0) { throw "No hay sesion en IBM Cloud: ejecute 'ibmcloud login' primero" }
$key = (ibmcloud resource service-key hmac-datalake-recolector --output json | ConvertFrom-Json)
if ($key -is [array]) { $key = $key[0] }
$env:COS_ACCESS_KEY = $key.credentials.cos_hmac_keys.access_key_id
$env:COS_SECRET_KEY = $key.credentials.cos_hmac_keys.secret_access_key
Remove-Variable key
try {
    python "$PSScriptRoot\..\..\datalake\upload.py" --root $Root --cloud ibm --bucket $Bucket --prefix simulado --prune
    if ($LASTEXITCODE -ne 0) { throw "Fallo la subida" }
} finally {
    Remove-Item Env:COS_ACCESS_KEY, Env:COS_SECRET_KEY -ErrorAction SilentlyContinue
}
