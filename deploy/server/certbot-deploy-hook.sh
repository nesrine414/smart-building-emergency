
#!/usr/bin/env bash
# Certbot deploy hook : renouvellement TLS de WildFly.
# Let's Encrypt PEM -> PKCS12 -> redémarrage WildFly.
# Architecture : WildFly direct HTTP/HTTPS, sans Nginx.

set -Eeuo pipefail

DOMAIN="sbe-team.me"
CERT_DIR="/etc/letsencrypt/live/${DOMAIN}"
KEYSTORE_DIR="/opt/sbe/secrets"
KEYSTORE="${KEYSTORE_DIR}/wildfly-https.p12"
ENV_FILE="/opt/sbe/wildfly-https.env"
SERVICE="wildfly"

log() {
    printf '[wildfly-certbot] %s\n' "$*"
}

die() {
    log "ERREUR : $*"
    exit 1
}

# Ne traiter que le certificat attendu.
if [[ -n "${RENEWED_LINEAGE:-}" && "$RENEWED_LINEAGE" != "$CERT_DIR" ]]; then
    log "Certificat ignoré : ${RENEWED_LINEAGE}"
    exit 0
fi

[[ -f "$CERT_DIR/fullchain.pem" ]] || die "fullchain.pem absent"
[[ -f "$CERT_DIR/privkey.pem" ]] || die "privkey.pem absent"
[[ -f "$ENV_FILE" ]] || die "$ENV_FILE absent"

set -a
source "$ENV_FILE"
set +a

: "${WILDFLY_HTTPS_KEYSTORE_PASSWORD:?Mot de passe PKCS12 absent}"

command -v openssl >/dev/null 2>&1 || die "OpenSSL absent"
command -v keytool >/dev/null 2>&1 || die "keytool absent"

install -d -o root -g wildfly -m 0750 "$KEYSTORE_DIR"

tmp="$(mktemp "${KEYSTORE_DIR}/wildfly-https.XXXXXX.p12")"
trap 'rm -f "$tmp"' EXIT

log "Vérification du certificat"
openssl x509 -in "$CERT_DIR/fullchain.pem" -noout -checkend 0 ||
    die "Certificat invalide ou expiré"

openssl x509 -in "$CERT_DIR/fullchain.pem" \
    -noout -checkhost "$DOMAIN" ||
    die "Le certificat ne correspond pas à $DOMAIN"

log "Génération du nouveau PKCS12"
openssl pkcs12 -export \
    -in "$CERT_DIR/fullchain.pem" \
    -inkey "$CERT_DIR/privkey.pem" \
    -out "$tmp" \
    -name wildfly \
    -passout env:WILDFLY_HTTPS_KEYSTORE_PASSWORD

log "Validation du PKCS12"
keytool -list \
    -keystore "$tmp" \
    -storetype PKCS12 \
    -storepass "$WILDFLY_HTTPS_KEYSTORE_PASSWORD" \
    >/dev/null ||
    die "PKCS12 invalide"

chmod 0640 "$tmp"
chown root:wildfly "$tmp"

log "Installation atomique du keystore"
mv -f "$tmp" "$KEYSTORE"

log "Redémarrage de WildFly"
systemctl restart "$SERVICE"

if ! systemctl is-active --quiet "$SERVICE"; then
    die "WildFly n'est pas actif après redémarrage"
fi

log "Certificat renouvelé et keystore installé avec succès."
