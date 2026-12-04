#!/usr/bin/env bash
# Hook « deploy » de certbot : convertit le certificat Let's Encrypt renouvelé en PKCS#12 pour
# Elytron/WildFly, puis redémarre WildFly afin qu'il charge la nouvelle chaîne TLS.
#
# Installé par bootstrap.sh dans /etc/letsencrypt/renewal-hooks/deploy/sbe-wildfly-keystore.sh.
# Certbot fournit RENEWED_LINEAGE lors d'un renouvellement. Pour un essai manuel, définir
# CERT_LINEAGE=/etc/letsencrypt/live/<nom-du-certificat>.
set -euo pipefail

KEYSTORE="${WILDFLY_HTTPS_KEYSTORE:-/opt/sbe/secrets/wildfly-https.p12}"
PASSWORD_FILE="${WILDFLY_HTTPS_ENV_FILE:-/opt/sbe/wildfly-https.env}"
LINEAGE="${RENEWED_LINEAGE:-${CERT_LINEAGE:-}}"

[[ -n "$LINEAGE" ]] || { echo "ERREUR : RENEWED_LINEAGE/CERT_LINEAGE absent." >&2; exit 1; }
[[ -r "$LINEAGE/fullchain.pem" && -r "$LINEAGE/privkey.pem" ]] || {
  echo "ERREUR : fullchain.pem ou privkey.pem absent dans $LINEAGE." >&2
  exit 1
}

if [[ ! -s "$PASSWORD_FILE" ]]; then
  umask 077
  printf 'WILDFLY_HTTPS_KEYSTORE_PASSWORD=%s\n' "$(openssl rand -hex 32)" >"$PASSWORD_FILE"
fi
chown root:root "$PASSWORD_FILE"
chmod 0600 "$PASSWORD_FILE"
# shellcheck disable=SC1090
source "$PASSWORD_FILE"
[[ -n "${WILDFLY_HTTPS_KEYSTORE_PASSWORD:-}" ]] || {
  echo "ERREUR : WILDFLY_HTTPS_KEYSTORE_PASSWORD absent de $PASSWORD_FILE." >&2
  exit 1
}
export WILDFLY_HTTPS_KEYSTORE_PASSWORD

install -d -m 0750 "$(dirname "$KEYSTORE")"
tmp="$(mktemp "${KEYSTORE}.tmp.XXXXXX")"
trap 'rm -f "$tmp"' EXIT
openssl pkcs12 -export \
  -in "$LINEAGE/fullchain.pem" \
  -inkey "$LINEAGE/privkey.pem" \
  -out "$tmp" \
  -name wildfly-https \
  -passout env:WILDFLY_HTTPS_KEYSTORE_PASSWORD
if getent group wildfly >/dev/null 2>&1; then
  chown root:wildfly "$tmp"
  chmod 0640 "$tmp"
else
  chmod 0600 "$tmp"
fi
mv -f "$tmp" "$KEYSTORE"
trap - EXIT

if systemctl cat wildfly.service >/dev/null 2>&1; then
  systemctl restart wildfly
  echo "Keystore WildFly renouvelé et service redémarré : ${RENEWED_DOMAINS:-$LINEAGE}"
else
  echo "Keystore PKCS#12 créé ; service WildFly pas encore installé."
fi
