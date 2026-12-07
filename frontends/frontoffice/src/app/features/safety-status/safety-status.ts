import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { interval } from 'rxjs';
import { AlertService } from '../../core/services/alert.service';
import { BuildingService } from '../../core/services/building.service';
import { ReadingService } from '../../core/services/reading.service';
import { RealtimeService } from '../../core/services/realtime.service';
import { AuthService } from '../../core/auth/auth.service';
import { Floor } from '../../core/models';
import { sensorTypeHealth } from '../../core/realtime/realtime-utils';

interface SystemCheck {
  name: string;
  icon: string;
  status: 'ONLINE' | 'ALERT' | 'STALE' | 'NO DATA' | 'OFFLINE';
  detail: string;
}

@Component({
  selector: 'app-safety-status',
  imports: [RouterLink],
  templateUrl: './safety-status.html',
  styleUrl: './safety-status.scss'
})
export class SafetyStatus {

  private readonly authService = inject(AuthService);
  private readonly alertService = inject(AlertService);
  private readonly buildingService = inject(BuildingService);
  private readonly readingService = inject(ReadingService);
  private readonly realtimeService = inject(RealtimeService);

  protected readonly user = this.authService.user;
  protected readonly buildings = this.buildingService.buildings;
  protected readonly activeAlerts = computed(() => this.alertService.getActiveAlerts());
  protected readonly criticalAlerts = computed(() => this.alertService.getCriticalAlerts());

  protected readonly overallStatus = computed(() => {
    if (this.criticalAlerts().length > 0) return 'DANGER';
    if (this.activeAlerts().length > 0) return 'WARNING';
    return 'SAFE';
  });

  protected readonly statusDetails = computed(() => {
    const status = this.overallStatus();
    switch (status) {
      case 'DANGER': return {
        icon: '🔴', label: 'DANGER', color: '#ef4444',
        message: 'Critical emergency detected. Follow evacuation procedures immediately.',
        instructions: [
          'Stay calm and begin evacuation',
          'Use the nearest safe stairway — do NOT use elevators',
          'Follow illuminated exit signs',
          'Help others if safe to do so',
          'Report to the assembly point',
          'Wait for all-clear announcement'
        ]
      };
      case 'WARNING': return {
        icon: '🟡', label: 'WARNING', color: '#eab308',
        message: 'Active alerts detected. Stay informed and be prepared to evacuate.',
        instructions: [
          'Monitor notifications for updates',
          'Locate nearest exits and stairways',
          'Prepare personal belongings',
          'Avoid affected areas',
          'Follow staff instructions'
        ]
      };
      default: return {
        icon: '🟢', label: 'ALL CLEAR', color: '#22c55e',
        message: 'All systems normal. No active alerts detected.',
        instructions: [
          'Review your evacuation route periodically',
          'Know the location of fire extinguishers',
          'Keep emergency contacts accessible',
          'Report any suspicious conditions'
        ]
      };
    }
  });

  // État des systèmes calculé à partir des données réelles uniquement : mesures reçues
  // (REST + WebSocket), incidents actifs et état de la connexion temps réel.
  // L'ancienne liste figée (dont « Gas Detection : ALERT » permanent, sprinklers, sonorisation,
  // ascenseurs) affichait des états sans aucune source de données.
  private readonly now = signal(Date.now());
  private readonly realtimeConnected = toSignal(this.realtimeService.connected$, { initialValue: false });

  protected readonly systemChecks = computed<SystemCheck[]>(() => {
    const readings = this.readingService.latestReadings();
    const now = this.now();
    const active = this.activeAlerts();
    const hasFire = active.some(alert => alert.type === 'FIRE');
    const hasGasLeak = active.some(alert => alert.type === 'GAS_LEAK');

    const sensorCheck = (
      type: string,
      name: string,
      icon: string,
      alerting: boolean
    ): SystemCheck => {
      const health = sensorTypeHealth(readings, type, now);
      const detail = health.total === 0
        ? 'No sensor has reported yet'
        : `${health.fresh}/${health.total} sensor(s) reporting`;

      let status: SystemCheck['status'];
      if (alerting) status = 'ALERT';
      else if (health.total === 0) status = 'NO DATA';
      else if (health.fresh === 0) status = 'STALE';
      else status = 'ONLINE';

      return { name, icon, status, detail };
    };

    return [
      sensorCheck('GAS', 'Gas detection', '💨', hasGasLeak),
      sensorCheck('SMOKE', 'Smoke sensors', '🌫️', hasFire),
      sensorCheck('TEMPERATURE', 'Temperature sensors', '🌡️', hasFire),
      sensorCheck('HUMIDITY', 'Humidity sensors', '💧', false),
      sensorCheck('MOTION', 'Presence sensors', '🚶', false),
      {
        name: 'Real-time link',
        icon: '📡',
        status: this.realtimeConnected() ? 'ONLINE' : 'OFFLINE',
        detail: this.realtimeConnected() ? 'Live updates active' : 'Reconnecting…'
      }
    ];
  });

  constructor() {
    interval(15_000)
      .pipe(takeUntilDestroyed())
      .subscribe(() => this.now.set(Date.now()));
  }

  getTotalOccupants(floor: Floor): number {
    return floor.rooms.reduce((sum, r) => sum + (r.currentOccupants ?? 0), 0);
  }

  getCheckStatusClass(status: string): string {
    switch (status) {
      case 'ONLINE': return 'check-online';
      case 'ACTIVE': return 'check-online';
      case 'ENGAGED': return 'check-warning';
      case 'STALE': return 'check-warning';
      case 'ALERT': return 'check-alert';
      case 'OFFLINE': return 'check-offline';
      case 'NO DATA': return 'check-offline';
      default: return 'check-online';
    }
  }
}
