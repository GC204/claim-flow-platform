import { Component, input, output, signal, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ClaimDraft } from '../../../core/models/claim.models';

@Component({
  imports: [FormsModule],
  selector: 'app-claim-submit',
  standalone: true,
  template: `
    <div class="panel-heading">
      <div>
        <p class="eyebrow">INTAKE</p>
        <h2>Submit a claim</h2>
      </div>
      <span class="step-number">01</span>
    </div>

    <form #claimFormElement="ngForm" (ngSubmit)="onSubmit()">
      <label for="policyNumber">Policy number</label>
      <input id="policyNumber" name="policyNumber"
             [ngModel]="localDraft().policyNumber"
             (ngModelChange)="onDraftChange('policyNumber', $event)" required>

      <label for="claimantName">Claimant name</label>
      <input id="claimantName" name="claimantName"
             [ngModel]="localDraft().claimantName"
             (ngModelChange)="onDraftChange('claimantName', $event)" required>

      <div class="form-row">
        <div>
          <label for="incidentDate">Incident date</label>
          <input id="incidentDate" name="incidentDate" type="date"
                 [ngModel]="localDraft().incidentDate"
                 (ngModelChange)="onDraftChange('incidentDate', $event)" required>
        </div>
        <div>
          <label for="claimedAmountCents">Amount (USD cents)</label>
          <input id="claimedAmountCents" name="claimedAmountCents" type="number" min="1" step="1"
                 [ngModel]="localDraft().claimedAmountCents"
                 (ngModelChange)="onDraftChange('claimedAmountCents', $event)" required>
        </div>
      </div>

      <label for="description">Description</label>
      <textarea id="description" name="description" rows="3"
                [ngModel]="localDraft().description"
                (ngModelChange)="onDraftChange('description', $event)" required></textarea>

      <div class="idempotency">
        <div>
          <label for="idempotencyKey">Idempotency key</label>
          <code id="idempotencyKey">{{ idempotencyKey() }}</code>
        </div>
        <button class="button button-quiet button-small" type="button" (click)="onNewKey()">
          New key
        </button>
      </div>

      <div class="submit-actions">
        <button class="button button-primary" type="submit" [disabled]="isSubmitting() || !claimFormElement.valid">
          {{ isSubmitting() ? 'Submitting…' : 'Submit claim' }}
        </button>
        <button class="button button-secondary" type="button" (click)="onSubmit()" [disabled]="isSubmitting() || !claimFormElement.valid">
          Submit again with this key
        </button>
      </div>
      <p class="form-hint">Reuse the key to safely return the original claim instead of creating another.</p>
    </form>
  `,
  styles: [`
    .panel-heading {
      display: flex;
      align-items: flex-start;
      justify-content: space-between;
      gap: 16px;
      margin-bottom: 21px;
    }
    .eyebrow { margin: 0 0 8px; color: #8593a6; font-size: 10px; font-weight: 750; letter-spacing: 0.12em; }
    h2 { margin: 0; color: #1a2c46; font-size: 17px; font-weight: 700; letter-spacing: -0.02em; }
    .step-number { color: #8997aa; font-size: 10px; font-weight: 700; letter-spacing: 0.08em; }
    .submit-panel form { display: flex; flex-direction: column; }
    label { margin: 0 0 6px; color: #4a5a70; font-size: 11px; font-weight: 700; }
    input, textarea {
      width: 100%; margin: 0 0 14px; padding: 10px 11px; color: #17243b;
      background: #fbfcfe; border: 1px solid #dfe6ee; border-radius: 7px; outline: none;
      font-size: 12px; transition: border-color 0.15s, box-shadow 0.15s;
    }
    input:focus, textarea:focus { border-color: #6ba9a5; box-shadow: 0 0 0 3px rgb(24 138 130 / 10%); }
    textarea { min-height: 74px; resize: vertical; }
    .form-row { display: grid; grid-template-columns: 1fr 1fr; gap: 11px; }
    .form-row > div { min-width: 0; }
    .idempotency {
      display: flex; align-items: flex-end; justify-content: space-between; gap: 8px; margin: 0 0 17px;
    }
    .idempotency > div { display: flex; min-width: 0; flex-direction: column; gap: 4px; }
    .idempotency label { margin-bottom: 0; }
    .idempotency code {
      overflow: hidden; color: #687b91; font-size: 10px; text-overflow: ellipsis;
    }
    .button {
      display: inline-flex; align-items: center; justify-content: center;
      min-height: 36px; padding: 0 13px; border: 1px solid transparent; border-radius: 7px;
      font-size: 11px; font-weight: 700; transition: background 0.15s, border-color 0.15s; cursor: pointer;
    }
    .button:disabled { cursor: not-allowed; opacity: 0.55; }
    .button-primary { color: #fff; background: #18395d; }
    .button-primary:hover:not(:disabled) { background: #244e78; }
    .button-secondary { color: #315a62; background: #eff8f6; border-color: #d3ebe4; }
    .button-secondary:hover:not(:disabled) { background: #e1f3ee; }
    .button-quiet { min-height: 32px; color: #435873; background: #fff; border-color: #dfe6ee; }
    .button-quiet:hover:not(:disabled) { background: #f5f8fb; }
    .button-small { min-height: 27px; padding: 0 9px; font-size: 10px; }
    .submit-actions { display: flex; flex-wrap: wrap; gap: 8px; }
    .form-hint { margin: 11px 0 0; color: #8995a4; font-size: 10px; line-height: 1.5; }
  `],
})
export class ClaimSubmit implements OnInit {
  readonly draft = input.required<ClaimDraft>();
  readonly localDraft = signal<ClaimDraft>({
    policyNumber: 'POL-100',
    claimantName: 'Synthetic Claimant',
    incidentDate: '2026-12-20',
    claimedAmountCents: 5000,
    description: 'Synthetic collision',
  });
  readonly idempotencyKey = input<string>('');
  readonly isSubmitting = input<boolean>(false);
  readonly submit = output<{ draft: ClaimDraft; idempotencyKey: string }>();
  readonly newKey = output<void>();

  ngOnInit(): void {
    this.localDraft.set(this.draft());
  }

  onDraftChange(field: keyof ClaimDraft, value: string | number): void {
    this.localDraft.set({ ...this.localDraft(), [field]: value });
  }

  onSubmit(): void {
    this.submit.emit({ draft: this.localDraft(), idempotencyKey: this.idempotencyKey() });
  }

  onNewKey(): void {
    this.newKey.emit();
  }
}
