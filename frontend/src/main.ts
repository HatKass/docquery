import { bootstrapApplication } from '@angular/platform-browser';
import { appConfig } from './app/app.config';
import { App } from './app/app';
import { AUTH_CONFIG, loadAuthConfig } from './app/auth/auth.config';

// Runtime configuration (Keycloak URL, client id) first: deployments serve it as /config.json.
loadAuthConfig()
  .then((auth) =>
    bootstrapApplication(App, {
      ...appConfig,
      providers: [...appConfig.providers, { provide: AUTH_CONFIG, useValue: auth }],
    }),
  )
  .catch((err) => console.error(err));
