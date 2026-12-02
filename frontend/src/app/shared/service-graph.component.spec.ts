import { TestBed } from '@angular/core/testing';
import { ServiceGraphComponent } from './service-graph.component';

describe('ServiceGraphComponent', () => {
  it('lays services out left-to-right by dependency depth and marks the origin', async () => {
    const fixture = TestBed.createComponent(ServiceGraphComponent);
    const node = (id: string) => ({ id, name: id, environment: 'prod', criticality: 'HIGH' as const, health: 'HEALTHY' as const, errorRate: 0, activeIncidents: 0 });
    fixture.componentRef.setInput('nodes', [node('gateway'), node('payments'), node('db')]);
    fixture.componentRef.setInput('edges', [{ from: 'gateway', to: 'payments' }, { from: 'payments', to: 'db' }]);
    fixture.componentRef.setInput('origin', 'db');
    fixture.componentRef.setInput('highlight', ['payments', 'db']);
    await fixture.whenStable();

    const groups: SVGGElement[] = Array.from(fixture.nativeElement.querySelectorAll('g.node'));
    const x = (name: string) => {
      const g = groups.find(el => el.textContent?.includes(name))!;
      return Number(/translate\(([\d.]+)/.exec(g.getAttribute('transform')!)![1]);
    };
    expect(x('gateway')).toBeLessThan(x('payments'));
    expect(x('payments')).toBeLessThan(x('db'));
    expect(fixture.nativeElement.querySelector('g.node.origin')?.textContent).toContain('db');
    expect(fixture.nativeElement.querySelectorAll('path.edge.hot').length).toBe(1);
  });
});
