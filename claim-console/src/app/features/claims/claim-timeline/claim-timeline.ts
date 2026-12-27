import { Component, input } from '@angular/core';
import { CurrencyPipe, DatePipe } from '@angular/common';
import { ClaimTimelineResponse } from '../../../core/models/claim.models';

@Component({
  imports: [CurrencyPipe, DatePipe],
  selector: 'app-claim-timeline',
  standalone: true,
  template: `
    <div class="panel-heading">
      <div>
        <p class="eyebrow">CLAIM JOURNEY</p>
        <h2>Timeline</h2>
      </div>
      @if (timeline(); as detail) {
        <span class="timeline-claim-id">Claim {{ detail.claim.claimId }}</span>
      } @else {
        <span class="result-count">Select a claim to inspect</span>
      }
    </div>

    @if (timeline(); as detail) {
      <div class="timeline">
        <article class="timeline-step">
          <span class="timeline-marker received-marker">01</span>
          <div class="timeline-content">
            <div class="timeline-title">
              <h3>Claim received</h3>
              <time>{{ detail.receivedAt | date:'medium' }}</time>
            </div>
            <p>{{ detail.claim.policyNumber }} · {{ detail.claim.claimedAmountCents / 100 | currency:'USD' }}</p>
            <small>{{ detail.claim.description }}</small>
          </div>
        </article>

        @if (detail.decision; as decision) {
          <article class="timeline-step">
            <span class="timeline-marker" [class.denied-marker]="decision.outcome === 'DENIED'"
                  [class.approved-marker]="decision.outcome === 'APPROVED'">02</span>
            <div class="timeline-content">
              <div class="timeline-title">
                <h3>Claim {{ decision.outcome === 'APPROVED' ? 'approved' : 'denied' }}</h3>
                <time>{{ decision.decidedAt | date:'medium' }}</time>
              </div>
              @if (decision.reasonCode) {
                <p class="reason-line">Reason <strong>{{ decision.reasonCode }}</strong></p>
              }
              @if (decision.payableAmountCents) {
                <p>Payable amount <strong>{{ decision.payableAmountCents / 100 | currency:'USD' }}</strong></p>
              }
              <div class="rule-trace">
                <span>RULE TRACE</span>
                @for (rule of decision.ruleTrace; track rule) {
                  <code>{{ rule }}</code>
                }
              </div>
            </div>
          </article>
        } @else {
          <article class="timeline-step timeline-pending">
            <span class="timeline-marker pending-marker">02</span>
            <div class="timeline-content">
              <div class="timeline-title"><h3>Decision pending</h3><span>Waiting for adjudication</span></div>
            </div>
          </article>
        }

        @if (detail.payment; as payment) {
          <article class="timeline-step">
            <span class="timeline-marker paid-marker">03</span>
            <div class="timeline-content">
              <div class="timeline-title">
                <h3>Payment {{ payment.status.toLowerCase() }}</h3>
                <time>{{ payment.paidAt | date:'medium' }}</time>
              </div>
              <p>{{ payment.amountCents / 100 | currency:'USD' }} posted to synthetic ledger</p>
              <small>Payment {{ payment.paymentId }} · {{ payment.ledgerRef }}</small>
            </div>
          </article>
        } @else if (detail.decision?.outcome === 'APPROVED') {
          <article class="timeline-step timeline-pending">
            <span class="timeline-marker pending-marker">03</span>
            <div class="timeline-content">
              <div class="timeline-title"><h3>Payment pending</h3><span>Waiting for payment service</span></div>
            </div>
          </article>
        } @else if (detail.decision?.outcome === 'DENIED') {
          <article class="timeline-step timeline-terminal">
            <span class="timeline-marker denied-marker">03</span>
            <div class="timeline-content">
              <div class="timeline-title"><h3>No payment created</h3><span>Denied claims are not paid</span></div>
            </div>
          </article>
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
    h2 { margin: 0; color: #1a2c46; font-size: 17px; font-weight: 700; letter-spacing: -0.02em; }
    .timeline-claim-id {
      color: #8997aa; font-size: 10px; font-weight: 700; letter-spacing: 0.08em;
      max-width: 55%; overflow: hidden; padding: 6px 9px; background: #f3f6f9;
      border-radius: 20px; letter-spacing: 0; text-overflow: ellipsis;
    }
    .result-count { color: #8997aa; font-size: 10px; font-weight: 700; letter-spacing: 0.08em; padding: 6px 9px; background: #f3f6f9; border-radius: 20px; letter-spacing: 0; white-space: nowrap; }
    .timeline { padding: 4px 0 2px 5px; }
    .timeline-step {
      position: relative;
      display: flex;
      gap: 13px;
      min-height: 86px;
    }
    .timeline-step:not(:last-child)::after {
      position: absolute; top: 33px; bottom: -1px; left: 15px; width: 1px;
      background: #e3e9ef; content: "";
    }
    .timeline-marker {
      z-index: 1;
      display: grid;
      width: 31px; height: 31px; flex: 0 0 31px;
      place-items: center;
      border-radius: 50%; font-size: 9px; font-weight: 800;
    }
    .received-marker { color: #315b77; background: #eaf2f8; }
    .approved-marker, .paid-marker { color: #187258; background: #e4f4ec; }
    .denied-marker { color: #a6444a; background: #fff0ef; }
    .pending-marker { color: #8f6b26; background: #fff7e6; }
    .timeline-content { min-width: 0; flex: 1; padding: 1px 0 18px; }
    .timeline-title { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; margin-bottom: 6px; }
    .timeline-title h3 { margin: 0; color: #263a53; font-size: 12px; font-weight: 700; }
    .timeline-title time, .timeline-title > span { color: #8a97a8; font-size: 9px; white-space: nowrap; }
    .timeline-content p { margin: 0 0 5px; color: #617188; font-size: 10px; }
    .timeline-content p strong { color: #283f58; }
    .timeline-content small { color: #8996a7; font-size: 9px; }
    .reason-line strong { color: #a34149 !important; }
    .rule-trace { display: flex; flex-wrap: wrap; align-items: center; gap: 5px; margin-top: 9px; }
    .rule-trace > span { margin-right: 3px; color: #8c98a8; font-size: 8px; font-weight: 750; letter-spacing: 0.08em; }
    .rule-trace code { padding: 4px 6px; color: #486879; background: #f0f5f7; border-radius: 4px; font-size: 8px; }
    .timeline-pending, .timeline-terminal { min-height: 54px; }
  `],
})
export class ClaimTimeline {
  readonly timeline = input<ClaimTimelineResponse | null>(null);
}
