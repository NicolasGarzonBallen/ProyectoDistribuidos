<#
  Construye las 7 imagenes (6 Java/nginx + recolector del data lake) y las publica en IBM Cloud Container Registry.
  Requisitos: Docker Desktop encendido, "ibmcloud login" hecho y plugin container-registry.
  Uso (desde la carpeta deploy\ibm):
    .\build-and-push.ps1 -Namespace lab4-grupoN [-Registry us.icr.io] [-Tag 1.0]
#>
param(
    [string]$Namespace = "lab4",
    [string]$Registry = "us.icr.io",
    [string]$Tag = "4.0"
)
$ErrorActionPreference = "Stop"
$root = Resolve-Path "$PSScriptRoot\..\.."
ibmcloud cr login
if ($LASTEXITCODE -ne 0) { throw "ibmcloud cr login fallo" }

foreach ($app in @("datalake-collector", "auth-service", "student-service", "subject-service", "inscription-service", "api-gateway", "frontend")) {
    $image = "$Registry/$Namespace/${app}:$Tag"
    $dir = if ($app -eq "datalake-collector") { "datalake" } else { $app }
    Write-Host "==> $image" -ForegroundColor Cyan
    docker build --platform linux/amd64 -t $image "$root\$dir"
    if ($LASTEXITCODE -ne 0) { throw "Fallo el build de $app" }
    docker push $image
    if ($LASTEXITCODE -ne 0) { throw "Fallo el push de $app" }
}
ibmcloud cr images --restrict $Namespace
ibmcloud cr quota
