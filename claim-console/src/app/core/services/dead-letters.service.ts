import { Injectable } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { catchError, throwError } from 'rxjs';
import { DeadLetterSummary } from '../models/dead-letter.models';

@Injectable({ providedIn: 'root' })
export class DeadLettersService {
  constructor(private readonly http: HttpClient) {}

  loadDeadLetters(owner: 'adjudication' | 'payment') {
    return this.http
      .get<DeadLetterSummary>(`/api/${owner}/ops/dead-letters`)
      .pipe(catchError((error) => throwError(() => this.errorMessage(error))));
  }

  replayDeadLetter(owner: 'adjudication' | 'payment', deadLetterId: string) {
    return this.http
      .post<void>(`/api/${owner}/ops/dead-letters/${deadLetterId}/replay`, null)
      .pipe(catchError((error) => throwError(() => this.errorMessage(error))));
  }

  private errorMessage(error: unknown): string {
    if (error instanceof HttpErrorResponse) {
      return error.status === 0
        ? 'Could not reach the service. Check that the local stack is running.'
        : `Request failed with HTTP ${error.status}.`;
    }
    return 'An unexpected request error occurred.';
  }
}
