import { Component, input } from '@angular/core';

@Component({
  selector: 'app-status-pill',
  standalone: true,
  template: `
    <span class="status-pill" [class]="statusClass()">{{ label() }}</span>
  `,
  styles: [`
    .status-pill {
      display: inline-flex;
      align-items: center;
      padding: 4px 7px;
      border-radius: 20px;
      font-size: 8px;
      font-weight: 800;
      letter-spacing: 0.07em;
      white-space: nowrap;
    }
    .status-paid, .status-approved, .status-success { color: #176b51; background: #e9f6f0; }
    .status-denied { color: #a34149; background: #fff0ef; }
    .status-pending { color: #8d671d; background: #fff7e6; }
    .status-warning { color: #8d671d; background: #fff1ca; }
    .status-muted { color: #69798d; background: #eef1f5; }
  `],
})
export class StatusPill {
  readonly label = input.required<string>();
  readonly variant = input<'approved' | 'paid' | 'denied' | 'pending' | 'warning' | 'muted' | 'success'>('pending');

  statusClass(): string {
    const v = this.variant();
    switch (v) {
      case 'approved': case 'paid': case 'success': return 'status-paid status-approved status-success';
      case 'denied': return 'status-denied';
      case 'pending': return 'status-pending';
      case 'warning': return 'status-warning';
      case 'muted': return 'status-muted';
      default: return 'status-pending';
    }
  }
}
