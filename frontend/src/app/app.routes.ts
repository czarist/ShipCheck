import type { Routes } from '@angular/router';
import { ShellPage } from './shell/shell-page';

export const routes: Routes = [
  { path: '', pathMatch: 'full', component: ShellPage },
  { path: '**', redirectTo: '' },
];
