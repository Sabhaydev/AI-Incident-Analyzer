import { bootstrapApplication } from '@angular/platform-browser';
import { appConfig } from './app/app.config';
import { App } from './app/app';

// Apply the saved theme before first render (kept out of index.html so the CSP can forbid inline scripts).
try {
  const theme = localStorage.getItem('ia.theme');
  if (theme === 'light' || theme === 'dark') document.documentElement.dataset['theme'] = theme;
} catch {
  // storage unavailable (private mode); default dark theme applies
}

bootstrapApplication(App, appConfig)
  .catch((err) => console.error(err));
