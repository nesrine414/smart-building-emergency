
export const environment = {
  production: false,
  useMock: false,

  // API et IAM accessibles via le proxy Angular.
  apiUrl: '/api',
  iamUrl: '/iam/api',
  wsUrl: '/api/ws/events',

  // Configuration OpenID Connect du Back Office.
  // Développement local (ng serve, 4201) : IAM et API locaux, servis par le proxy HTTPS de ng serve vers WildFly :8081 (voir
  // deploy/local/README.md). Le build de production remplace ce fichier par environment.prod.ts.
  oidc: {
    clientId: 'sbe-admin',

    issuer: 'https://127.0.0.1:4200/iam/api/oauth2',

    discoveryUrl: '/iam/api/oauth2/.well-known/openid-configuration',

    redirectUri: 'https://127.0.0.1:4201/callback',

    scope: 'openid profile'
  }
};
