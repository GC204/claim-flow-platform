import { Injectable } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { catchError, throwError } from 'rxjs';
import { DemoFaultStatus } from '../models/dead-letter.models';

@Injectable({ providedIn: 'root' })
export class DemoFaultService {
  private readonly baseUrl = '/api/payment/ops/payments/demo-fault';

  constructor(private readonly http: HttpClient) {}

  loadStatus() {
    return this.http
      .get<DemoFaultStatus>(this.baseUrl)
      .pipe(catchError((error) => throwError(() => this.errorMessage(error))));
  }

  armDemoFault() {
    return this.http
      .post<DemoFaultStatus>(`${this.baseUrl}/arm`, null)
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
