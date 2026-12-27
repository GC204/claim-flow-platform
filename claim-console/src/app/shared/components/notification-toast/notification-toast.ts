import { Component, input, output } from '@angular/core';
import { Notification } from '../../../core/services/notification.service';

@Component({
  selector: 'app-notification-toast',
  standalone: true,
  template: `
    <div class="toast" [class.toast-error]="notification().type === 'error'" [class.toast-success]="notification().type === 'success'">
      <span>{{ notification().message }}</span>
      <button type="button" aria-label="Dismiss" (click)="onDismiss()">×</button>
    </div>
  `,
  styles: [`
    .toast {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 16px;
      padding: 12px 16px;
      border-radius: 9px;
      font-size: 13px;
      margin-bottom: 8px;
      animation: slideIn 0.2s ease-out;
    }
    .toast-error { color: #963c46; background: #fff0f0; border: 1px solid #f2d2d3; }
    .toast-success { color: #17684f; background: #edf8f3; border: 1px solid #caeadd; }
    .toast button { padding: 2px 0; color: inherit; background: none; border: 0; font-size: 16px; font-weight: 700; cursor: pointer; line-height: 1; }
    @keyframes slideIn { from { transform: translateX(100%); opacity: 0; } to { transform: translateX(0); opacity: 1; } }
  `],
})
export class NotificationToast {
  readonly notification = input.required<Notification>();
  readonly dismiss = output<void>();

  onDismiss(): void {
    this.dismiss.emit();
  }
}
