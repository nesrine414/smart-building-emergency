#!/usr/bin/env bash
# Libère temporairement le port 80 pour le challenge HTTP-01 Certbot standalone.
set -euo pipefail
STATE=/run/sbe-certbot-wildfly.was-active
if systemctl is-active --quiet wildfly; then
  install -d -m 0755 "$(dirname "$STATE")"
  touch "$STATE"
  systemctl stop wildfly
fi
