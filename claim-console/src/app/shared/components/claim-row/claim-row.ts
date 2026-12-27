import { Component, input, output } from '@angular/core';
import { CurrencyPipe } from '@angular/common';
import { ClaimListItem } from '../../../core/models/claim.models';
import { StatusPill } from '../status-pill/status-pill';

@Component({
  imports: [CurrencyPipe, StatusPill],
  selector: 'app-claim-row',
  standalone: true,
  template: `
    <button class="claim-row" type="button" [class.selected]="selected()" (click)="onClick()">
      <span class="claim-avatar">{{ claim().policyNumber.slice(-2) }}</span>
      <span class="claim-primary">
        <strong>{{ claim().claimantName }}</strong>
        <small>{{ claim().policyNumber }} <span>·</span> {{ claim().claimId.slice(0, 8) }}</small>
      </span>
      <span class="claim-state">
        <app-status-pill [label]="claim().decisionOutcome || 'RECEIVED'" [variant]="statusVariant()"></app-status-pill>
        <small>{{ claim().claimedAmountCents / 100 | currency:'USD' }}</small>
      </span>
    </button>
  `,
  styles: [`
    .claim-row {
      display: flex;
      width: 100%;
      align-items: center;
      gap: 11px;
      padding: 12px 8px;
      color: inherit;
      background: #fff;
      border: 0;
      border-top: 1px solid #eef1f5;
      text-align: left;
      cursor: pointer;
    }
    .claim-row:hover, .claim-row.selected { background: #f7fafc; }
    .claim-row.selected { box-shadow: inset 3px 0 #258d82; }
    .claim-avatar {
      display: grid;
      width: 34px; height: 34px; flex: 0 0 34px;
      place-items: center;
      color: #3a6470; background: #edf4f5;
      border-radius: 9px; font-size: 10px; font-weight: 750;
    }
    .claim-primary { display: flex; min-width: 0; flex: 1; flex-direction: column; gap: 4px; }
    .claim-primary strong { overflow: hidden; color: #263a53; font-size: 11px; text-overflow: ellipsis; white-space: nowrap; }
    .claim-primary small, .claim-state small { color: #8996a7; font-size: 9px; }
    .claim-primary small span { margin: 0 3px; }
    .claim-state { display: flex; align-items: flex-end; flex-direction: column; gap: 5px; }
  `],
})
export class ClaimRow {
  readonly claim = input.required<ClaimListItem>();
  readonly selected = input<boolean>(false);
  readonly select = output<string>();

  statusVariant(): 'approved' | 'paid' | 'denied' | 'pending' | 'warning' | 'muted' | 'success' {
    const c = this.claim();
    if (c.decisionOutcome === 'DENIED') return 'denied';
    if (c.paymentStatus === 'COMPLETED') return 'paid';
    if (c.decisionOutcome === 'APPROVED') return 'approved';
    return 'pending';
  }

  onClick(): void {
    this.select.emit(this.claim().claimId);
  }
}
