import { Injectable } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { catchError, throwError } from 'rxjs';
import {
  ClaimDraft,
  ClaimListItem,
  ClaimResponse,
  ClaimTimelineResponse,
} from '../models/claim.models';

@Injectable({ providedIn: 'root' })
export class ClaimsService {
  private readonly baseUrl = '/api/intake/claims';

  constructor(private readonly http: HttpClient) {}

  submitClaim(draft: ClaimDraft, idempotencyKey: string) {
    return this.http
      .post<ClaimResponse>(this.baseUrl, draft, {
        headers: new HttpHeaders({ 'Idempotency-Key': idempotencyKey }),
        observe: 'response',
      })
      .pipe(catchError((error) => throwError(() => this.errorMessage(error))));
  }

  loadClaims() {
    return this.http.get<ClaimListItem[]>(this.baseUrl).pipe(
      catchError((error) => throwError(() => this.errorMessage(error)))
    );
  }

  loadTimeline(claimId: string) {
    return this.http
      .get<ClaimTimelineResponse>(`${this.baseUrl}/${claimId}/timeline`)
      .pipe(catchError((error) => throwError(() => this.errorMessage(error))));
  }

  private errorMessage(error: unknown): string {
    if (error instanceof HttpErrorResponse) {
      if (
        typeof error.error === 'object' &&
        error.error !== null &&
        'error' in error.error
      ) {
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
