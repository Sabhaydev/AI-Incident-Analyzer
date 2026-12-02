import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { healthClass, sevClass, statusClass, titleCase } from '../core/format';

@Component({
  selector: 'app-sev',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span class="badge" [class]="'badge ' + cls()" [title]="'Severity ' + value()"><span class="dot"></span>{{ value() }}</span>`,
})
export class SeverityBadgeComponent {
  readonly value = input.required<string>();
  protected readonly cls = computed(() => sevClass(this.value()));
}

@Component({
  selector: 'app-status',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span [class]="'badge ' + cls() + (pulse() ? ' pulse' : '')"><span class="dot"></span>{{ label() }}</span>`,
})
export class StatusBadgeComponent {
  readonly value = input.required<string>();
  protected readonly cls = computed(() => statusClass(this.value()));
  protected readonly label = computed(() => titleCase(this.value()));
  protected readonly pulse = computed(() => this.value() === 'OPEN');
}

@Component({
  selector: 'app-health',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span [class]="'badge ' + cls() + (value() === 'CRITICAL' ? ' pulse' : '')"><span class="dot"></span>{{ label() }}</span>`,
})
export class HealthBadgeComponent {
  readonly value = input.required<string>();
  protected readonly cls = computed(() => healthClass(this.value()));
  protected readonly label = computed(() => titleCase(this.value()));
}
