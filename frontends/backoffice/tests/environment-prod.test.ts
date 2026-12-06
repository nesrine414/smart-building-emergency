// Configuration de production réellement substituée au build (angular.json : fileReplacements).
// Lancement : npm run test:realtime
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

import { environment as prod } from '../src/environments/environment.prod.ts';
import { environment as dev } from '../src/environments/environment.ts';

test('production : URL API, IAM et WebSocket absolues', () => {
  assert.equal(prod.apiUrl, 'https://api.sbe-team.me/api');
  assert.equal(prod.iamUrl, 'https://iam.sbe-team.me/iam/api');
  assert.equal(prod.wsUrl, 'wss://api.sbe-team.me/api/ws/events');
});

test('production : drapeaux', () => {
  assert.equal(prod.production, true);
  assert.equal(prod.useMock, false);
});

test('production : client OAuth, callback, issuer et découverte cohérents', () => {
  assert.equal(prod.oidc.clientId, 'sbe-admin');
  assert.equal(prod.oidc.redirectUri, 'https://admin.sbe-team.me/callback');
  assert.equal(prod.oidc.issuer, 'https://iam.sbe-team.me/iam/api/oauth2');
  assert.equal(prod.oidc.discoveryUrl, `${prod.oidc.issuer}/.well-known/openid-configuration`);
  assert.ok(prod.oidc.issuer.startsWith(prod.iamUrl), 'issuer sous iamUrl');
  assert.ok(prod.oidc.scope.split(' ').includes('openid'));
});

test('développement : chemins relatifs pour le proxy Angular, même client OAuth, IAM et retour locaux', () => {
  assert.equal(dev.apiUrl, '/api');
  assert.equal(dev.wsUrl, '/api/ws/events');
  assert.equal(dev.oidc.clientId, prod.oidc.clientId);
  // ng serve : le retour OAuth doit revenir à l'application locale (sinon le jeton part en production)
  // et l'IAM doit être le WildFly local, dont le backend local accepte les jetons.
  assert.match(dev.oidc.redirectUri, /^https?:\/\/(127\.0\.0\.1|localhost):\d+\/callback$/);
  // IAM local en HTTPS (proxy de ng serve vers WildFly) : AuthService refuse tout endpoint IAM sans HTTPS.
  assert.match(dev.oidc.issuer, /^https:\/\/(127\.0\.0\.1|localhost):\d+\/iam\/api\/oauth2$/);
  assert.equal(dev.oidc.discoveryUrl, '/iam/api/oauth2/.well-known/openid-configuration');
  assert.notEqual(dev.oidc.redirectUri, prod.oidc.redirectUri);
  assert.ok(prod.oidc.redirectUri.startsWith('https://'));
  assert.ok(!/localhost|127\.0\.0\.1/.test(prod.oidc.redirectUri + prod.oidc.issuer), 'production sans boucle locale');
});

test('angular.json : environment.prod.ts substitué uniquement en production', () => {
  const raw = fs.readFileSync(path.resolve(import.meta.dirname, '../angular.json'), 'utf8').replace(/^﻿/, '');
  const build = (Object.values(JSON.parse(raw).projects)[0] as any).architect.build;
  assert.equal(build.defaultConfiguration, 'production');
  assert.deepEqual(build.configurations.production.fileReplacements, [
    { replace: 'src/environments/environment.ts', with: 'src/environments/environment.prod.ts' }
  ]);
  assert.equal(build.configurations.development.fileReplacements, undefined);
  assert.ok(!build.options.server && !build.options.ssr, 'build statique (aucune cible serveur)');
});
