# Démarre le WildFly LOCAL de développement (jamais la production) pour la chaîne complète :
#   simulateur -> HiveMQ local (Docker, mqtt.smartbuilding.local:8883) -> api.war / iam.war -> MongoDB local
#   -> REST / WebSocket -> Front Office (ng serve, https://127.0.0.1:4200) et Back Office (https://127.0.0.1:4201).
#
# Ports : décalage +1 (HTTP 8081, HTTPS 8444, administration 9991) : le port 8080 est souvent pris (GeoServer),
# et les proxys Angular (proxy.conf.json) visent 8081.
#
# Secrets : aucun dans ce fichier.
#   - MQTT et VAPID : .env du dépôt, lus par infra/mqtt/backend-env.ps1 (inchangé) ;
#   - clé de signature de l'IAM local : %USERPROFILE%\.sbe-local\local-dev.env (OIDC_KEYSTORE_PATH et
#     OIDC_KEYSTORE_PASSWORD, keystore PKCS12 alias sbe-oidc, voir deploy/local/README.md).
#
# Utilisation (PowerShell, racine du dépôt) :
#   powershell -ExecutionPolicy Bypass -File deploy\local\start-wildfly-local.ps1
param(
    [string]$WildflyHome = $(if ($env:WILDFLY_HOME) { $env:WILDFLY_HOME } else { 'C:\wildfly-42.0.0.Final' }),
    [string]$LocalSecrets = (Join-Path $env:USERPROFILE '.sbe-local\local-dev.env'),
    [switch]$NoDemoUsers,
    # Instance MongoDB locale (hôte:port), unique pour tout le backend : MONGODB_URI (services à pilote direct)
    # et JNOSQL_MONGODB_HOST (dépôts Jakarta NoSQL). Défaut : localhost:27017.
    [string]$MongoHost = 'localhost:27017'
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

if (-not (Test-Path (Join-Path $WildflyHome 'bin\standalone.bat'))) { throw "WildFly introuvable : $WildflyHome" }
if (Get-NetTCPConnection -State Listen -LocalPort 8081 -ErrorAction SilentlyContinue) {
    throw "Le port 8081 est déjà utilisé : un WildFly local tourne peut-être déjà."
}
if (-not (Test-Path $LocalSecrets)) { throw "Secrets locaux introuvables : $LocalSecrets (voir deploy/local/README.md)" }

# 1. MQTT (sbe-backend, TLS, CA locale) et VAPID depuis le .env du dépôt.
. (Join-Path $Root 'infra\mqtt\backend-env.ps1')

# 2. Clé de signature de l'IAM local.
foreach ($line in [System.IO.File]::ReadAllLines($LocalSecrets)) {
    if ($line -match '^\s*(OIDC_KEYSTORE_PATH|OIDC_KEYSTORE_PASSWORD)=(.*)$') {
        Set-Item -Path "env:$($Matches[1])" -Value $Matches[2].Trim()
    }
}

# 3. IAM et API locaux : émetteur et JWKS du WildFly local ; retours OAuth des deux PWA servies par ng serve.
# Émetteur HTTPS : proxy du serveur Angular du Front Office (les PWA refusent un IAM sans HTTPS) ; JWKS en direct.
$env:OIDC_ISSUER = 'https://127.0.0.1:4200/iam/api/oauth2'
$env:OIDC_JWKS_URL = 'http://localhost:8081/iam/api/oauth2/jwks'
$env:OIDC_DEV_REDIRECT_URIS = 'sbe-front=https://127.0.0.1:4200/callback,sbe-admin=https://127.0.0.1:4201/callback'
Remove-Item env:PUBLIC_DOMAIN -ErrorAction SilentlyContinue

# 4. MongoDB local. Attention : si le service Windows « MongoDB » tourne, c'est LUI qui répond sur 127.0.0.1:27017
#    (et non le conteneur smart-building-mongodb de docker-compose.yml, publié sur 0.0.0.0:27017). Le backend, l'API
#    et deploy/local/e2e-local.mjs utilisent la même adresse : les données sont cohérentes, mais elles ne sont
#    pas dans le conteneur. Le propriétaire du port est affiché ci-dessous.
$env:MONGODB_URI = "mongodb://$MongoHost"
$env:JNOSQL_MONGODB_HOST = $MongoHost
$mongoOwner = Get-NetTCPConnection -State Listen -LocalAddress 127.0.0.1 -LocalPort 27017 -ErrorAction SilentlyContinue |
    ForEach-Object { (Get-Process -Id $_.OwningProcess -ErrorAction SilentlyContinue).ProcessName } | Sort-Object -Unique
Write-Host "MongoDB sur 127.0.0.1:27017 : $($mongoOwner -join ', ') (mongod = service Windows ; wslrelay/com.docker.backend = conteneur Docker)"

# 5. Comptes de démonstration du code (admin / occupant) : base LOCALE uniquement.
$env:ENABLE_DEMO_USERS = if ($NoDemoUsers) { 'false' } else { 'true' }

Write-Host "WildFly local : $WildflyHome (HTTP 8081, HTTPS 8444, administration 9991)"
Write-Host "  OIDC_ISSUER = $env:OIDC_ISSUER ; MONGODB_URI = $env:MONGODB_URI ; comptes de démo : $env:ENABLE_DEMO_USERS"
& (Join-Path $WildflyHome 'bin\standalone.bat') '-Djboss.socket.binding.port-offset=1'
