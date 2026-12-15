import type { Routes } from '@angular/router';

/**
 * Path-based routes: the desktop shell serves `index.html` for a path without an extension
 * (docs/desktop.md 5.2), so a reload on any of them works. Each screen is its own chunk.
 */
export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'projects' },
  {
    path: 'projects',
    loadComponent: () => import('./projects/projects-page').then((m) => m.ProjectsPage),
  },
  {
    path: 'projects/:projectId',
    loadComponent: () => import('./projects/project-page').then((m) => m.ProjectPage),
  },
  {
    path: 'runs/:runId',
    loadComponent: () => import('./runs/run-page').then((m) => m.RunPage),
  },
  {
    path: 'settings',
    loadComponent: () => import('./settings/settings-page').then((m) => m.SettingsPage),
  },
  { path: '**', redirectTo: 'projects' },
];
