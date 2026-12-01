<#
  Crea desde cero las 7 apps en Code Engine (solo si el proyecto se borro o esta vacio).
  Antes deben existir: el proyecto, el secreto de registro "icr-secret", los 5 secretos
  (auth-secrets, students-secrets, subjects-secrets, inscriptions-secrets, gateway-secrets) y los del data lake
  (collector-secrets y datalake-ingest, que crea configurar-datalake.ps1)
  y las imagenes en el registro (build-and-push.ps1). Ver Parte B de GUIA_PROYECTO_FINAL.md.

  Uso (desde deploy\ibm):  .\crear-apps.ps1 -Namespace lab4 -Tag 4.0
#>
param(
    [string]$Namespace = "lab4",
    [string]$Project = "lab4-grupoN",
    [string]$Tag = "4.0"
)
$ErrorActionPreference = "Stop"
$reg = "us.icr.io/$Namespace"
ibmcloud target -r us-south -g Default | Out-Null
ibmcloud ce project select --name $Project | Out-Null
if ($LASTEXITCODE -ne 0) { throw "No existe el proyecto '$Project'" }

function Crear([string]$titulo, [string[]]$argumentos) {
    Write-Host "`n==> $titulo" -ForegroundColor Cyan
    & ibmcloud @argumentos
    if ($LASTEXITCODE -ne 0) { throw "Fallo: $titulo" }
}
function Interna([string]$app) { (ibmcloud ce app get -n $app --output url).Trim() }

$java = @("--cpu", "0.5", "--memory", "1G", "--min-scale", "0", "--max-scale", "1", "--registry-secret", "icr-secret",
          "--probe-ready", "type=http", "--probe-ready", "path=/actuator/health/readiness", "--wait-timeout", "600")

# Recolector del data lake: privado y una sola instancia (unico escritor del lago)
Crear "datalake-collector" @("ce", "app", "create", "-n", "datalake-collector", "--image", "$reg/datalake-collector:$Tag", "--port", "8090",
    "--visibility", "project", "--cpu", "0.5", "--memory", "1G", "--min-scale", "1", "--max-scale", "1", "--registry-secret", "icr-secret",
    "--env-from-secret", "collector-secrets", "--env-from-secret", "datalake-ingest",
    "--probe-ready", "type=http", "--probe-ready", "path=/health", "--wait-timeout", "600")
$dl = @("--env", "DATALAKE_COLLECTOR_URL=$(Interna 'datalake-collector')", "--env-from-secret", "datalake-ingest")

# Modulos privados (visibility project): sin URL publica, solo el Gateway los alcanza
Crear "auth-service" (@("ce", "app", "create", "-n", "auth-service", "--image", "$reg/auth-service:$Tag", "--port", "8084",
    "--visibility", "project", "--env-from-secret", "auth-secrets") + $dl + $java)
Crear "student-service" (@("ce", "app", "create", "-n", "student-service", "--image", "$reg/student-service:$Tag", "--port", "8081",
    "--visibility", "project", "--env-from-secret", "students-secrets") + $dl + $java)
Crear "subject-service" (@("ce", "app", "create", "-n", "subject-service", "--image", "$reg/subject-service:$Tag", "--port", "8082",
    "--visibility", "project", "--env-from-secret", "subjects-secrets", "--env", "SEED_SYSTEMS_PROGRAM_ID=8") + $dl + $java)
Crear "inscription-service" (@("ce", "app", "create", "-n", "inscription-service", "--image", "$reg/inscription-service:$Tag",
    "--port", "8083", "--visibility", "project", "--env-from-secret", "inscriptions-secrets",
    "--env", "STUDENT_SERVICE_URL=$(Interna 'student-service')", "--env", "SUBJECT_SERVICE_URL=$(Interna 'subject-service')") + $dl + $java)

# Gateway publico (HTTPS). CORS se ajusta cuando exista el frontend.
Crear "api-gateway" (@("ce", "app", "create", "-n", "api-gateway", "--image", "$reg/api-gateway:$Tag", "--port", "8080",
    "--visibility", "public", "--env-from-secret", "gateway-secrets",
    "--env", "AUTH_SERVICE_URL=$(Interna 'auth-service')", "--env", "STUDENT_SERVICE_URL=$(Interna 'student-service')",
    "--env", "SUBJECT_SERVICE_URL=$(Interna 'subject-service')", "--env", "INSCRIPTION_SERVICE_URL=$(Interna 'inscription-service')",
    "--env", "CACHE_TTL_SECONDS=60", "--env", "PUBLIC_DOCS=false", "--env", "CORS_ALLOWED_ORIGINS=https://pendiente.example") + $dl + $java)
$gw = (ibmcloud ce app get -n api-gateway --output url).Trim()

# Frontend publico
Crear "frontend" @("ce", "app", "create", "-n", "frontend", "--image", "$reg/frontend:$Tag", "--port", "8080",
    "--cpu", "0.125", "--memory", "0.25G", "--min-scale", "0", "--max-scale", "1", "--visibility", "public",
    "--registry-secret", "icr-secret", "--env", "API_BASE_URL=$gw",
    "--probe-ready", "type=http", "--probe-ready", "path=/health", "--wait-timeout", "300")
$fe = (ibmcloud ce app get -n frontend --output url).Trim()
Crear "CORS del Gateway" @("ce", "app", "update", "-n", "api-gateway", "--env", "CORS_ALLOWED_ORIGINS=$fe", "--wait-timeout", "600")

ibmcloud ce app list
Write-Host "`nFrontend: $fe/#/login`nGateway:  $gw"
