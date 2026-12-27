import { Component, OnInit, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ClaimsService } from '../../../core/services/claims.service';
import { ClaimTimelineResponse } from '../../../core/models/claim.models';
import { ClaimTimeline } from '../claim-timeline/claim-timeline';
import { Alert } from '../../../shared/components/alert/alert';

@Component({
  imports: [RouterLink, ClaimTimeline, Alert],
  selector: 'app-claim-detail',
  standalone: true,
  template: `
    <section class="page-heading">
      <div>
        <p class="eyebrow">CLAIMS WORKSPACE <span>/</span> DETAIL</p>
        <h1>Claim {{ claimId() }}</h1>
        <p class="subtitle">Full journey from intake through decision and payment.</p>
      </div>
      <a class="button button-quiet" [routerLink]="['/']">Back to claims</a>
    </section>

    @if (error(); as err) {
      <app-alert [message]="err" [variant]="'error'" (dismiss)="onErrorDismiss()" />
    }

    <app-claim-timeline [timeline]="timeline()" />
  `,
  styles: [`
    .page-heading {
      display: flex;
      align-items: flex-end;
      justify-content: space-between;
      margin-bottom: 25px;
    }
    .eyebrow { margin: 0 0 8px; color: #8593a6; font-size: 10px; font-weight: 750; letter-spacing: 0.12em; }
    h1 { margin-bottom: 8px; color: #182b46; font-size: clamp(26px, 3vw, 34px); font-weight: 720; letter-spacing: -0.045em; }
    .subtitle { margin: 0; color: #718096; font-size: 14px; }
  `],
})
export class ClaimDetail implements OnInit {
  readonly claimId = signal<string>('');
  readonly timeline = signal<ClaimTimelineResponse | null>(null);
  readonly error = signal<string | null>(null);

  constructor(
    private readonly route: ActivatedRoute,
    private readonly router: Router,
    private readonly claimsService: ClaimsService,
  ) {}

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id');
    if (!id) {
      this.router.navigate(['/']);
      return;
    }
    this.claimId.set(id);
    this.loadTimeline(id);
  }

  onErrorDismiss(): void {
    this.error.set(null);
  }

  private loadTimeline(claimId: string): void {
    this.claimsService.loadTimeline(claimId).subscribe({
      next: (timeline) => this.timeline.set(timeline),
      error: (requestError: unknown) => {
        this.error.set(requestError as string);
      },
    });
  }
}
