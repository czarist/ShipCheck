import {
  type ApplicationConfig,
  inject,
  provideAppInitializer,
  provideBrowserGlobalErrorListeners,
} from '@angular/core';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { routes } from './app.routes';
import { I18nService } from './i18n/i18n.service';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    // Route parameters (:projectId, :runId) arrive as component inputs.
    provideRouter(routes, withComponentInputBinding()),
    // The first render waits for locales/index.json, `en` and the hinted language (docs/i18n.md).
    provideAppInitializer(() => inject(I18nService).init()),
  ],
};
