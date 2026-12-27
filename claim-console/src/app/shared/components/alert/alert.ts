import { Component, input, output } from '@angular/core';

@Component({
  selector: 'app-alert',
  standalone: true,
  template: `
    <div class="alert" [class.alert-error]="variant() === 'error'" [class.alert-success]="variant() === 'success'" role="alert">
      <span>{{ message() }}</span>
      <button type="button" aria-label="Dismiss" (click)="onDismiss()">{{ dismissLabel() }}</button>
    </div>
  `,
  styles: [`
    .alert {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 16px;
      margin: 0 0 18px;
      padding: 12px 16px;
      border: 1px solid;
      border-radius: 9px;
      font-size: 13px;
    }
    .alert button { padding: 2px 0; color: inherit; background: none; border: 0; font-size: 12px; font-weight: 700; cursor: pointer; }
    .alert-error { color: #963c46; background: #fff0f0; border-color: #f2d2d3; }
    .alert-success { color: #17684f; background: #edf8f3; border-color: #caeadd; }
  `],
})
export class Alert {
  readonly message = input.required<string>();
  readonly variant = input<'error' | 'success'>('error');
  readonly dismissLabel = input<string>('Dismiss');
  readonly dismiss = output<void>();

  onDismiss(): void {
    this.dismiss.emit();
  }
}
