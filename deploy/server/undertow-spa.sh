#!/usr/bin/env bash
# Undertow / WildFly 42.0.1.Final : audit, sauvegarde, application et retour arrière de la configuration
# des deux PWA (fallback SPA en HTTP 200, vrais 404, manifest.webmanifest en application/manifest+json,
# redirection HTTP -> HTTPS avec chaîne de requête, racines www/root et www/admin).
#
# Sur le serveur, en root, depuis le dépôt (/opt/sbe/smart-building-emergency) :
#   sudo bash deploy/server/undertow-spa.sh audit                 # lecture seule
#   sudo bash deploy/server/undertow-spa.sh backup                # sauvegarde vérifiée (aucune modification)
#   sudo bash deploy/server/undertow-spa.sh verify                # contrôles HTTP/HTTPS locaux (lecture seule)
#   sudo bash deploy/server/undertow-spa.sh apply                 # sauvegarde + migration + vérification
#   sudo bash deploy/server/undertow-spa.sh rollback <sauvegarde> # restaure la configuration sauvegardée
#
# apply et rollback demandent une confirmation (sauf --yes) : ils provoquent un « reload » de WildFly
# (quelques secondes sans réponse HTTP/HTTPS, sans redémarrage du processus ni du service systemd).
# apply refuse de s'exécuter si la version en cours n'est pas EXPECTED_VERSION, si les dossiers des PWA
# sont absents ou illisibles par l'utilisateur WildFly, ou si les *-prod.properties sont incohérents.
# Si les contrôles échouent après apply, la configuration sauvegardée est restaurée automatiquement.
#
# Aucun secret n'est affiché. Les sauvegardes (root, 0700) contiennent la configuration WildFly
# (standalone.xml) mais pas les keystores ni les fichiers d'environnement.
set -euo pipefail

WILDFLY_HOME="${WILDFLY_HOME:-/opt/wildfly}"
WILDFLY_USER="${WILDFLY_USER:-wildfly}"
EXPECTED_VERSION="${EXPECTED_VERSION:-42.0.1.Final}"
WEB_ROOT="${WEB_ROOT:-/var/opt/wildfly/www}"
BACKUP_ROOT="${BACKUP_ROOT:-/opt/sbe/backups}"
SERVICE="${SERVICE:-wildfly}"
WWW_HOST="${WWW_HOST:-www.sbe-team.me}"
ADMIN_HOST="${ADMIN_HOST:-admin.sbe-team.me}"
API_HOST="${API_HOST:-api.sbe-team.me}"
IAM_HOST="${IAM_HOST:-iam.sbe-team.me}"
# Réservé au banc de test (certificat autosigné) : CURL_INSECURE=1. Jamais en production.
CURL_INSECURE="${CURL_INSECURE:-0}"
READY_TIMEOUT="${READY_TIMEOUT:-180}"

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
CFG="$REPO_DIR/deploy/wildfly-config"

log() { printf '[%s] %s\n' "$(date -u +%H:%M:%S)" "$*"; }
die() { log "ERREUR : $*"; exit 1; }

[[ $EUID -eq 0 ]] || die "à lancer en root (sudo)"
[[ -x "$WILDFLY_HOME/bin/jboss-cli.sh" ]] || die "jboss-cli.sh introuvable dans $WILDFLY_HOME/bin"

# ---------------------------------------------------------------- jboss-cli (utilisateur WildFly, auth locale)
cli() {
  if id "$WILDFLY_USER" >/dev/null 2>&1; then
    runuser -u "$WILDFLY_USER" -- "$WILDFLY_HOME/bin/jboss-cli.sh" --connect "$@"
  else
    "$WILDFLY_HOME/bin/jboss-cli.sh" --connect "$@"
  fi
}
# Valeur scalaire d'un attribut (ou vide).
# La ligne « result » se termine par une virgule quand WildFly ajoute des response-headers
# (cas d'un serveur en état reload-required).
attr() { cli --command="$1" 2>/dev/null | sed -n 's/^ *"result" => "\{0,1\}\([^"]*\)"\{0,1\},\{0,1\}$/\1/p' | head -n1 || true; }
# Liste de noms (read-children-names) sur une ligne, séparés par des virgules.
names() { cli --command="$1" 2>/dev/null | tr -d '\n' | sed -n 's/.*"result" => \[\([^]]*\)\].*/\1/p' | tr -d '" ' || true; }

U=/subsystem=undertow
HOST_ADMIN_KEY="$(sed -n 's/^host\.key=//p' "$CFG/admin-host-prod.properties" | tr -d '\r')"
HOST_ADMIN_KEY="${HOST_ADMIN_KEY:-admin}"

wait_running() {
  local deadline=$((SECONDS + READY_TIMEOUT)) state=""
  while ((SECONDS < deadline)); do
    state="$(attr ':read-attribute(name=server-state)' || true)"
    [[ "$state" == "running" ]] && return 0
    sleep 2
  done
  log "état WildFly après ${READY_TIMEOUT} s : ${state:-injoignable}"
  return 1
}

# ---------------------------------------------------------------- audit (lecture seule)
audit() {
  echo "=== Audit Undertow / WildFly — $(date -u +%Y-%m-%dT%H:%M:%SZ) — $(hostname)"
  echo
  echo "--- Version"
  echo "WILDFLY_HOME            : $WILDFLY_HOME -> $(readlink -f "$WILDFLY_HOME")"
  echo "version.txt             : $(cat "$WILDFLY_HOME/version.txt" 2>/dev/null || echo absent)"
  echo "product-version (CLI)   : $(attr ':read-attribute(name=product-version)')"
  echo "release-version (Core)  : $(attr ':read-attribute(name=release-version)')"
  echo "server-state            : $(attr ':read-attribute(name=server-state)')"
  echo "fichier de configuration: $(attr '/core-service=server-environment:read-attribute(name=config-file)')"
  local pid; pid="$(pgrep -f 'jboss-modules.jar' | head -n1 || true)"
  if [[ -n "$pid" ]]; then
    local home_arg
    home_arg="$(tr '\0' '\n' < "/proc/$pid/cmdline" | sed -n '/^-Djboss.home.dir=/{p;q}')"
    echo "processus Java          : PID $pid, utilisateur $(ps -o user= -p "$pid"), $home_arg"
  fi
  if command -v systemctl >/dev/null 2>&1 && systemctl list-unit-files "$SERVICE.service" >/dev/null 2>&1; then
    echo "systemd $SERVICE        : $(systemctl show "$SERVICE" -p ActiveState -p SubState -p MainPID -p ExecStart --value 2>/dev/null | tr '\n' ' ' | cut -c1-200)"
    echo "systemd EnvironmentFiles: $(systemctl show "$SERVICE" -p EnvironmentFiles --value 2>/dev/null | tr '\n' ' ')"
  else
    echo "systemd                 : non disponible"
  fi
  echo
  echo "--- Ports TCP à l'écoute (processus : ss -ltnp en root)"
  ss -ltnpH 2>/dev/null | awk '{print $4, $6}' | sort -u | sed 's/^/  /' || true
  echo
  echo "--- Hôtes Undertow"
  local h
  for h in $(names "$U/server=default-server:read-children-names(child-type=host)" | tr ',' ' '); do
    echo "[$h] alias=$(names "$U/server=default-server/host=$h:read-attribute(name=alias)")"
    echo "  locations : $(names "$U/server=default-server/host=$h:read-children-names(child-type=location)")"
    echo "  filtres   : $(names "$U/server=default-server/host=$h:read-children-names(child-type=filter-ref)")"
    echo "  default-web-module : $(attr "$U/server=default-server/host=$h:read-attribute(name=default-web-module)")"
  done
  echo
  echo "--- Handlers fichiers (racines servies)"
  local f
  for f in $(names "$U/configuration=handler:read-children-names(child-type=file)" | tr ',' ' '); do
    echo "$f -> $(attr "$U/configuration=handler/file=$f:read-attribute(name=path)")"
  done
  echo
  echo "--- Filtres concernés"
  echo "error-page        : $(names "$U/configuration=filter:read-children-names(child-type=error-page)")"
  echo "expression-filter : $(names "$U/configuration=filter:read-children-names(child-type=expression-filter)")"
  echo "spa-fallback      : $(attr "$U/configuration=filter/expression-filter=spa-fallback:read-attribute(name=expression)")"
  echo "http-to-https     : $(attr "$U/configuration=filter/rewrite=http-to-https:read-attribute(name=target)")"
  echo "pwa-manifest-type : $(attr "$U/configuration=filter/response-header=pwa-manifest-type:read-attribute(name=header-value)")"
  for h in $(names "$U/server=default-server:read-children-names(child-type=host)" | tr ',' ' '); do
    echo "http-to-https [$h] : $(attr "$U/server=default-server/host=$h/filter-ref=http-to-https:read-attribute(name=predicate)")"
  done
  for f in $(names "$U/configuration=filter:read-children-names(child-type=rewrite)" | tr ',' ' '); do
    case "$f" in strip-*)
      echo "rewrite $f : cible $(cli --command="$U/configuration=filter/rewrite=$f:read-attribute(name=target)" 2>/dev/null | sed -n 's/^ *"result" => //p' | tr -d '\n')"
      ;;
    esac
  done
  for h in api-host iam-host; do
    local sp; sp="$(attr "$U/server=default-server/host=$h/filter-ref=strip-${h%-host}-prefix:read-attribute(name=predicate)")"
    [[ -n "$sp" ]] && echo "strip [$h] : $sp"
  done
  local acme; acme="$(attr "$U/configuration=handler/file=acme-challenge:read-attribute(name=path)")"
  echo "handler acme-challenge : ${acme:-absent}$([[ -n "$acme" ]] && { [[ -d "$acme" ]] && echo " (dossier présent, $(find "$acme" -maxdepth 1 -type f | wc -l) fichier(s))" || echo " (DOSSIER ABSENT)"; })"
  echo
  echo "--- Déploiements"
  cli --command="deployment-info" 2>/dev/null | sed 's/^/  /'
  echo
  echo "--- Dossiers des PWA"
  local d
  for d in "$WEB_ROOT/root" "$WEB_ROOT/admin" /var/opt/wildfly/frontoffice /var/opt/wildfly/backoffice; do
    if [[ -d "$d" ]]; then
      local title readable ts
      title="$(grep -o '<title>[^<]*' "$d/index.html" 2>/dev/null | sed 's/<title>//' || true)"
      readable="$(runuser -u "$WILDFLY_USER" -- test -r "$d/index.html" 2>/dev/null && echo oui || echo NON)"
      ts="$(grep -o '"timestamp": *[0-9]*' "$d/ngsw.json" 2>/dev/null | grep -o '[0-9]*$' || true)"
      [[ -n "$ts" ]] && ts="$(date -u -d "@$((ts / 1000))" +%Y-%m-%dT%H:%MZ)"
      echo "$d : $(stat -c '%U:%G %a' "$d"), index.html « ${title:-absent} », lisible par $WILDFLY_USER : $readable, build ${ts:-?}"
    else
      echo "$d : absent"
    fi
  done
  echo
  echo "--- Cohérence avec deploy-app.sh et les *-prod.properties"
  local www_path admin_path
  www_path="$(attr "$U/configuration=handler/file=welcome-content:read-attribute(name=path)")"
  admin_path="$(attr "$U/configuration=handler/file=${HOST_ADMIN_KEY}-content:read-attribute(name=path)")"
  echo "default-host (www)  sert : ${www_path:-?}  | attendu : $WEB_ROOT/root  | default-host-prod.properties : $(sed -n 's/^default\.path=//p' "$CFG/default-host-prod.properties" | tr -d '\r')"
  echo "${HOST_ADMIN_KEY}-host (admin) sert : ${admin_path:-?}  | attendu : $WEB_ROOT/admin | admin-host-prod.properties : $(sed -n 's/^host\.path=//p' "$CFG/admin-host-prod.properties" | tr -d '\r')"
}

# ---------------------------------------------------------------- sauvegarde vérifiée
LAST_BACKUP=""
backup() {
  local stamp dir snapshot config
  stamp="$(date -u +%Y%m%dT%H%M%SZ)"
  dir="$BACKUP_ROOT/undertow-$stamp"
  install -d -m 0700 "$BACKUP_ROOT"
  install -d -m 0700 "$dir"

  config="$(attr '/core-service=server-environment:read-attribute(name=config-file)')"
  [[ -f "$config" ]] || die "fichier de configuration introuvable : ${config:-?}"
  cp -p "$config" "$dir/standalone.xml"
  echo "$config" > "$dir/config-file.path"
  stat -c '%U:%G %a' "$config" > "$dir/config-file.owner"

  snapshot="$(attr ':take-snapshot' || true)"
  if [[ -n "$snapshot" && -f "$snapshot" ]]; then cp -p "$snapshot" "$dir/take-snapshot.xml"; fi

  cli --command="$U:read-resource(recursive=true)" > "$dir/undertow-subsystem.txt" 2>&1 || true
  cat "$WILDFLY_HOME/version.txt" > "$dir/version.txt" 2>/dev/null || true
  readlink -f "$WILDFLY_HOME" > "$dir/wildfly-home.path"
  if command -v systemctl >/dev/null 2>&1; then systemctl cat "$SERVICE" > "$dir/$SERVICE.service" 2>/dev/null || true; fi
  cp -p "$CFG"/default-host.cli "$CFG"/add-host.cli "$CFG"/migrate-spa-fallback.cli \
        "$CFG"/default-host-prod.properties "$CFG"/admin-host-prod.properties "$dir/" 2>/dev/null || true
  audit > "$dir/audit-avant.txt" 2>&1 || true

  (cd "$dir" && sha256sum -- * > SHA256SUMS && sha256sum --quiet -c SHA256SUMS) || die "vérification de la sauvegarde échouée : $dir"
  grep -q '<server ' "$dir/standalone.xml" || die "standalone.xml sauvegardé illisible : $dir"
  chmod -R go-rwx "$dir"
  LAST_BACKUP="$dir"
  log "Sauvegarde vérifiée : $dir ($(wc -l < "$dir/SHA256SUMS") fichiers, SHA-256 contrôlés)"
}

# ---------------------------------------------------------------- vérification HTTP/HTTPS locale (lecture seule)
FAILS=0
verify() {
  FAILS=0
  local k=(); [[ "$CURL_INSECURE" == "1" ]] && k=(-k)
  # get <hôte> <port> <chemin> : écrit "<code>|<content-type>|<location>|<1 si index Angular>"
  get() {
    local host="$1" port="$2" path="$3" scheme=https body headers
    [[ "$port" == "80" ]] && scheme=http
    body="$(mktemp)"; headers="$(mktemp)"
    curl -sS "${k[@]}" --max-time 10 --resolve "$host:$port:127.0.0.1" -D "$headers" -o "$body" "$scheme://$host$path" || true
    printf '%s|%s|%s|%s\n' \
      "$(sed -n '1s/^HTTP\/[0-9.]* \([0-9]*\).*/\1/p' "$headers")" \
      "$(grep -i '^content-type:' "$headers" | head -n1 | sed 's/^[^:]*: *//; s/;.*//' | tr -d '\r')" \
      "$(grep -i '^location:' "$headers" | head -n1 | sed 's/^[^:]*: *//' | tr -d '\r')" \
      "$(grep -c '<app-root' "$body" || true)"
    rm -f "$body" "$headers"
  }
  check() { # check <libellé> <condition 0/1> <détail>
    if [[ "$2" == "1" ]]; then echo "[PASS] $1 : $3"; else echo "[FAIL] $1 : $3"; FAILS=$((FAILS + 1)); fi
  }
  local h code type loc app route
  for h in "$WWW_HOST" "$ADMIN_HOST"; do
    for route in /login '/callback?code=test&state=test' /dashboard /alerts /incidents /building-map; do
      [[ "$h" == "$ADMIN_HOST" && "$route" =~ ^/(alerts|incidents|building-map)$ ]] && continue
      IFS='|' read -r code type loc app <<<"$(get "$h" 443 "$route")"
      check "route $h$route" "$([[ "$code" == 200 && "$app" -ge 1 ]] && echo 1 || echo 0)" "HTTP $code $type"
    done
    local docroot="$WEB_ROOT/root"; [[ "$h" == "$ADMIN_HOST" ]] && docroot="$WEB_ROOT/admin"
    if [[ -f "$docroot/manifest.webmanifest" ]]; then
      IFS='|' read -r code type loc app <<<"$(get "$h" 443 /manifest.webmanifest)"
      check "manifeste $h" "$([[ "$code" == 200 && "$type" == application/manifest+json ]] && echo 1 || echo 0)" "HTTP $code $type"
    else
      # Build déployé sans manifeste (ex. Back Office du 2026-12-04) : rien à servir, ce n'est pas une erreur Undertow.
      echo "[SKIP] manifeste $h : $docroot/manifest.webmanifest absent du build déployé (non testé)"
    fi
    for route in /fichier-inexistant.js /style-inexistant.css /image-inexistante.png /police-inexistante.woff2 \
                 /api/route-inexistante /iam/route-inexistante /ws/route-inexistante; do
      IFS='|' read -r code type loc app <<<"$(get "$h" 443 "$route")"
      check "vrai 404 $h$route" "$([[ "$code" == 404 && "$app" == 0 ]] && echo 1 || echo 0)" "HTTP $code, index Angular : $app"
    done
    for route in /dashboard '/callback?code=test&state=test'; do
      IFS='|' read -r code type loc app <<<"$(get "$h" 80 "$route")"
      check "HTTP→HTTPS $h$route" "$([[ "$code" =~ ^30[1278]$ && "$loc" == "https://$h$route" ]] && echo 1 || echo 0)" "HTTP $code → ${loc:-aucune}"
    done
  done
  IFS='|' read -r code type loc app <<<"$(get "$API_HOST" 443 /api/td)"
  check "API $API_HOST/api/td" "$([[ "$code" == 200 ]] && echo 1 || echo 0)" "HTTP $code $type"
  IFS='|' read -r code type loc app <<<"$(get "$API_HOST" 443 /api/route-inexistante)"
  check "API 404 $API_HOST" "$([[ "$code" == 404 && "$app" == 0 ]] && echo 1 || echo 0)" "HTTP $code"
  IFS='|' read -r code type loc app <<<"$(get "$IAM_HOST" 443 /iam/api/oauth2/.well-known/openid-configuration)"
  check "IAM découverte $IAM_HOST" "$([[ "$code" == 200 ]] && echo 1 || echo 0)" "HTTP $code $type"
  IFS='|' read -r code type loc app <<<"$(get "$IAM_HOST" 443 /iam/route-inexistante)"
  check "IAM 404 $IAM_HOST" "$([[ "$code" == 404 && "$app" == 0 ]] && echo 1 || echo 0)" "HTTP $code"
  code="$(curl -sS "${k[@]}" --http1.1 --max-time 4 --resolve "$API_HOST:443:127.0.0.1" -o /dev/null -w '%{http_code}' \
    -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' \
    -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' "https://$API_HOST/api/ws/events" 2>/dev/null || true)"
  check "WebSocket $API_HOST/api/ws/events" "$([[ "$code" == 101 ]] && echo 1 || echo 0)" "HTTP ${code:-?}"

  # HTTP -> HTTPS sur API/IAM : même chemin (préfixe /api ou /iam compris) et même requête.
  # Le retrait du préfixe doit être limité au HTTPS, sinon l'ordre des filtres décide (2026-12-06).
  local r
  for r in "$API_HOST|/api/buildings?page=1" "$IAM_HOST|/iam/api/oauth2/authorize?response_type=code&state=s1" \
           "$IAM_HOST|/iam/api/oauth2/.well-known/openid-configuration"; do
    IFS='|' read -r code type loc app <<<"$(get "${r%%|*}" 80 "${r#*|}")"
    check "HTTP→HTTPS ${r%%|*}${r#*|}" "$([[ "$code" =~ ^30[1278]$ && "$loc" == "https://${r%%|*}${r#*|}" ]] && echo 1 || echo 0)" "HTTP $code → ${loc:-aucune}"
  done

  # HSTS (préchargement) : exactement un en-tête, valeur attendue, sur les 4 hôtes et sur une erreur.
  local hsts_expected="max-age=63072000; includeSubDomains; preload" hsts_values
  for r in "$WWW_HOST|/" "$ADMIN_HOST|/" "$API_HOST|/api/route-inexistante" "$IAM_HOST|/iam/api/oauth2/.well-known/openid-configuration"; do
    hsts_values="$(curl -sS "${k[@]}" --max-time 10 --resolve "${r%%|*}:443:127.0.0.1" -o /dev/null -D - \
      "https://${r%%|*}${r#*|}" 2>/dev/null | grep -i '^strict-transport-security:' | sed 's/^[^:]*: *//' | tr -d '\r')"
    check "HSTS ${r%%|*}" "$([[ "$hsts_values" == "$hsts_expected" ]] && echo 1 || echo 0)" \
      "$(printf '%s' "$hsts_values" | grep -c . || true) en-tête(s) : ${hsts_values:-aucun}"
  done

  # Routage API/IAM : préfixe retiré par strip-*-prefix (le WAR est servi à la racine de son hôte).
  IFS='|' read -r code type loc app <<<"$(get "$API_HOST" 443 /td)"
  check "API racine $API_HOST/td (cible de /api/td)" "$([[ "$code" == 200 ]] && echo 1 || echo 0)" "HTTP $code"
  IFS='|' read -r code type loc app <<<"$(get "$WWW_HOST" 443 /api/td)"
  check "API non servie par $WWW_HOST/api/td" "$([[ "$code" == 404 && "$app" == 0 ]] && echo 1 || echo 0)" "HTTP $code, index Angular : $app"

  # OAuth2 : callback HTTPS direct, paramètres intacts (le routeur Angular lit l'URL du navigateur).
  IFS='|' read -r code type loc app <<<"$(get "$WWW_HOST" 443 '/callback?code=abc123&state=xyz789')"
  check "callback HTTPS $WWW_HOST code+state" "$([[ "$code" == 200 && "$app" -ge 1 && -z "$loc" ]] && echo 1 || echo 0)" "HTTP $code, redirection : ${loc:-aucune}"
  IFS='|' read -r code type loc app <<<"$(get "$ADMIN_HOST" 80 '/callback?code=abc123&state=xyz789')"
  check "callback HTTP $ADMIN_HOST code+state conservés" "$([[ "$loc" == "https://$ADMIN_HOST/callback?code=abc123&state=xyz789" ]] && echo 1 || echo 0)" "HTTP $code → ${loc:-aucune}"

  # ACME (Let's Encrypt webroot) : jamais redirigé en HTTP, jamais réécrit en index.html.
  local acme_dir token="" h2
  acme_dir="$(attr "$U/configuration=handler/file=acme-challenge:read-attribute(name=path)")"
  if [[ -z "$acme_dir" ]]; then
    echo "[SKIP] ACME : handler acme-challenge absent de la configuration"
  else
    for h2 in "$WWW_HOST" "$ADMIN_HOST" "$API_HOST" "$IAM_HOST"; do
      IFS='|' read -r code type loc app <<<"$(get "$h2" 80 /.well-known/acme-challenge/jeton-inexistant-0123456789)"
      check "ACME HTTP $h2 jeton absent" "$([[ "$code" == 404 && -z "$loc" && "$app" == 0 ]] && echo 1 || echo 0)" "HTTP $code, redirection : ${loc:-aucune}"
      IFS='|' read -r code type loc app <<<"$(get "$h2" 443 /.well-known/acme-challenge/jeton-inexistant-0123456789)"
      check "ACME HTTPS $h2 jeton absent" "$([[ "$code" == 404 && "$app" == 0 ]] && echo 1 || echo 0)" "HTTP $code, index Angular : $app"
    done
    IFS='|' read -r code type loc app <<<"$(get "$WWW_HOST" 443 /.well-known/inexistant)"
    check "/.well-known exclu du fallback ($WWW_HOST)" "$([[ "$code" == 404 && "$app" == 0 ]] && echo 1 || echo 0)" "HTTP $code, index Angular : $app"
    # Jeton réel éventuellement présent (lecture seule, aucun fichier créé).
    token="$(find "$acme_dir" -maxdepth 1 -type f -printf '%f\n' 2>/dev/null | sort | head -n1 || true)"
    if [[ -z "$token" ]]; then
      echo "[SKIP] ACME jeton réel : aucun fichier dans $acme_dir"
    else
      for h2 in "$WWW_HOST" "$ADMIN_HOST" "$API_HOST" "$IAM_HOST"; do
        IFS='|' read -r code type loc app <<<"$(get "$h2" 80 "/.well-known/acme-challenge/$token")"
        check "ACME HTTP $h2/$token" "$([[ "$code" == 200 && -z "$loc" && "$app" == 0 ]] && echo 1 || echo 0)" "HTTP $code, redirection : ${loc:-aucune}"
      done
    fi
  fi
  echo "Résultat : $FAILS échec(s)"
  ((FAILS == 0))
}

# ---------------------------------------------------------------- retour arrière
rollback() {
  local dir="$1" yes="$2" config
  [[ -d "$dir" && -f "$dir/standalone.xml" && -f "$dir/SHA256SUMS" ]] || die "sauvegarde invalide : $dir"
  (cd "$dir" && sha256sum --quiet -c SHA256SUMS) || die "sauvegarde altérée (SHA-256) : $dir"
  config="$(cat "$dir/config-file.path")"
  if [[ "$yes" != "1" ]]; then
    read -r -p "Restaurer $dir dans $config puis recharger WildFly ? (oui/non) " answer
    [[ "$answer" == "oui" ]] || die "annulé"
  fi
  cp -p "$config" "$dir/standalone.avant-retour-$(date -u +%Y%m%dT%H%M%SZ).xml"
  cat "$dir/standalone.xml" > "$config"   # conserve propriétaire et droits du fichier en place
  log "Configuration restaurée ; rechargement de WildFly"
  cli --command=":reload" >/dev/null 2>&1 || true
  sleep 3
  wait_running || die "WildFly n'est pas revenu à l'état running : voir les journaux ($WILDFLY_HOME/standalone/log)"
  log "Retour arrière terminé depuis $dir"
}

# ---------------------------------------------------------------- application
apply() {
  local yes="$1" version www_path admin_path p_www p_admin
  log "1/6 Contrôles préalables"
  version="$(attr ':read-attribute(name=product-version)')"
  [[ "$version" == "$EXPECTED_VERSION" ]] || die "WildFly en cours : ${version:-injoignable} (attendu $EXPECTED_VERSION). Mise à niveau à traiter séparément, rien n'a été modifié."
  local state pending=""
  state="$(attr ':read-attribute(name=server-state)')"
  case "$state" in
    running) ;;
    reload-required)
      # Modifications déjà enregistrées mais pas encore actives : le reload de la migration les activera.
      pending="ATTENTION : état reload-required, des modifications de configuration antérieures en attente seront AUSSI activées par ce reload (voir audit-avant.txt)" ;;
    *) die "état WildFly « ${state:-injoignable} » : intervention manuelle nécessaire (restart-required ou serveur arrêté), rien n'a été modifié" ;;
  esac
  p_www="$(sed -n 's/^default\.path=//p' "$CFG/default-host-prod.properties" | tr -d '\r')"
  p_admin="$(sed -n 's/^host\.path=//p' "$CFG/admin-host-prod.properties" | tr -d '\r')"
  [[ "$p_www" == "$WEB_ROOT/root" && "$p_admin" == "$WEB_ROOT/admin" ]] \
    || die "*-prod.properties incohérents ($p_www, $p_admin ; attendu $WEB_ROOT/root et $WEB_ROOT/admin)"
  local d
  for d in "$WEB_ROOT/root" "$WEB_ROOT/admin"; do
    [[ -f "$d/index.html" ]] || die "$d/index.html absent : déployer les PWA (deploy-app.sh) avant d'appliquer"
    runuser -u "$WILDFLY_USER" -- test -r "$d/index.html" || die "$d illisible par $WILDFLY_USER"
  done
  [[ -n "$(names "$U/server=default-server/host=${HOST_ADMIN_KEY}-host:read-attribute(name=alias)")" ]] \
    || die "hôte ${HOST_ADMIN_KEY}-host absent : installation initiale à faire avec add-host.cli, pas une migration"
  www_path="$(attr "$U/configuration=handler/file=welcome-content:read-attribute(name=path)")"
  admin_path="$(attr "$U/configuration=handler/file=${HOST_ADMIN_KEY}-content:read-attribute(name=path)")"
  log "   version $version, www sert $www_path, admin sert $admin_path"

  log "2/6 Sauvegarde"
  backup
  local saved="$LAST_BACKUP"

  log "3/6 Plan"
  echo "   - racine www : $www_path -> $WEB_ROOT/root"
  echo "   - racine admin : $admin_path -> $WEB_ROOT/admin"
  echo "   - filtres : error-page spa-*-router retirés ; spa-fallback et pwa-manifest-type ajoutés"
  echo "   - redirection : http-to-https -> https://%v%U%q"
  echo "   - WildFly sera rechargé (reload) : quelques secondes sans réponse HTTP/HTTPS"
  [[ -z "$pending" ]] || echo "   - $pending"
  echo "   - retour arrière : sudo bash $0 rollback $saved"
  if [[ "$yes" != "1" ]]; then
    read -r -p "Appliquer maintenant ? (oui/non) " answer
    [[ "$answer" == "oui" ]] || { log "Annulé, rien n'a été modifié (sauvegarde conservée : $saved)"; exit 0; }
  fi

  log "4/6 Application"
  if [[ "$www_path" != "$WEB_ROOT/root" ]]; then
    cli --command="$U/configuration=handler/file=welcome-content:write-attribute(name=path,value=$WEB_ROOT/root)" >/dev/null
  fi
  # La commande « reload » finale du fichier CLI attend la reconnexion avec un délai fixe (environ 6 s) :
  # en production le rechargement est plus long et le CLI échoue alors que la configuration est écrite
  # (constaté le 2026-12-06). Le fichier est donc exécuté sans cette ligne ; le rechargement est fait ici,
  # puis wait_running attend l'état running (READY_TIMEOUT), comme pour le retour arrière.
  # Fichier lisible par l'utilisateur WildFly (le CLI tourne sous son identité ; $saved est en 0700 root).
  local migration_cli
  migration_cli="$(mktemp /tmp/sbe-migration-XXXXXX.cli)"
  grep -v '^[[:space:]]*reload[[:space:]]*$' "$CFG/migrate-spa-fallback.cli" > "$migration_cli"
  chmod 644 "$migration_cli"
  cp "$migration_cli" "$saved/migration.cli"
  if ! cli --properties="$CFG/admin-host-prod.properties" --file="$migration_cli" > "$saved/migration.log" 2>&1; then
    rm -f "$migration_cli"
    log "migration en erreur (voir $saved/migration.log) : retour arrière"; rollback "$saved" 1; exit 1
  fi
  rm -f "$migration_cli"
  cli --command=":reload" >> "$saved/migration.log" 2>&1 || true
  sleep 3
  wait_running || { log "WildFly ne revient pas : retour arrière"; rollback "$saved" 1; exit 1; }

  log "5/6 Vérification"
  if ! verify | tee "$saved/verify-apres.txt"; then
    log "contrôles en échec : retour arrière automatique"
    rollback "$saved" 1
    exit 1
  fi
  audit > "$saved/audit-apres.txt" 2>&1 || true
  log "6/6 Terminé. Sauvegarde et journaux : $saved"
}

# ---------------------------------------------------------------- point d'entrée
cmd="${1:-}"; shift || true
YES=0; ARG=""
for a in "$@"; do case "$a" in --yes) YES=1 ;; *) ARG="$a" ;; esac; done
case "$cmd" in
  audit) audit ;;
  backup) backup ;;
  verify) verify ;;
  apply) apply "$YES" ;;
  rollback) [[ -n "$ARG" ]] || die "usage : rollback <dossier de sauvegarde>"; rollback "$ARG" "$YES" ;;
  *) sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac
