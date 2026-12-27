import { Component, OnDestroy, OnInit, computed, signal } from '@angular/core';
import { Router } from '@angular/router';
import { interval, Subscription } from 'rxjs';
import { ClaimsService } from '../../../core/services/claims.service';
import { DeadLettersService } from '../../../core/services/dead-letters.service';
import { DemoFaultService } from '../../../core/services/demo-fault.service';
import { NotificationService } from '../../../core/services/notification.service';
import { ClaimDraft, ClaimListItem } from '../../../core/models/claim.models';
import { DeadLetterSummary, DemoFaultStatus } from '../../../core/models/dead-letter.models';
import { MetricCard } from '../../../shared/components/metric-card/metric-card';
import { NotificationToast } from '../../../shared/components/notification-toast/notification-toast';
import { ClaimList } from '../claim-list/claim-list';
import { ClaimSubmit } from '../claim-submit/claim-submit';

@Component({
  imports: [MetricCard, NotificationToast, ClaimList, ClaimSubmit],
  selector: 'app-claim-dashboard',
  styleUrl: './claim-dashboard.css',
  template: `
    <section class="page-heading">
      <div>
        <p class="eyebrow">CLAIMS WORKSPACE <span>/</span> OVERVIEW</p>
        <h1>Claims operations</h1>
        <p class="subtitle">Follow every submission from intake through decision and synthetic payment.</p>
      </div>
      <div class="service-indicator"><span class="live-dot"></span> Live service data</div>
    </section>

    <div class="toast-container">
      @for (n of notificationService.list(); track n.id) {
        <app-notification-toast [notification]="n" (dismiss)="notificationService.dismiss(n.id)" />
      }
    </div>

    <section class="metrics" aria-label="Claim totals">
      <app-metric-card label="Claims received" [value]="claims().length" footnote="Across all policies" />
      <app-metric-card label="Approved" [value]="approvedCount()" footnote="Straight-through decisions" />
      <app-metric-card label="Payments completed" [value]="paidCount()" footnote="Synthetic ledger entries" />
      <app-metric-card label="Unreplayed dead letters" [value]="totalDeadLetters()" footnote="Adjudication + payment" variant="ops" />
    </section>

    <div class="main-grid">
      <app-claim-submit
        [draft]="claimDraft"
        [idempotencyKey]="idempotencyKey"
        [isSubmitting]="submitting()"
        (submit)="onSubmit($event)"
        (newKey)="onNewKey()">
      </app-claim-submit>

      <app-claim-list
        [claims]="claims()"
        [selectedClaimId]="selectedClaimId()"
        (select)="onSelect($event)">
      </app-claim-list>
    </div>

    <div class="ops-grid">
      <section class="panel dead-letter-panel">
        <div class="panel-heading">
          <div>
            <p class="eyebrow">DELIVERY OPERATIONS</p>
            <h2>Dead letters</h2>
          </div>
          <span class="result-count">{{ totalDeadLetters() }} unreplayed</span>
        </div>
        <div class="dead-letter-columns">
          <div class="dead-letter-queue">
            <div class="queue-heading"><strong>Adjudication</strong><span>{{ adjudicationDeadLetters()?.unreplayedCount ?? '—' }}</span></div>
            @for (letter of adjudicationDeadLetters()?.deadLetters ?? []; track letter.id) {
              <div class="dead-letter-row">
                <div><strong>{{ letter.originalTopic }}</strong><small>{{ letter.failureType }} · {{ letter.attempts }} attempt(s)</small></div>
                <button class="button button-quiet button-small" type="button"
                        (click)="onReplayDeadLetter('adjudication', letter.id)"
                        [disabled]="replaying() === letter.id">
                  {{ replaying() === letter.id ? 'Replaying…' : 'Replay' }}
                </button>
              </div>
            } @empty {
              <p class="queue-empty">No unreplayed adjudication messages.</p>
            }
          </div>
          <div class="dead-letter-queue">
            <div class="queue-heading"><strong>Payment</strong><span>{{ paymentDeadLetters()?.unreplayedCount ?? '—' }}</span></div>
            @for (letter of paymentDeadLetters()?.deadLetters ?? []; track letter.id) {
              <div class="dead-letter-row">
                <div><strong>{{ letter.originalTopic }}</strong><small>{{ letter.failureType }} · {{ letter.attempts }} attempt(s)</small></div>
                <button class="button button-quiet button-small" type="button"
                        (click)="onReplayDeadLetter('payment', letter.id)"
                        [disabled]="replaying() === letter.id">
                  {{ replaying() === letter.id ? 'Replaying…' : 'Replay' }}
                </button>
              </div>
            } @empty {
              <p class="queue-empty">No unreplayed payment messages.</p>
            }
          </div>
        </div>
      </section>

      <section class="panel demo-panel">
        <div class="panel-heading">
          <div>
            <p class="eyebrow">PAYMENT GUARANTEE</p>
            <h2>One-shot fault</h2>
          </div>
          <span class="step-number">DEMO</span>
        </div>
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
                  [disabled]="!fault.enabled || fault.armed || arming()">
            {{ arming() ? 'Arming…' : (fault.armed ? 'Waiting for next approval' : 'Arm next approval') }}
          </button>
          @if (!fault.enabled) {
            <p class="setup-hint">Start payment with <code>CLAIMFLOW_PAYMENT_DEMO_FAULT_ENABLED=true</code> to enable.</p>
          }
        } @else {
          <p class="form-hint">Checking payment demo-fault configuration…</p>
        }
      </section>
    </div>
  `,
})
export class ClaimDashboard implements OnInit, OnDestroy {
  readonly claims = signal<ClaimListItem[]>([]);
  readonly selectedClaimId = signal<string | null>(null);
  readonly adjudicationDeadLetters = signal<DeadLetterSummary | null>(null);
  readonly paymentDeadLetters = signal<DeadLetterSummary | null>(null);
  readonly demoFault = signal<DemoFaultStatus | null>(null);

  readonly submitting = signal(false);
  readonly replaying = signal<string | null>(null);
  readonly arming = signal(false);

  readonly claimDraft: ClaimDraft = {
    policyNumber: 'POL-100',
    claimantName: 'Synthetic Claimant',
    incidentDate: '2026-12-20',
    claimedAmountCents: 5000,
    description: 'Synthetic collision',
  };
  idempotencyKey = this.newKey();

  readonly approvedCount = computed(
    () => this.claims().filter((claim) => claim.decisionOutcome === 'APPROVED').length,
  );
  readonly paidCount = computed(
    () => this.claims().filter((claim) => claim.paymentStatus === 'COMPLETED').length,
  );
  readonly totalDeadLetters = computed(
    () =>
      (this.adjudicationDeadLetters()?.unreplayedCount ?? 0) +
      (this.paymentDeadLetters()?.unreplayedCount ?? 0),
  );

  private refreshSubscription?: Subscription;

  constructor(
    public readonly notificationService: NotificationService,
    private readonly router: Router,
    private readonly claimsService: ClaimsService,
    private readonly deadLettersService: DeadLettersService,
    private readonly demoFaultService: DemoFaultService,
  ) {}

  ngOnInit(): void {
    this.refresh(true);
    this.refreshSubscription = interval(3000).subscribe(() => this.refresh(true));
  }

  ngOnDestroy(): void {
    this.refreshSubscription?.unsubscribe();
  }

  refresh(silent = false): void {
    this.loadClaims(silent);
    this.loadDeadLetters(silent);
    this.loadDemoFault(silent);
  }

  onSelect(claimId: string): void {
    this.router.navigate(['/claims', claimId]);
  }

  onNewKey(): void {
    this.idempotencyKey = this.newKey();
    this.notificationService.success('A new idempotency key is ready.');
  }

  onSubmit(event: { draft: ClaimDraft; idempotencyKey: string }): void {
    if (this.submitting()) {
      return;
    }
    this.submitting.set(true);

    this.claimsService.submitClaim(event.draft, event.idempotencyKey).subscribe({
      next: (response) => {
        this.submitting.set(false);
        if (!response.body) {
          this.notificationService.error('Intake returned an empty claim response.');
          return;
        }
        this.selectedClaimId.set(response.body.id);
        this.notificationService.success(
          response.status === 200
            ? 'This key already has a claim. The original submission is selected.'
            : 'Claim submitted. Follow its progress in the timeline.',
        );
        this.refresh(true);
      },
      error: () => {
        this.submitting.set(false);
        this.notificationService.error('Failed to submit claim. Please try again.');
      },
    });
  }

  onReplayDeadLetter(owner: 'adjudication' | 'payment', deadLetterId: string): void {
    this.replaying.set(deadLetterId);
    this.deadLettersService.replayDeadLetter(owner, deadLetterId).subscribe({
      next: () => {
        this.replaying.set(null);
        this.notificationService.success('Replay accepted. The unreplayed count will refresh shortly.');
        this.loadDeadLetters(true);
      },
      error: () => {
        this.replaying.set(null);
        this.notificationService.error('Failed to replay dead letter. Please try again.');
      },
    });
  }

  onArmDemoFault(): void {
    this.arming.set(true);
    this.demoFaultService.armDemoFault().subscribe({
      next: (status) => {
        this.arming.set(false);
        this.demoFault.set(status);
        this.notificationService.success('One-shot fault armed for the next approved payment.');
      },
      error: () => {
        this.arming.set(false);
        this.notificationService.error('Failed to arm demo fault. Please try again.');
      },
    });
  }

  private loadClaims(silent: boolean): void {
    this.claimsService.loadClaims().subscribe({
      next: (claims) => {
        this.claims.set(claims);
        const selected = this.selectedClaimId();
        if (selected && claims.some((claim) => claim.claimId === selected)) {
          return;
        }
        if (claims.length > 0) {
          this.selectedClaimId.set(claims[0].claimId);
        } else {
          this.selectedClaimId.set(null);
        }
      },
      error: () => {
        if (!silent) {
          this.notificationService.error('Failed to load claims. Please try again.');
        }
      },
    });
  }

  private loadDeadLetters(silent: boolean): void {
    this.deadLettersService.loadDeadLetters('adjudication').subscribe({
      next: (summary) => this.adjudicationDeadLetters.set(summary),
      error: () => {
        if (!silent) {
          this.notificationService.error('Failed to load adjudication dead letters.');
        }
      },
    });
    this.deadLettersService.loadDeadLetters('payment').subscribe({
      next: (summary) => this.paymentDeadLetters.set(summary),
      error: () => {
        if (!silent) {
          this.notificationService.error('Failed to load payment dead letters.');
        }
      },
    });
  }

  private loadDemoFault(silent: boolean): void {
    this.demoFaultService.loadStatus().subscribe({
      next: (status) => this.demoFault.set(status),
      error: () => {
        if (!silent) {
          this.notificationService.error('Failed to load demo fault configuration.');
        }
      },
    });
  }

  private newKey(): string {
    return globalThis.crypto?.randomUUID?.() ?? `claim-${Date.now()}-${Math.random().toString(16).slice(2)}`;
  }
}
