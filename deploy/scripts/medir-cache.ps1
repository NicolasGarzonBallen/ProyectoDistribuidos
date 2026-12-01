<#
  Mide el efecto del cache del Gateway sobre el catalogo de Materias.
   1) N peticiones SIN cache (cabecera X-Cache-Bypass: true -> siempre va al modulo).
   2) N peticiones CON cache rotando entre 5 consultas distintas (pagina/orden/filtro):
      las 5 primeras son MISS y el resto HIT.
  Imprime una tabla (promedio, p50, p95, min, max) y el hit ratio que reporta el Gateway.

  Uso:
    .\medir-cache.ps1 -Gateway https://api-gateway.xxxx.codeengine.appdomain.cloud -Password '...' [-N 50]
#>
param(
    [string]$Gateway = "http://localhost:8080",
    [string]$User = "admin",
    [Parameter(Mandatory = $true)][string]$Password,
    [int]$N = 50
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
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

$queries = @(
    "/api/materias?pageNumber=0&pageSize=10&sortBy=name",
    "/api/materias?pageNumber=1&pageSize=10&sortBy=name",
    "/api/materias?pageNumber=0&pageSize=20&sortBy=credits&sortDirection=DESC",
    "/api/materias?name=Calculo&pageSize=10",
    "/api/materias?semester=5&pageSize=10"
)

function Measure-Requests([string]$label, [hashtable]$extraHeaders) {
    $times = New-Object System.Collections.Generic.List[double]
    $statuses = @{}
    for ($i = 0; $i -lt $N; $i++) {
        $q = $queries[$i % $queries.Count]
        $h = $auth.Clone()
        foreach ($k in $extraHeaders.Keys) { $h[$k] = $extraHeaders[$k] }
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $r = Invoke-WebRequest -UseBasicParsing -Uri "$Gateway$q" -Headers $h
        $sw.Stop()
        $times.Add($sw.Elapsed.TotalMilliseconds)
        $c = $r.Headers["X-Cache"]
        $statuses[$c] = 1 + [int]$statuses[$c]
    }
    $sorted = $times | Sort-Object
    [pscustomobject]@{
        Escenario  = $label
        Peticiones = $N
        PromedioMs = [math]::Round(($times | Measure-Object -Average).Average, 1)
        P50Ms      = [math]::Round($sorted[[int]($N * 0.50)], 1)
        P95Ms      = [math]::Round($sorted[[math]::Min($N - 1, [int]($N * 0.95))], 1)
        MinMs      = [math]::Round($sorted[0], 1)
        MaxMs      = [math]::Round($sorted[-1], 1)
        XCache     = ($statuses.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join " "
    }
}

# Calentar (evita medir el arranque en frio de Code Engine)
Invoke-WebRequest -UseBasicParsing -Uri "$Gateway$($queries[0])" -Headers (@{ "X-Cache-Bypass" = "true" } + $auth) | Out-Null

# Contadores en cero y version nueva del cache (una escritura no es necesaria: el bypass no ensucia)
Invoke-RestMethod -Method Post -Uri "$Gateway/api/cache/stats/reset" -Headers $auth | Out-Null

$sin = Measure-Requests "Sin cache (X-Cache-Bypass)" @{ "X-Cache-Bypass" = "true" }
$con = Measure-Requests "Con cache (Redis)" @{}
$stats = Invoke-RestMethod -Uri "$Gateway/api/cache/stats" -Headers $auth

@($sin, $con) | Format-Table -AutoSize
Write-Host ("Hit ratio reportado por el Gateway: {0}%  (hits={1}, misses={2}, redis={3}, TTL={4}s)" -f `
    $stats.hitRatio, $stats.hits, $stats.misses, $stats.redis, $stats.ttlSeconds)
Write-Host ("Mejora del promedio: {0}%" -f [math]::Round((1 - $con.PromedioMs / $sin.PromedioMs) * 100, 1))
Write-Host "Nota: si el cache ya tenia estas 5 consultas (TTL vigente), habra menos de 5 MISS."
