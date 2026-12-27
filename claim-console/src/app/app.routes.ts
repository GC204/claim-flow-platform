import { Routes } from '@angular/router';
import { ClaimDashboard } from './features/claims/claim-dashboard/claim-dashboard';

export const routes: Routes = [
  { path: '', component: ClaimDashboard },
  { path: 'claims/:id', loadComponent: () => import('./features/claims/claim-detail/claim-detail').then(m => m.ClaimDetail) },
  { path: 'operations/dead-letters', loadComponent: () => import('./features/operations/dead-letter-queue/dead-letter-queue').then(m => m.DeadLetterQueue) },
  { path: 'operations/demo-fault', loadComponent: () => import('./features/operations/demo-fault/demo-fault').then(m => m.DemoFaultPanel) },
  { path: '**', redirectTo: '' },
];
