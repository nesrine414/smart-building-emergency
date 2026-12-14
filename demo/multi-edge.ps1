# Démo Multi-Edge (feuille de route, Inès tâche 4) : les 3 Edge d'étage (pi-etage-1/2/3, un compte
# MQTT chacun) publient vers le broker du serveur, le Raspberry Pi sbe-ml-edge renvoie le score RISK.
# Le simulateur surveille iot\simulator\scenarios\inbox : copier un fichier .json ou .csv dedans
# lance aussitôt le scénario sur les 3 étages. Tableau de bord des actionneurs : http://localhost:8090
#
#   .\demo\multi-edge.ps1                 # broker en ligne (MQTT_BROKER_PUBLIC_HOST)
#   .\demo\multi-edge.ps1 -Local          # broker de ce PC
#   .\demo\multi-edge.ps1 -Demo10min      # joue aussitôt le scénario de soutenance de 10 minutes
param([switch]$Local, [switch]$Demo10min, [double]$Interval = 2)
. (Join-Path $PSScriptRoot '_commun.ps1')

if (-not (Test-Path $EnvFile)) { Stop-Demo "Fichier .env absent ($EnvFile) : copie le .env de l'équipe." }
if ($Local) {
    $mqttHost = 'localhost'; $caFile = Join-Path $Root 'infra/mqtt/certs/ca.pem'
} else {
    $mqttHost = Get-EnvValue 'MQTT_BROKER_PUBLIC_HOST'
    if ([string]::IsNullOrEmpty($mqttHost)) { Stop-Demo 'MQTT_BROKER_PUBLIC_HOST vide dans .env (ex. mqtt.sbe-team.me)' }
    $caFile = Join-Path $Root 'infra/mqtt/certs-serveur/ca.pem'
}
if (-not (Test-Path $caFile)) { Stop-Demo "certificat de la CA absent : $caFile" }
$missing = @('MQTT_PI_ETAGE_1_PASSWORD', 'MQTT_PI_ETAGE_2_PASSWORD', 'MQTT_PI_ETAGE_3_PASSWORD') | Where-Object { [string]::IsNullOrEmpty((Get-EnvValue $_)) }
if ($missing) { Write-Host "Comptes Edge sans mot de passe ($($missing -join ', ')) : ces étages passent par sbe-device." -ForegroundColor Yellow }

$inbox = Join-Path $Root 'iot/simulator/scenarios/inbox'
if ($Demo10min) {
    New-Item -ItemType Directory -Force -Path $inbox | Out-Null
    Copy-Item (Join-Path $Root 'iot/simulator/scenarios/demo-10min.json') (Join-Path $inbox 'demo-10min.json') -Force
}
$python = Find-Python
$interval = $Interval.ToString([System.Globalization.CultureInfo]::InvariantCulture)
$pyArgs = @($python | Select-Object -Skip 1) + @($Simulator, '--tls', '--host', $mqttHost, '--cafile', $caFile,
    '--edges', '--watch', $inbox, '--interval', $interval)
if ($Demo10min) { $pyArgs += '--watch-existing' }
Start-Process 'http://localhost:8090' | Out-Null
Write-Host "3 Edge vers $($mqttHost):8883 ; dossier surveillé : $inbox ; Ctrl+C pour arrêter" -ForegroundColor Cyan
& $python[0] @pyArgs
