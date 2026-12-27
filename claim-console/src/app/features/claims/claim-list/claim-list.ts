import { Component, input, output } from '@angular/core';
import { ClaimListItem } from '../../../core/models/claim.models';
import { ClaimRow } from '../../../shared/components/claim-row/claim-row';

@Component({
  imports: [ClaimRow],
  selector: 'app-claim-list',
  standalone: true,
  template: `
    <div class="panel-heading">
      <div>
        <p class="eyebrow">CLAIM VIEW</p>
        <h2>Recent claims</h2>
      </div>
      <span class="result-count">{{ claims().length }} total</span>
    </div>

    @if (claims().length === 0) {
      <div class="empty-state">
        <span class="empty-icon">+</span>
        <strong>No claims yet</strong>
        <p>Submit a synthetic claim to see its journey here.</p>
      </div>
    } @else {
      <div class="claim-list">
        @for (claim of claims(); track claim.claimId) {
          <app-claim-row
            [claim]="claim"
            [selected]="selectedClaimId() === claim.claimId"
            (select)="onSelect(claim.claimId)">
          </app-claim-row>
        }
      </div>
    }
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
    h2 { margin: 0; margin-bottom: 0; color: #1a2c46; font-size: 17px; font-weight: 700; letter-spacing: -0.02em; }
    .result-count { color: #8997aa; font-size: 10px; font-weight: 700; letter-spacing: 0.08em; padding: 6px 9px; background: #f3f6f9; border-radius: 20px; letter-spacing: 0; white-space: nowrap; }
    .empty-state {
      display: flex;
      min-height: 240px;
      flex-direction: column;
      align-items: center;
      justify-content: center;
      color: #718096;
      text-align: center;
    }
    .empty-icon {
      display: grid;
      width: 34px; height: 34px; margin-bottom: 10px;
      place-items: center;
      color: #538c84; background: #edf7f4;
      border-radius: 50%; font-size: 20px;
    }
    .empty-state strong { color: #40536a; font-size: 12px; }
    .empty-state p { margin: 5px 0 0; font-size: 11px; }
    .claim-list { max-height: 370px; overflow-y: auto; }
  `],
})
export class ClaimList {
  readonly claims = input.required<ClaimListItem[]>();
  readonly selectedClaimId = input<string | null>(null);
  readonly select = output<string>();

  onSelect(claimId: string): void {
    this.select.emit(claimId);
  }
}
