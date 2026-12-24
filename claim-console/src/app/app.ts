import { CurrencyPipe, DatePipe, NgClass } from '@angular/common';
import { HttpClient, HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { Component, OnDestroy, OnInit, computed, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { interval, Subscription } from 'rxjs';

interface ClaimRequest {
  policyNumber: string;
  claimantName: string;
  incidentDate: string;
  claimedAmountCents: number;
  description: string;
}

interface ClaimResponse {
  id: string;
}

interface ClaimListItem {
  claimId: string;
  policyNumber: string;
  claimantName: string;
  incidentDate: string;
  claimedAmountCents: number;
  description: string;
  receivedAt: string;
  decisionOutcome: string | null;
  reasonCode: string | null;
  ruleTrace: string[];
  payableAmountCents: number | null;
  decidedAt: string | null;
  paymentId: string | null;
  paymentStatus: string | null;
  ledgerRef: string | null;
  paidAt: string | null;
}

interface ClaimTimelineResponse {
  claim: ClaimListItem;
  receivedAt: string;
  decision: {
    outcome: string;
    reasonCode: string | null;
    ruleTrace: string[];
    payableAmountCents: number | null;
    decidedAt: string;
  } | null;
  payment: {
    paymentId: string;
    status: string;
    ledgerRef: string;
    amountCents: number;
    paidAt: string;
  } | null;
}

interface DeadLetter {
  id: string;
  originalTopic: string;
  eventId: string;
  failureType: string;
  attempts: number;
  createdAt: string;
}

interface DeadLetterSummary {
  unreplayedCount: number;
  deadLetters: DeadLetter[];
}

interface DemoFaultStatus {
  enabled: boolean;
  armed: boolean;
  failuresTriggered: number;
}

@Component({
  imports: [CurrencyPipe, DatePipe, FormsModule, NgClass],
  selector: 'app-root',
  styleUrl: './app.css',
  templateUrl: './app.html',
})
export class App implements OnInit, OnDestroy {
  readonly claims = signal<ClaimListItem[]>([]);
  readonly selectedClaimId = signal<string | null>(null);
  readonly timeline = signal<ClaimTimelineResponse | null>(null);
  readonly adjudicationDeadLetters = signal<DeadLetterSummary | null>(null);
  readonly paymentDeadLetters = signal<DeadLetterSummary | null>(null);
  readonly demoFault = signal<DemoFaultStatus | null>(null);
  readonly isSubmitting = signal(false);
  readonly error = signal<string | null>(null);
  readonly notice = signal<string | null>(null);
  readonly replayingId = signal<string | null>(null);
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

  readonly claimDraft: ClaimRequest = {
    policyNumber: 'POL-100',
    claimantName: 'Synthetic Claimant',
    incidentDate: '2026-12-20',
    claimedAmountCents: 5000,
    description: 'Synthetic collision',
  };
  idempotencyKey = this.newKey();

  private refreshSubscription?: Subscription;

  constructor(private readonly http: HttpClient) {}

  ngOnInit(): void {
    this.refresh(true);
    this.refreshSubscription = interval(3000).subscribe(() => this.refresh(true));
  }

  ngOnDestroy(): void {
    this.refreshSubscription?.unsubscribe();
  }

  refresh(silent = false): void {
    if (!silent) {
      this.error.set(null);
    }
    this.loadClaims(silent);
    this.loadDeadLetters(silent);
    this.loadDemoFault(silent);
    const claimId = this.selectedClaimId();
    if (claimId) {
      this.loadTimeline(claimId, silent);
    }
  }

  selectClaim(claimId: string): void {
    this.selectedClaimId.set(claimId);
    this.timeline.set(null);
    this.loadTimeline(claimId);
  }

  newIdempotencyKey(): void {
    this.idempotencyKey = this.newKey();
    this.notice.set('A new idempotency key is ready.');
  }

  submitClaim(): void {
    if (this.isSubmitting()) {
      return;
    }
    this.error.set(null);
    this.notice.set(null);
    this.isSubmitting.set(true);

    this.http
      .post<ClaimResponse>('/api/intake/claims', this.claimDraft, {
        headers: new HttpHeaders({ 'Idempotency-Key': this.idempotencyKey }),
        observe: 'response',
      })
      .subscribe({
        next: (response) => {
          this.isSubmitting.set(false);
          if (!response.body) {
            this.error.set('Intake returned an empty claim response.');
            return;
          }
          this.selectedClaimId.set(response.body.id);
          this.notice.set(
            response.status === 200
              ? 'This key already has a claim. The original submission is selected.'
              : 'Claim submitted. Follow its progress in the timeline.',
          );
          this.refresh(true);
        },
        error: (requestError: unknown) => {
          this.isSubmitting.set(false);
          this.error.set(this.errorMessage(requestError));
        },
      });
  }

  statusClass(claim: ClaimListItem): string {
    if (claim.decisionOutcome === 'DENIED') {
      return 'status-denied';
    }
    if (claim.paymentStatus === 'COMPLETED') {
      return 'status-paid';
    }
    if (claim.decisionOutcome === 'APPROVED') {
      return 'status-approved';
    }
    return 'status-pending';
  }

  replayDeadLetter(owner: 'adjudication' | 'payment', deadLetterId: string): void {
    this.error.set(null);
    this.replayingId.set(deadLetterId);
    this.http
      .post<void>(`/api/${owner}/ops/dead-letters/${deadLetterId}/replay`, null)
      .subscribe({
        next: () => {
          this.replayingId.set(null);
          this.notice.set('Replay accepted. The unreplayed count will refresh shortly.');
          this.loadDeadLetters(true);
        },
        error: (requestError: unknown) => {
          this.replayingId.set(null);
          this.error.set(this.errorMessage(requestError));
        },
      });
  }

  armDemoFault(): void {
    this.error.set(null);
    this.http.post<DemoFaultStatus>('/api/payment/ops/payments/demo-fault/arm', null).subscribe({
      next: (status) => {
        this.demoFault.set(status);
        this.notice.set('One-shot fault armed for the next approved payment.');
      },
      error: (requestError: unknown) => this.error.set(this.errorMessage(requestError)),
    });
  }

  private loadClaims(silent: boolean): void {
    this.http.get<ClaimListItem[]>('/api/intake/claims').subscribe({
      next: (claims) => {
        this.claims.set(claims);
        const selected = this.selectedClaimId();
        if (selected && claims.some((claim) => claim.claimId === selected)) {
          return;
        }
        if (claims.length > 0) {
          this.selectClaim(claims[0].claimId);
        } else {
          this.selectedClaimId.set(null);
          this.timeline.set(null);
        }
      },
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(this.errorMessage(requestError));
        }
      },
    });
  }

  private loadTimeline(claimId: string, silent = false): void {
    this.http.get<ClaimTimelineResponse>(`/api/intake/claims/${claimId}/timeline`).subscribe({
      next: (timeline) => this.timeline.set(timeline),
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(this.errorMessage(requestError));
        }
      },
    });
  }

  private loadDeadLetters(silent: boolean): void {
    this.http.get<DeadLetterSummary>('/api/adjudication/ops/dead-letters').subscribe({
      next: (summary) => this.adjudicationDeadLetters.set(summary),
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(this.errorMessage(requestError));
        }
      },
    });
    this.http.get<DeadLetterSummary>('/api/payment/ops/dead-letters').subscribe({
      next: (summary) => this.paymentDeadLetters.set(summary),
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(this.errorMessage(requestError));
        }
      },
    });
  }

  private loadDemoFault(silent: boolean): void {
    this.http.get<DemoFaultStatus>('/api/payment/ops/payments/demo-fault').subscribe({
      next: (status) => this.demoFault.set(status),
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(this.errorMessage(requestError));
        }
      },
    });
  }

  private newKey(): string {
    return globalThis.crypto?.randomUUID?.() ?? `claim-${Date.now()}-${Math.random().toString(16).slice(2)}`;
  }

  private errorMessage(error: unknown): string {
    if (error instanceof HttpErrorResponse) {
      if (typeof error.error === 'object' && error.error !== null && 'error' in error.error) {
        const detail = error.error['error'];
        if (typeof detail === 'string') {
          return detail;
        }
      }
      return error.status === 0
        ? 'Could not reach the service. Check that the local stack is running.'
        : `Request failed with HTTP ${error.status}.`;
    }
    return 'An unexpected request error occurred.';
  }
}
