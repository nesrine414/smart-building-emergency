
export const environment = {
  production: false,
  useMock: false,
  apiUrl: '/api',
  iamUrl: '/iam/api',
  wsUrl: '/api/ws/events',

  // Développement local (ng serve, 4200) : IAM et API locaux, servis par le proxy HTTPS de ng serve vers WildFly :8081 (voir
  // deploy/local/README.md). Le build de production remplace ce fichier par environment.prod.ts.
  oidc: {
    clientId: 'sbe-front',
    issuer: 'https://127.0.0.1:4200/iam/api/oauth2',
    discoveryUrl: '/iam/api/oauth2/.well-known/openid-configuration',
    redirectUri: 'https://127.0.0.1:4200/callback',
    scope: 'openid profile'
  }
};
