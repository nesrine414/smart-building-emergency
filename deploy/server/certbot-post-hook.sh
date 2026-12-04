#!/usr/bin/env bash
# Redémarre WildFly après le challenge HTTP-01 si le service tournait avant Certbot.
set -euo pipefail
STATE=/run/sbe-certbot-wildfly.was-active
if [[ -e "$STATE" ]]; then
  rm -f "$STATE"
  systemctl start wildfly
fi
