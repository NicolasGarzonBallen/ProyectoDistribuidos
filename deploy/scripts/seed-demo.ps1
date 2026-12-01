<#
  Crea datos de demostracion A TRAVES DEL GATEWAY (funciona igual en local y en IBM Cloud):
  3 docentes, 3 cursos y 3 inscripciones con notas para el estudiante de prueba.
  (Programas, 1000 estudiantes y 50 materias los crean los propios modulos al arrancar.)

  Uso:
    .\seed-demo.ps1 -Gateway http://localhost:8080 -Password 'Admin2026!'
    .\seed-demo.ps1 -Gateway https://api-gateway.xxxx.us-south.codeengine.appdomain.cloud -Password '...'
#>
param(
    [string]$Gateway = "http://localhost:8080",
    [string]$User = "admin",
    [Parameter(Mandatory = $true)][string]$Password,
    [long]$StudentId = 1
)
$ErrorActionPreference = "Stop"
$Gateway = $Gateway.TrimEnd("/")
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12   # HTTPS de IBM Cloud en PowerShell 5.1

# Espera a que el Gateway y auth-service terminen de arrancar (Java tarda 1-2 min; en la nube, arranque en frio)
$login = $null
for ($intento = 1; $intento -le 36 -and -not $login; $intento++) {
    try {
        $login = Invoke-RestMethod -Method Post -Uri "$Gateway/api/auth/login" -ContentType "application/json" `
            -Body (@{ username = $User; password = $Password } | ConvertTo-Json)
    } catch {
        if ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 401) { throw "Usuario o contrasena incorrectos" }
        Write-Host "El Gateway aun no responde (intento $intento/36): $($_.Exception.Message) -- reintentando en 5 s..."
        Start-Sleep -Seconds 5
    }
}
if (-not $login) { throw "El Gateway no respondio en 3 minutos: revise 'docker compose ps' y 'docker compose logs api-gateway'" }
$headers = @{ Authorization = "Bearer $($login.accessToken)" }
Write-Host "Sesion iniciada como $($login.username) ($($login.role))"


function Get-Json($path) {
    Invoke-RestMethod -Uri "$Gateway$path" -Headers $headers
}
function Post-Json($path, $body) {
    Invoke-RestMethod -Method Post -Uri "$Gateway$path" -Headers $headers -ContentType "application/json; charset=utf-8" `
        -Body ([System.Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json)))
}

# Ejecuta un paso; si falla (modulo despertando en Code Engine, timeout, 503) espera y lo repite.
# Cada paso primero BUSCA lo que ya existe, asi que repetirlo no duplica datos.
function Paso([string]$nombre, [scriptblock]$accion) {
    for ($k = 1; $k -le 6; $k++) {
        try { return & $accion }
        catch {
            if ($k -eq 6) { throw "No se pudo completar '$nombre': $($_.Exception.Message)" }
            Write-Host "  '$nombre' fallo ($($_.Exception.Message)). Reintento $k/5 en 15 s..."
            Start-Sleep -Seconds 15
        }
    }
}

# Despertar los modulos (con escala a cero cada uno tarda 30-60 s en arrancar)
Write-Host "Despertando modulos..."
Paso "student-service"     { Get-Json "/api/estudiantes/$StudentId" | Out-Null }
Paso "subject-service"     { Get-Json "/api/materias?pageSize=5" | Out-Null }
Paso "inscription-service" { Get-Json "/api/inscripciones?studentId=$StudentId&pageSize=5" | Out-Null }

$plan = @(
    @{ materia = "Sistemas Distribuidos"; docente = "Prof. Andres Vargas"; horario = "Lunes-Miercoles 8:00-10:00"; notas = @(4.2, 4.5) },
    @{ materia = "Bases de Datos I";      docente = "Prof. Diana Rojas";   horario = "Martes-Jueves 10:00-12:00"; notas = @(3.8) },
    @{ materia = "Redes de Datos";        docente = "Prof. Camilo Perez";  horario = "Viernes 14:00-18:00";       notas = @(4.0) }
)

$i = 0
foreach ($p in $plan) {
    $i++
    $docent = Paso "docente $($p.docente)" {
        $d = (Get-Json "/api/materias/docents?pageSize=20").content | Where-Object { $_.name -eq $p.docente } | Select-Object -First 1
        if (-not $d) {
            $d = Post-Json "/api/materias/docents" @{
                name = $p.docente; certifications = "Magister"; typeContract = "PLANTA"; salary = 5000000
                academy = "UPTC"; email = "docente$i@uptc.edu.co" }
        }
        $d
    }
    $subjectId = Paso "materia $($p.materia)" {
        (Get-Json "/api/materias?name=$([uri]::EscapeDataString($p.materia))&pageSize=5").content[0].id
    }
    $courseName = "$($p.materia) - G1"
    $course = Paso "curso $courseName" {
        $c = (Get-Json "/api/materias/courses?subjectId=$subjectId&pageSize=20").content | Where-Object { $_.name -eq $courseName } | Select-Object -First 1
        if (-not $c) {
            $c = Post-Json "/api/materias/courses" @{
                name = $courseName; period = "2026-2"; schedule = $p.horario; capacity = 30
                subjectId = $subjectId; docentId = $docent.id }
        }
        $c
    }
    $inscription = Paso "inscripcion en $courseName" {
        $ins = (Get-Json "/api/inscripciones?studentId=$StudentId&cursoId=$($course.id)&pageSize=5").content | Select-Object -First 1
        if (-not $ins) {
            $ins = Post-Json "/api/inscripciones" @{ studentId = $StudentId; cursoId = $course.id; period = "2026-2" }
        }
        $ins
    }
    Paso "notas de $courseName" {
        $existentes = @(Get-Json "/api/inscripciones/$($inscription.id)/grades")
        $n = 0
        foreach ($v in $p.notas) {
            $n++
            if (-not ($existentes | Where-Object { $_.type -eq "Parcial $n" })) {
                Post-Json "/api/inscripciones/$($inscription.id)/grades" @{ type = "Parcial $n"; value = $v } | Out-Null
            }
        }
    }
    Write-Host "OK: $($p.materia) -> curso $($course.id), inscripcion $($inscription.id)"
}
Write-Host "Listo. Pruebe GET $Gateway/api/estudiantes/$StudentId/detalle"
