import { Component, input } from '@angular/core';

@Component({
  selector: 'app-metric-card',
  standalone: true,
  template: `
    <article class="metric-card" [class.metric-ops]="variant() === 'ops'">
      <span class="metric-label">{{ label() }}</span>
      <strong>{{ value() }}</strong>
      @if (footnote()) {
        <span class="metric-footnote">{{ footnote() }}</span>
      }
    </article>
  `,
  styles: [`
    .metric-card {
      background: #fff;
      border: 1px solid #e6ebf2;
      border-radius: 12px;
      box-shadow: 0 5px 18px rgb(21 44 74 / 3%);
      display: flex;
      min-height: 116px;
      flex-direction: column;
      align-items: flex-start;
      justify-content: center;
      padding: 17px 20px;
    }
    .metric-label, .metric-footnote { color: #718096; font-size: 11px; }
    .metric-card strong { margin: 5px 0 2px; color: #17243b; font-size: 27px; font-weight: 700; letter-spacing: -0.04em; }
    .metric-ops strong { color: #a56c1a; }
  `],
})
export class MetricCard {
  readonly label = input.required<string>();
  readonly value = input.required<string | number>();
  readonly footnote = input<string>('');
  readonly variant = input<'default' | 'ops'>('default');
}
