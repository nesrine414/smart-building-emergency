import {
  Injectable,
  NgZone,
  OnDestroy,
  inject,
  PLATFORM_ID
} from '@angular/core';
import { isPlatformBrowser } from '@angular/common';
import {
  BehaviorSubject,
  Observable,
  Subject,
  distinctUntilChanged,
  filter,
  skip
} from 'rxjs';
import { environment } from '../../environments/environment';
import { AuthService } from '../core/auth/auth.service';
import {
  ParsedRealtimeMessage,
  resolveWebSocketUrl,
  withAccessToken
} from '../core/realtime/realtime-utils';
import { ReconnectingSocket } from '../core/realtime/reconnecting-socket';

@Injectable({
  providedIn: 'root'
})
export class RealtimeService implements OnDestroy {
  private readonly zone = inject(NgZone);
  private readonly platformId = inject(PLATFORM_ID);
  private readonly authService = inject(AuthService);

  private readonly eventsSubject = new Subject<ParsedRealtimeMessage>();
  private readonly connectedSubject = new BehaviorSubject<boolean>(false);

  /** Événements validés : {kind:'reading'|'incident'|'actuator', data, change?}. */
  events$: Observable<ParsedRealtimeMessage> = this.eventsSubject.asObservable();
  readonly connected$ = this.connectedSubject.asObservable();

  /** Émet à chaque reconnexion (pas à la première) : rechargement des données manquées. */
  readonly reconnected$ = this.connected$.pipe(
    distinctUntilChanged(),
    filter(Boolean),
    skip(1)
  );

  // Reconnexion exponentielle 3 s → 30 s ; JWT courant relu à chaque tentative.
  private readonly socket = new ReconnectingSocket({
    url: () => {
      const token = this.authService.getToken();
      if (!token) return null;
      // Production : wss://api.sbe-team.me/api/ws/events (environment.prod.ts).
      // Développement : /api/ws/events, relayé par le proxy Angular.
      return withAccessToken(resolveWebSocketUrl(environment.wsUrl, window.location), token);
    },
    onMessage: message => this.zone.run(() => this.eventsSubject.next(message)),
    // Le contenu n'est pas journalisé : message ignoré, connexion conservée.
    onInvalidMessage: () => console.warn('Événement WebSocket ignoré : format inattendu.'),
    onStatus: connected => this.zone.run(() => {
      this.connectedSubject.next(connected);
      console.info(connected ? 'WebSocket ADMIN connecté.' : 'WebSocket ADMIN interrompu : reconnexion programmée.');
    }),
    initialDelayMs: 3000,
    maxDelayMs: 30000
  });

  connect(): void {
    if (!isPlatformBrowser(this.platformId)) {
      return;
    }

    if (!this.socket.connect()) {
      console.warn('WebSocket non connecté : JWT ADMIN absent.');
    }
  }

  disconnect(): void {
    this.socket.disconnect();
  }

  ngOnDestroy(): void {
    this.disconnect();
    this.eventsSubject.complete();
  }
}
