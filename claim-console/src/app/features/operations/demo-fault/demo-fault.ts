import { Component, OnInit, signal } from '@angular/core';
import { DemoFaultService } from '../../../core/services/demo-fault.service';
import { DeadLetterSummary, DemoFaultStatus } from '../../../core/models/dead-letter.models';
import { Alert } from '../../../shared/components/alert/alert';

@Component({
  imports: [Alert],
  selector: 'app-demo-fault',
  standalone: true,
  template: `
    <section class="page-heading">
      <div>
        <p class="eyebrow">PAYMENT GUARANTEE</p>
        <h2>One-shot fault</h2>
      </div>
      <span class="step-number">DEMO</span>
    </section>

    @if (error(); as err) {
      <app-alert [message]="err" [variant]="'error'" (dismiss)="onErrorDismiss()" />
    }
    @if (notice(); as msg) {
      <app-alert [message]="msg" [variant]="'success'" (dismiss)="onNoticeDismiss()" />
    }

    @if (demoFault(); as fault) {
      <div class="fault-state">
        <span class="status-pill" [class.status-success]="fault.enabled && !fault.armed"
              [class.status-warning]="fault.armed" [class.status-muted]="!fault.enabled">
          {{ !fault.enabled ? 'DISABLED' : (fault.armed ? 'ARMED' : 'DISARMED') }}
        </span>
        <span>{{ fault.failuresTriggered }} injected failure(s)</span>
      </div>
      <p class="form-hint">The next approved payment fails once after the ledger commit, then retries safely.</p>
      <button class="button button-secondary" type="button" (click)="onArmDemoFault()"
              [disabled]="!fault.enabled || fault.armed">
        {{ fault.armed ? 'Waiting for next approval' : 'Arm next approval' }}
      </button>
      @if (!fault.enabled) {
        <p class="setup-hint">Start payment with <code>CLAIMFLOW_PAYMENT_DEMO_FAULT_ENABLED=true</code> to enable.</p>
      }
    } @else {
      <p class="form-hint">Checking payment demo-fault configuration…</p>
    }
  `,
  styles: [`
    .page-heading {
      display: flex;
      align-items: flex-end;
      justify-content: space-between;
      margin-bottom: 25px;
    }
    .eyebrow { margin: 0 0 8px; color: #8593a6; font-size: 10px; font-weight: 750; letter-spacing: 0.12em; }
    h2 { margin: 0; color: #1a2c46; font-size: 17px; font-weight: 700; letter-spacing: -0.02em; }
    .step-number { color: #8997aa; font-size: 10px; font-weight: 700; letter-spacing: 0.08em; }
    .status-pill {
      display: inline-flex; align-items: center; padding: 4px 7px; border-radius: 20px;
      font-size: 8px; font-weight: 800; letter-spacing: 0.07em; white-space: nowrap;
    }
    .status-success { color: #176b51; background: #e9f6f0; }
    .status-warning { color: #8d671d; background: #fff1ca; }
    .status-muted { color: #69798d; background: #eef1f5; }
    .fault-state {
      display: flex; align-items: center; justify-content: space-between; gap: 10px;
      margin: 2px 0 11px; color: #758398; font-size: 9px;
    }
    .form-hint { margin: 11px 0 0; color: #8995a4; font-size: 10px; line-height: 1.5; }
    .setup-hint { color: #8995a4; font-size: 10px; line-height: 1.5; }
    .setup-hint code { color: #52647a; font-size: 10px; }
    .button {
      display: inline-flex; align-items: center; justify-content: center;
      min-height: 36px; padding: 0 13px; border: 1px solid transparent; border-radius: 7px;
      font-size: 11px; font-weight: 700; transition: background 0.15s, border-color 0.15s; cursor: pointer;
    }
    .button:disabled { cursor: not-allowed; opacity: 0.55; }
    .button-secondary { color: #315a62; background: #eff8f6; border-color: #d3ebe4; }
    .button-secondary:hover:not(:disabled) { background: #e1f3ee; }
  `],
})
export class DemoFaultPanel implements OnInit {
  readonly demoFault = signal<DemoFaultStatus | null>(null);
  readonly error = signal<string | null>(null);
  readonly notice = signal<string | null>(null);

  constructor(private readonly demoFaultService: DemoFaultService) {}

  ngOnInit(): void {
    this.loadStatus();
  }

  onErrorDismiss(): void {
    this.error.set(null);
  }

  onNoticeDismiss(): void {
    this.notice.set(null);
  }

  onArmDemoFault(): void {
    this.error.set(null);
    this.demoFaultService.armDemoFault().subscribe({
      next: (status) => {
        this.demoFault.set(status);
        this.notice.set('One-shot fault armed for the next approved payment.');
      },
      error: (requestError: unknown) => this.error.set(requestError as string),
    });
  }

  private loadStatus(): void {
    this.demoFaultService.loadStatus().subscribe({
      next: (status) => this.demoFault.set(status),
      error: (requestError: unknown) => this.error.set(requestError as string),
    });
  }
}
