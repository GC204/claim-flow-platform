import { Component, OnInit, signal } from '@angular/core';
import { DeadLettersService } from '../../../core/services/dead-letters.service';
import { DeadLetterSummary } from '../../../core/models/dead-letter.models';
import { Alert } from '../../../shared/components/alert/alert';

@Component({
  imports: [Alert],
  selector: 'app-dead-letter-queue',
  standalone: true,
  template: `
    <section class="page-heading">
      <div>
        <p class="eyebrow">DELIVERY OPERATIONS</p>
        <h2>Dead letters</h2>
      </div>
      <span class="result-count">{{ totalDeadLetters() }} unreplayed</span>
    </section>

    @if (error(); as err) {
      <app-alert [message]="err" [variant]="'error'" (dismiss)="onErrorDismiss()" />
    }

    <div class="dead-letter-columns">
      <div class="dead-letter-queue">
        <div class="queue-heading"><strong>Adjudication</strong><span>{{ adjudicationDeadLetters()?.unreplayedCount ?? '—' }}</span></div>
        @for (letter of adjudicationDeadLetters()?.deadLetters ?? []; track letter.id) {
          <div class="dead-letter-row">
            <div><strong>{{ letter.originalTopic }}</strong><small>{{ letter.failureType }} · {{ letter.attempts }} attempt(s)</small></div>
            <button class="button button-quiet button-small" type="button"
                    (click)="onReplayDeadLetter('adjudication', letter.id)">Replay</button>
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
                    (click)="onReplayDeadLetter('payment', letter.id)">Replay</button>
          </div>
        } @empty {
          <p class="queue-empty">No unreplayed payment messages.</p>
        }
      </div>
    </div>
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
    .result-count { color: #8997aa; font-size: 10px; font-weight: 700; letter-spacing: 0.08em; padding: 6px 9px; background: #f3f6f9; border-radius: 20px; letter-spacing: 0; white-space: nowrap; }
    .dead-letter-columns { display: grid; grid-template-columns: 1fr 1fr; gap: 18px; }
    .dead-letter-queue { min-width: 0; }
    .queue-heading {
      display: flex; align-items: center; justify-content: space-between;
      padding-bottom: 10px; color: #475b73; border-bottom: 1px solid #edf0f4; font-size: 10px;
    }
    .queue-heading span {
      display: grid; min-width: 22px; height: 22px; place-items: center;
      color: #8d671d; background: #fff5df; border-radius: 50%; font-size: 9px; font-weight: 750;
    }
    .dead-letter-row {
      display: flex; align-items: center; justify-content: space-between; gap: 10px;
      padding: 10px 0; border-bottom: 1px solid #f0f2f5;
    }
    .dead-letter-row > div { display: flex; min-width: 0; flex-direction: column; gap: 4px; }
    .dead-letter-row strong { overflow: hidden; color: #42566f; font-size: 9px; text-overflow: ellipsis; }
    .dead-letter-row small, .queue-empty { color: #8b97a7; font-size: 9px; }
    .queue-empty { margin: 14px 0 4px; }
    .button {
      display: inline-flex; align-items: center; justify-content: center;
      min-height: 36px; padding: 0 13px; border: 1px solid transparent; border-radius: 7px;
      font-size: 11px; font-weight: 700; transition: background 0.15s, border-color 0.15s; cursor: pointer;
    }
    .button:disabled { cursor: not-allowed; opacity: 0.55; }
    .button-quiet { min-height: 32px; color: #435873; background: #fff; border-color: #dfe6ee; }
    .button-quiet:hover:not(:disabled) { background: #f5f8fb; }
    .button-small { min-height: 27px; padding: 0 9px; font-size: 10px; }
  `],
})
export class DeadLetterQueue implements OnInit {
  readonly adjudicationDeadLetters = signal<DeadLetterSummary | null>(null);
  readonly paymentDeadLetters = signal<DeadLetterSummary | null>(null);
  readonly error = signal<string | null>(null);

  constructor(private readonly deadLettersService: DeadLettersService) {}

  ngOnInit(): void {
    this.loadDeadLetters();
  }

  totalDeadLetters(): number {
    return (this.adjudicationDeadLetters()?.unreplayedCount ?? 0) +
           (this.paymentDeadLetters()?.unreplayedCount ?? 0);
  }

  onErrorDismiss(): void {
    this.error.set(null);
  }

  onReplayDeadLetter(owner: 'adjudication' | 'payment', deadLetterId: string): void {
    this.error.set(null);
    this.deadLettersService.replayDeadLetter(owner, deadLetterId).subscribe({
      next: () => {
        this.notice('Replay accepted.');
        this.loadDeadLetters();
      },
      error: (requestError: unknown) => {
        this.error.set(requestError as string);
      },
    });
  }

  private loadDeadLetters(): void {
    this.deadLettersService.loadDeadLetters('adjudication').subscribe({
      next: (summary) => this.adjudicationDeadLetters.set(summary),
      error: (requestError: unknown) => this.error.set(requestError as string),
    });
    this.deadLettersService.loadDeadLetters('payment').subscribe({
      next: (summary) => this.paymentDeadLetters.set(summary),
      error: (requestError: unknown) => this.error.set(requestError as string),
    });
  }

  private notice(message: string): void {
    // Placeholder - in Phase 3 we can add a toast/notification service
    console.log(message);
  }
}
