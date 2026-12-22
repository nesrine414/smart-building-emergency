
import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { DatePipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { interval } from 'rxjs';

import { SensorReading } from '../../core/models';
import {
  STALE_READING_MS,
  UNKNOWN_EDGE_FILTER,
  distinctEdges,
  edgeLabel,
  filterReadings,
  isStale,
  readingAgeMs,
  readingKey,
  riskPercent
} from '../../core/realtime/realtime-utils';


interface RoomLocation {
  buildingName: string;
  floor: number;
  roomNumber: string;
}

import { AlertService } from '../../core/services/alert.service';
import { IncidentService } from '../../core/services/incident.service';
import { BuildingService } from '../../core/services/building.service';
import { NotificationService } from '../../core/services/notification.service';
import { AuthService } from '../../core/auth/auth.service';
import { ReadingService } from '../../core/services/reading.service';

@Component({
  selector: 'app-dashboard',
  imports: [RouterLink, DatePipe],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.scss'
})
export class Dashboard {

  private readonly authService = inject(AuthService);
  private readonly alertService = inject(AlertService);
  private readonly incidentService = inject(IncidentService);
  private readonly buildingService = inject(BuildingService);
  private readonly notificationService = inject(NotificationService);
  private readonly readingService = inject(ReadingService);

  protected readonly user = this.authService.user;
  protected readonly alerts = this.alertService.alerts;
  protected readonly incidents = this.incidentService.incidents;
  protected readonly buildings = this.buildingService.buildings;
  protected readonly unreadNotifications = this.notificationService.unreadCount;
  protected readonly latestReadings = this.readingService.latestReadings;
  protected readonly readingKey = readingKey;
  protected readonly edgeLabel = edgeLabel;
  protected readonly riskPercent = riskPercent;
  protected readonly UNKNOWN_EDGE_FILTER = UNKNOWN_EDGE_FILTER;

  // Filtres des mesures : Edge, bâtiment, salle, capteur ('' = tous).
  protected readonly edgeFilter = signal('');
  protected readonly buildingFilter = signal('');
  protected readonly roomFilter = signal('');
  protected readonly sensorFilter = signal('');

  protected readonly edgeOptions = computed(() => distinctEdges(this.latestReadings()));
  protected readonly hasUnknownEdge = computed(() => this.latestReadings().some(reading => !reading.edgeId));
  protected readonly buildingOptions = computed(() =>
    [...new Set(this.latestReadings().map(reading => reading.buildingId).filter(Boolean))].sort());
  protected readonly roomOptions = computed(() =>
    [...new Set(filterReadings(this.latestReadings(), { buildingId: this.buildingFilter() })
      .map(reading => reading.roomId).filter(Boolean))].sort());
  protected readonly sensorOptions = computed(() =>
    [...new Set(filterReadings(this.latestReadings(), { buildingId: this.buildingFilter(), roomId: this.roomFilter() })
      .map(reading => reading.sensorId))].sort());
  protected readonly filteredReadings = computed(() => filterReadings(this.latestReadings(), {
    edgeId: this.edgeFilter(),
    buildingId: this.buildingFilter(),
    roomId: this.roomFilter(),
    sensorId: this.sensorFilter()
  }));

  protected setFilter(kind: 'edge' | 'building' | 'room' | 'sensor', event: Event): void {
    const value = (event.target as HTMLSelectElement).value;
    if (kind === 'edge') this.edgeFilter.set(value);
    if (kind === 'building') { this.buildingFilter.set(value); this.roomFilter.set(''); this.sensorFilter.set(''); }
    if (kind === 'room') { this.roomFilter.set(value); this.sensorFilter.set(''); }
    if (kind === 'sensor') this.sensorFilter.set(value);
  }

  // Horloge locale pour recalculer l'âge des mesures sans recharger la page.
  private readonly now = signal(Date.now());

  // Bâtiment / étage / salle de chaque mesure, d'après /api/buildings/{id}/rooms.
  private readonly roomIndex = computed(() => {
    const index = new Map<string, RoomLocation>();

    for (const building of this.buildings()) {
      for (const floor of building.floors) {
        for (const room of floor.rooms) {
          index.set(`${building.id}|${room.id}`, {
            buildingName: building.name,
            floor: floor.level,
            roomNumber: room.roomNumber
          });
        }
      }
    }

    return index;
  });

  constructor() {
    interval(15_000)
      .pipe(takeUntilDestroyed())
      .subscribe(() => this.now.set(Date.now()));
  }

  protected readingLocation(reading: SensorReading): string {
    const location = this.roomIndex().get(`${reading.buildingId}|${reading.roomId}`);

    if (!location) {
      // Salle inconnue de l'API bâtiments : on affiche les identifiants bruts.
      return `${reading.buildingId} · ${reading.roomId}`;
    }

    return `${location.buildingName} · Floor ${location.floor} · Room ${location.roomNumber}`;
  }

  protected readingAge(reading: SensorReading): string {
    const seconds = Math.floor(readingAgeMs(reading, this.now()) / 1000);

    if (seconds < 60) return 'Updated just now';

    const minutes = Math.floor(seconds / 60);
    if (minutes < 60) return `Updated ${minutes} min ago`;

    const hours = Math.floor(minutes / 60);
    if (hours < 24) return `Updated ${hours} h ago`;

    return `Updated ${Math.floor(hours / 24)} d ago`;
  }

  protected isReadingStale(reading: SensorReading): boolean {
    return isStale(reading, this.now(), STALE_READING_MS);
  }

  protected readonly activeAlerts = computed(
    () => this.alertService.getActiveAlerts()
  );

  protected readonly criticalAlerts = computed(
    () => this.alertService.getCriticalAlerts()
  );

  protected readonly activeIncidents = computed(
    () => this.incidentService.getActiveIncidents()
  );

  protected readonly overallStatus = computed(() => {
    const critical = this.criticalAlerts().length;

    if (critical > 0) return 'DANGER';

    const active = this.activeAlerts().length;

    if (active > 0) return 'WARNING';

    return 'SAFE';
  });

  protected readonly statusConfig = computed(() => {
    const status = this.overallStatus();

    switch (status) {
      case 'DANGER':
        return {
          label: 'DANGER',
          icon: '🔴',
          class: 'status-danger',
          message: 'Critical alerts active. Follow evacuation instructions.'
        };

      case 'WARNING':
        return {
          label: 'WARNING',
          icon: '🟡',
          class: 'status-warning',
          message: 'Active alerts detected. Stay informed and be prepared.'
        };

      default:
        return {
          label: 'SAFE',
          icon: '🟢',
          class: 'status-safe',
          message: 'All systems normal. No active alerts.'
        };
    }
  });

  getTimeAgo(dateStr: string): string {
    const diff = Date.now() - new Date(dateStr).getTime();
    const minutes = Math.floor(diff / 60_000);

    if (minutes < 1) return 'Just now';
    if (minutes < 60) return `${minutes}m ago`;

    const hours = Math.floor(minutes / 60);

    if (hours < 24) return `${hours}h ago`;

    return `${Math.floor(hours / 24)}d ago`;
  }

  getSeverityClass(severity: string): string {
    switch (severity) {
      case 'CRITICAL':
        return 'severity-critical';

      case 'HIGH':
        return 'severity-high';

      case 'MEDIUM':
        return 'severity-medium';

      default:
        return 'severity-low';
    }
  }

  getAlertIcon(type: string): string {
    switch (type) {
      case 'FIRE':
        return '🔥';

      case 'GAS_LEAK':
        return '💨';

      case 'SMOKE':
        return '🌫️';

      case 'EARTHQUAKE':
        return '🌍';

      case 'FLOOD':
        return '🌊';

      default:
        return '⚠️';
    }
  }
}
