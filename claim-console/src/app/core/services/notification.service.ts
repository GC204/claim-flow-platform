import { Injectable, signal } from '@angular/core';

export interface Notification {
  id: string;
  type: 'error' | 'success';
  message: string;
  timestamp: number;
}

@Injectable({ providedIn: 'root' })
export class NotificationService {
  private notifications = signal<Notification[]>([]);
  private counter = 0;

  readonly list = this.notifications.asReadonly();

  success(message: string): void {
    this.add('success', message);
  }

  error(message: string): void {
    this.add('error', message);
  }

  dismiss(id: string): void {
    this.notifications.set(this.notifications().filter((n) => n.id !== id));
  }

  dismissAll(): void {
    this.notifications.set([]);
  }

  private add(type: 'error' | 'success', message: string): void {
    const id = String(++this.counter);
    const notification: Notification = { id, type, message, timestamp: Date.now() };
    this.notifications.set([...this.notifications(), notification]);
    // Auto-dismiss after 5 seconds
    setTimeout(() => this.dismiss(id), 5000);
  }
}
