// Production : PWA servie statiquement par WildFly/Undertow sur https://admin.sbe-team.me.
//
// Le virtual host "admin" ne sert que les fichiers statiques : /api et /iam n'y sont pas
// routés (vérifié le 2026-12-05 : https://admin.sbe-team.me/api/* renvoie index.html en 404).
// L'API, son WebSocket et l'IAM sont exposés par leurs propres hôtes Undertow :
//   https://api.sbe-team.me/api/...       (CORS autorise https://admin.sbe-team.me)
//   wss://api.sbe-team.me/api/ws/events   (handshake 101 vérifié)
//   https://iam.sbe-team.me/iam/api/...
// Remplace environment.ts via fileReplacements (angular.json, configuration "production").
export const environment = {
  production: true,
  useMock: false,

  apiUrl: 'https://api.sbe-team.me/api',
  iamUrl: 'https://iam.sbe-team.me/iam/api',
  wsUrl: 'wss://api.sbe-team.me/api/ws/events',

  oidc: {
    clientId: 'sbe-admin',
    issuer: 'https://iam.sbe-team.me/iam/api/oauth2',
    discoveryUrl: 'https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration',
    redirectUri: 'https://admin.sbe-team.me/callback',
    scope: 'openid profile'
  }
};
