
param(
    [ValidateSet("normal", "gas-leak", "fire")]
    [string]$Scenario = "normal",

    [int]$Count = 0,

    [double]$Interval = 2.0,

    [string]$BrokerHost = "mqtt.smartbuilding.local"
)

$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$Simulator = Join-Path $Root "iot\simulator\simulator.py"
$Python = Join-Path $Root ".venv\Scripts\python.exe"
$CaFile = Join-Path $Root "infra\mqtt\certs-serveur\ca.pem"
$EnvFile = Join-Path $Root ".env"
$LogDir = Join-Path $Root "logs\multi-edge"

# Charger les variables MQTT depuis .env
if (Test-Path $EnvFile) {
    Get-Content $EnvFile | ForEach-Object {
        $line = $_.Trim()

        if ($line -match '^\s*([^#][^=]+)=(.*)$') {
            $key = $Matches[1].Trim()
            $value = $Matches[2].Trim().Trim('"').Trim("'")

            [Environment]::SetEnvironmentVariable(
                $key, $value, "Process"
            )
        }
    }
}

if ($env:MQTT_BROKER_PUBLIC_HOST) {
    $BrokerHost = $env:MQTT_BROKER_PUBLIC_HOST
}

# Vérifier les prérequis
if (!(Test-Path $Simulator)) {
    throw "Simulateur introuvable : $Simulator"
}

if (!(Test-Path $Python)) {
    throw "Python venv introuvable : $Python"
}

if (!(Test-Path $CaFile)) {
    throw "Certificat CA introuvable : $CaFile"
}

New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$Edges = @(
    @{ Account = "pi-etage-1"; Room = "101"; ClientId = "sbe-edge-etage-1" },
    @{ Account = "pi-etage-2"; Room = "201"; ClientId = "sbe-edge-etage-2" },
    @{ Account = "pi-etage-3"; Room = "301"; ClientId = "sbe-edge-etage-3" }
)

$Processes = @()

foreach ($Edge in $Edges) {
    $Stdout = Join-Path $LogDir "$($Edge.Account).log"
    $Stderr = Join-Path $LogDir "$($Edge.Account).error.log"

    # Réinitialiser les logs de cette exécution
    Set-Content -Path $Stdout -Value "" -Encoding utf8
    Set-Content -Path $Stderr -Value "" -Encoding utf8

    $Arguments = @(
        "-u",
        $Simulator,
        "--host", $BrokerHost,
        "--tls",
        "--cafile", $CaFile,
        "--username", $Edge.Account,
        "--rooms", $Edge.Room,
        "--client-id", $Edge.ClientId,
        "--scenario", $Scenario,
        "--interval", "$Interval",
        "--count", "$Count"
    )

    $Process = Start-Process `
        -FilePath $Python `
        -ArgumentList $Arguments `
        -WorkingDirectory $Root `
        -RedirectStandardOutput $Stdout `
        -RedirectStandardError $Stderr `
        -PassThru

    $Processes += $Process
}

Write-Host "`nTrois processus Edge lancés."
Write-Host "Broker : $BrokerHost"
Write-Host "Scénario : $Scenario"
Write-Host "Logs : $LogDir"

$Processes | Select-Object Id, ProcessName
