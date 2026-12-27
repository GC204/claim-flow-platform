import { Component, OnDestroy, OnInit, computed, signal } from '@angular/core';
import { Router } from '@angular/router';
import { CurrencyPipe, DatePipe, NgClass } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { interval, Subscription } from 'rxjs';
import { ClaimsService } from '../../../core/services/claims.service';
import { DeadLettersService } from '../../../core/services/dead-letters.service';
import { DemoFaultService } from '../../../core/services/demo-fault.service';
import {
  ClaimDraft,
  ClaimListItem,
} from '../../../core/models/claim.models';
import { DeadLetterSummary, DemoFaultStatus } from '../../../core/models/dead-letter.models';

@Component({
  imports: [CurrencyPipe, FormsModule, NgClass],
  selector: 'app-claim-dashboard',
  styleUrl: './claim-dashboard.css',
  templateUrl: './claim-dashboard.html',
})
export class ClaimDashboard implements OnInit, OnDestroy {
  readonly claims = signal<ClaimListItem[]>([]);
  readonly selectedClaimId = signal<string | null>(null);
  readonly adjudicationDeadLetters = signal<DeadLetterSummary | null>(null);
  readonly paymentDeadLetters = signal<DeadLetterSummary | null>(null);
  readonly demoFault = signal<DemoFaultStatus | null>(null);
  readonly isSubmitting = signal(false);
  readonly error = signal<string | null>(null);
  readonly notice = signal<string | null>(null);
  readonly replayingId = signal<string | null>(null);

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
    this.router.navigate(['/claims', claimId]);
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

    this.claimsService
      .submitClaim(this.claimDraft, this.idempotencyKey)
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
          this.error.set(requestError as string);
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
    this.deadLettersService
      .replayDeadLetter(owner, deadLetterId)
      .subscribe({
        next: () => {
          this.replayingId.set(null);
          this.notice.set('Replay accepted. The unreplayed count will refresh shortly.');
          this.loadDeadLetters(true);
        },
        error: (requestError: unknown) => {
          this.replayingId.set(null);
          this.error.set(requestError as string);
        },
      });
  }

  armDemoFault(): void {
    this.error.set(null);
    this.demoFaultService
      .armDemoFault()
      .subscribe({
        next: (status) => {
          this.demoFault.set(status);
          this.notice.set('One-shot fault armed for the next approved payment.');
        },
        error: (requestError: unknown) => this.error.set(requestError as string),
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
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(requestError as string);
        }
      },
    });
  }

  private loadTimeline(claimId: string, silent = false): void {
    this.claimsService.loadTimeline(claimId).subscribe({
      next: (timeline) => {
        // Timeline is currently not rendered on the dashboard shell;
        // it will be surfaced on the claim detail route in Phase 2.
      },
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(requestError as string);
        }
      },
    });
  }

  private loadDeadLetters(silent: boolean): void {
    this.deadLettersService.loadDeadLetters('adjudication').subscribe({
      next: (summary) => this.adjudicationDeadLetters.set(summary),
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(requestError as string);
        }
      },
    });
    this.deadLettersService.loadDeadLetters('payment').subscribe({
      next: (summary) => this.paymentDeadLetters.set(summary),
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(requestError as string);
        }
      },
    });
  }

  private loadDemoFault(silent: boolean): void {
    this.demoFaultService.loadStatus().subscribe({
      next: (status) => this.demoFault.set(status),
      error: (requestError: unknown) => {
        if (!silent) {
          this.error.set(requestError as string);
        }
      },
    });
  }

  private newKey(): string {
    return globalThis.crypto?.randomUUID?.() ?? `claim-${Date.now()}-${Math.random().toString(16).slice(2)}`;
  }
}
