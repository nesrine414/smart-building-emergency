import { Injectable, NgZone, PLATFORM_ID, inject } from '@angular/core';
import { isPlatformBrowser } from '@angular/common';
import { Subject, BehaviorSubject, distinctUntilChanged, filter, skip } from 'rxjs';

import { AuthService } from '../auth/auth.service';
import { Incident, SensorReading } from '../models';
import { environment } from '../../../environments/environment';
import {
  ParsedRealtimeMessage,
  resolveWebSocketUrl,
  withAccessToken
} from '../realtime/realtime-utils';
import { ReconnectingSocket } from '../realtime/reconnecting-socket';

export interface RealtimeIncidentEvent {
  change: string;
  data: Incident;
}

export interface RealtimeActuatorEvent {
  data: Record<string, unknown>;
}

@Injectable({ providedIn: 'root' })
export class RealtimeService {
  private readonly zone = inject(NgZone);
  private readonly platformId = inject(PLATFORM_ID);
  private readonly authService = inject(AuthService);

  private readonly readingsSubject = new Subject<SensorReading>();
  private readonly incidentsSubject = new Subject<RealtimeIncidentEvent>();
  private readonly actuatorsSubject = new Subject<RealtimeActuatorEvent>();
  private readonly connectedSubject = new BehaviorSubject<boolean>(false);

  readonly readings$ = this.readingsSubject.asObservable();
  readonly incidents$ = this.incidentsSubject.asObservable();
  readonly actuators$ = this.actuatorsSubject.asObservable();
  readonly connected$ = this.connectedSubject.asObservable();

  /**
   * Émet à chaque reconnexion (pas à la première connexion) : les services REST s'en servent
   * pour recharger les données manquées pendant la coupure.
   */
  readonly reconnected$ = this.connected$.pipe(
    distinctUntilChanged(),
    filter(Boolean),
    skip(1)
  );

  // Reconnexion exponentielle 1 s → 30 s ; l'URL (donc le JWT courant, éventuellement renouvelé)
  // est recalculée à chaque tentative. Sans session, aucune tentative n'est faite.
  private readonly socket = new ReconnectingSocket({
    url: () => {
      const token = this.authService.getToken();
      if (!token) return null;
      // Production : wss://api.sbe-team.me/api/ws/events (environment.prod.ts).
      // Développement : /api/ws/events, relayé par le proxy Angular.
      return withAccessToken(resolveWebSocketUrl(environment.wsUrl, window.location), token);
    },
    onMessage: message => this.zone.run(() => this.dispatch(message)),
    onInvalidMessage: () => console.warn('Événement WebSocket ignoré : format inattendu.'),
    onStatus: connected => this.zone.run(() => {
      this.connectedSubject.next(connected);
      console.info(connected ? 'WebSocket connecté.' : 'WebSocket interrompu : reconnexion programmée.');
    }),
    initialDelayMs: 1000,
    maxDelayMs: 30000
  });

  connect(): void {
    if (!isPlatformBrowser(this.platformId)) return;

    if (!this.socket.connect()) {
      console.warn('WebSocket : aucun JWT disponible.');
    }
  }

  private dispatch(message: ParsedRealtimeMessage): void {
    switch (message.kind) {
      case 'reading':
        this.readingsSubject.next(message.data as unknown as SensorReading);
        break;
      case 'incident':
        this.incidentsSubject.next({
          change: message.change,
          data: message.data as unknown as Incident
        });
        break;
      case 'actuator':
        this.actuatorsSubject.next({ data: message.data });
        break;
    }
  }

  disconnect(): void {
    this.socket.disconnect();
  }
}
