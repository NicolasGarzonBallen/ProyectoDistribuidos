<#
  Publica en IBM Cloud la version final (A1, A2, B3, roles y data lake) cuando las apps YA EXISTEN:
  construye las imagenes, las sube a Container Registry y actualiza cada app con la nueva etiqueta.
  La app del recolector del data lake (datalake-collector) se crea si todavia no existe.

  Requisitos: Docker Desktop encendido, "ibmcloud login" hecho y .\configurar-datalake.ps1 ejecutado una vez.
  Uso (desde deploy\ibm):
    .\desplegar-cambios.ps1                                   # las 7 apps, etiqueta 4.0
    .\desplegar-cambios.ps1 -Apps api-gateway -Tag 4.1        # solo una app
#>
param(
    [string]$Namespace = "lab4",
    [string]$Project = "lab4-grupoN",
    [string]$Tag = "4.0",
    [string[]]$Apps = @("datalake-collector", "auth-service", "subject-service", "student-service", "inscription-service", "api-gateway", "frontend")
)
$ErrorActionPreference = "Stop"
$registry = "us.icr.io"
$root = Resolve-Path "$PSScriptRoot\..\.."
$carpeta = @{ "datalake-collector" = "datalake" }

ibmcloud target -r us-south -g Default | Out-Null
if ($LASTEXITCODE -ne 0) { throw "No hay sesion en IBM Cloud: ejecute 'ibmcloud login' primero" }
ibmcloud ce project select --name $Project | Out-Null
if ($LASTEXITCODE -ne 0) { throw "No existe el proyecto de Code Engine '$Project' (vea la Parte B de la guia)" }
ibmcloud ce secret get --name datalake-ingest 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Falta el secreto datalake-ingest: ejecute antes .\configurar-datalake.ps1" }
ibmcloud cr region-set us-south | Out-Null
ibmcloud cr login | Out-Null
if ($LASTEXITCODE -ne 0) { throw "ibmcloud cr login fallo" }

function Existe([string]$app) { ibmcloud ce app get -n $app 2>$null | Out-Null; return $LASTEXITCODE -eq 0 }

# Orden: primero el recolector (los modulos necesitan su URL), luego los modulos, el Gateway y el frontend
$orden = @("datalake-collector", "subject-service", "student-service", "inscription-service", "auth-service", "api-gateway", "frontend")
$collectorUrl = $null
foreach ($app in $orden | Where-Object { $Apps -contains $_ }) {
    $image = "$registry/$Namespace/${app}:$Tag"
    $dir = if ($carpeta[$app]) { $carpeta[$app] } else { $app }
    Write-Host "`n==> $app  ($image)" -ForegroundColor Cyan

    docker build --platform linux/amd64 -t $image "$root\$dir"
    if ($LASTEXITCODE -ne 0) { throw "Fallo el build de $app" }
    docker push $image
    if ($LASTEXITCODE -ne 0) { throw "Fallo el push de $app" }

    if ($app -eq "datalake-collector") {
        # Privado (solo lo alcanzan las apps del proyecto) y UNA sola instancia: es el unico escritor del lago
        $args2 = @("--image", $image, "--registry-secret", "icr-secret", "--port", "8090", "--visibility", "project",
                   "--cpu", "0.5", "--memory", "1G", "--min-scale", "1", "--max-scale", "1",
                   "--env-from-secret", "collector-secrets", "--env-from-secret", "datalake-ingest",
                   "--probe-ready", "type=http", "--probe-ready", "path=/health", "--wait-timeout", "600")
        if (Existe $app) { ibmcloud ce app update -n $app @args2 } else { ibmcloud ce app create -n $app @args2 }
        if ($LASTEXITCODE -ne 0) { throw "Fallo el despliegue de $app" }
        continue
    }
    if (-not $collectorUrl) { $collectorUrl = (ibmcloud ce app get -n datalake-collector --output url).Trim() }

    $extra = @()
    if ($app -ne "frontend") {
        # Middleware del data lake: URL interna del recolector y token de ingesta (secreto)
        $extra = @("--env", "DATALAKE_COLLECTOR_URL=$collectorUrl", "--env-from-secret", "datalake-ingest")
    }
    if ($app -eq "api-gateway") { $extra += @("--env", "CACHE_TTL_SECONDS=60") }   # B3: TTL corto
    ibmcloud ce app update -n $app --image $image --registry-secret icr-secret @extra --wait-timeout 600
    if ($LASTEXITCODE -ne 0) { throw "Fallo el despliegue de $app. Revise: ibmcloud ce app get -n $app" }
}

Write-Host "`n==> Estado" -ForegroundColor Cyan
ibmcloud ce app list
$gw = ibmcloud ce app get -n api-gateway --output url
Write-Host "`nSalud del Gateway ($gw):"
curl.exe -s "$gw/api/health"
Write-Host "`n`nListo. Siguiente paso: pruebas (Parte C de GUIA_PROYECTO_FINAL.md)"
