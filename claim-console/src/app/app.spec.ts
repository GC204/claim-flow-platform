import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { ClaimDashboard } from './features/claims/claim-dashboard/claim-dashboard';

describe('ClaimFlow console', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ClaimDashboard],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('renders the claims workspace and reads all three service queues', () => {
    const fixture = TestBed.createComponent(ClaimDashboard);
    fixture.detectChanges();

    http.expectOne('/api/intake/claims').flush([]);
    http.expectOne('/api/adjudication/ops/dead-letters').flush({
      unreplayedCount: 0,
      deadLetters: [],
    });
    http.expectOne('/api/payment/ops/dead-letters').flush({
      unreplayedCount: 0,
      deadLetters: [],
    });
    http.expectOne('/api/payment/ops/payments/demo-fault').flush({
      enabled: false,
      armed: false,
      failuresTriggered: 0,
    });

    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Claims operations');
    expect(fixture.nativeElement.textContent).toContain('No claims yet');
  });

  it('resubmits the same idempotency key and reports the original claim response', () => {
    const existingClaim = {
      claimId: 'existing-claim-id',
      policyNumber: 'POL-100',
      claimantName: 'Synthetic Claimant',
      incidentDate: '2026-12-20',
      claimedAmountCents: 5000,
      description: 'Synthetic collision',
      receivedAt: '2026-12-25T00:00:00Z',
      decisionOutcome: null,
      reasonCode: null,
      ruleTrace: [],
      payableAmountCents: null,
      decidedAt: null,
      paymentId: null,
      paymentStatus: null,
      ledgerRef: null,
      paidAt: null,
    };
    const fixture = TestBed.createComponent(ClaimDashboard);
    fixture.detectChanges();
    http.expectOne('/api/intake/claims').flush([]);
    http.expectOne('/api/adjudication/ops/dead-letters').flush({
      unreplayedCount: 0,
      deadLetters: [],
    });
    http.expectOne('/api/payment/ops/dead-letters').flush({
      unreplayedCount: 0,
      deadLetters: [],
    });
    http.expectOne('/api/payment/ops/payments/demo-fault').flush({
      enabled: false,
      armed: false,
      failuresTriggered: 0,
    });

    const app = fixture.componentInstance;
    const key = app.idempotencyKey;
    app.submitClaim();

    const submit = http.expectOne('/api/intake/claims');
    expect(submit.request.method).toBe('POST');
    expect(submit.request.headers.get('Idempotency-Key')).toBe(key);
    submit.flush({ id: 'existing-claim-id' }, { status: 200, statusText: 'OK' });

    http.expectOne('/api/intake/claims').flush([existingClaim]);
    http.expectOne('/api/intake/claims/existing-claim-id/timeline').flush({
      claim: { claimId: 'existing-claim-id' },
      receivedAt: '2026-12-25T00:00:00Z',
      decision: null,
      payment: null,
    });
    http.expectOne('/api/adjudication/ops/dead-letters').flush({
      unreplayedCount: 0,
      deadLetters: [],
    });
    http.expectOne('/api/payment/ops/dead-letters').flush({
      unreplayedCount: 0,
      deadLetters: [],
    });
    http.expectOne('/api/payment/ops/payments/demo-fault').flush({
      enabled: false,
      armed: false,
      failuresTriggered: 0,
    });

    expect(app.notice()).toContain('original submission');
  });
});
