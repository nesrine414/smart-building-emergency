import { Injectable, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { SwPush } from '@angular/service-worker';
import { Router } from '@angular/router';
import { firstValueFrom, take } from 'rxjs';
import { environment } from '../../../environments/environment';
import { checkSubscriptionKey } from '../pwa/push-key';

export interface PushLocation {
  buildingId: string;
  floor: number;
  roomId: string;
}

interface PublicKeyResponse {
  publicKey?: string;
}

@Injectable({ providedIn: 'root' })
export class PushNotificationService {
  private readonly http = inject(HttpClient);
  private readonly swPush = inject(SwPush);
  private readonly router = inject(Router);
  private readonly pushUrl = `${environment.apiUrl}/push`;
  private readonly storageKey = 'smart-building-push-endpoint';
  private readonly locationKey = 'smart-building-push-location';
  private keySyncRunning = false;

  readonly isSupported = this.swPush.isEnabled;
  readonly isSubscribed = signal(false);
  readonly isBusy = signal(false);
  readonly errorMessage = signal<string | null>(null);
  readonly successMessage = signal<string | null>(null);

  constructor() {
    if (!this.isSupported) return;

    this.swPush.subscription.subscribe({
      next: subscription => {
        const savedEndpoint =
          typeof localStorage !== 'undefined'
            ? localStorage.getItem(this.storageKey)
            : null;

        const subscribed = !!subscription && savedEndpoint === subscription.endpoint;
        this.isSubscribed.set(subscribed);
        if (subscribed && subscription) {
          void this.syncWithServerKey(subscription);
        }
      },
      error: error => console.warn('Lecture abonnement Push impossible.', error)
    });

    this.swPush.notificationClicks.subscribe(({ notification }) => {
      const data = notification.data as { url?: unknown } | undefined;

      if (typeof data?.url === 'string' && data.url.startsWith('/')) {
        void this.router.navigateByUrl(data.url);
      }
    });
  }

  async enable(location: PushLocation): Promise<void> {
    this.errorMessage.set(null);
    this.successMessage.set(null);

    if (!this.isSupported) {
      this.errorMessage.set(
        'Notifications require the production build and an active Service Worker.'
      );
      return;
    }

    if (
      !location.buildingId ||
      !location.roomId ||
      !Number.isInteger(location.floor)
    ) {
      this.errorMessage.set(
        'Select a building, a floor and a room.'
      );
      return;
    }

    if (
      typeof Notification === 'undefined' ||
      typeof window === 'undefined' ||
      !('PushManager' in window)
    ) {
      this.errorMessage.set(
        'This browser does not support Push notifications.'
      );
      return;
    }

    this.isBusy.set(true);

    try {
      let permission = Notification.permission;

      if (permission !== 'granted') {
        permission = await Notification.requestPermission();
      }

      if (permission !== 'granted') {
        throw new Error(
          'Permission denied. Allow notifications in your browser settings.'
        );
      }

      const keyResponse = await firstValueFrom(
        this.http.get<PublicKeyResponse>(
          `${this.pushUrl}/public-key`
        )
      );

      const publicKey = keyResponse.publicKey?.trim();

      if (!publicKey) {
        throw new Error('The server VAPID public key is empty.');
      }

      const existing = await firstValueFrom(
        this.swPush.subscription.pipe(take(1))
      );

      if (
        existing &&
        checkSubscriptionKey(existing.options?.applicationServerKey, publicKey) === 'rotated'
      ) {
        // Abonnement créé avec une ancienne clé du serveur : remplacé (sinon plus aucune notification).
        await this.replaceSubscription(existing, publicKey, location);
      } else {
        const subscription =
          existing ??
          (await this.swPush.requestSubscription({ serverPublicKey: publicKey }));
        await this.register(subscription, location);
      }
      this.successMessage.set(
        'Notifications enabled for the selected room.'
      );
    } catch (error) {
      console.error('Activation Push impossible.', error);
      this.isSubscribed.set(false);

      if (error instanceof HttpErrorResponse) {
        const apiMessage = error.error?.error;
        this.errorMessage.set(
          typeof apiMessage === 'string'
            ? apiMessage
            : `API error HTTP ${error.status}. Check your session and the server.`
        );
      } else {
        this.errorMessage.set(
          error instanceof Error
            ? error.message
            : 'Error while enabling notifications.'
        );
      }
    } finally {
      this.isBusy.set(false);
    }
  }

  /**
   * Au démarrage : si la clé publique du serveur a changé depuis l'abonnement, réabonne automatiquement
   * (permission déjà accordée, salle connue) ou affiche qu'il faut réactiver les notifications. Jamais de
   * désactivation silencieuse. Serveur injoignable : nouvel essai au retour du réseau.
   */
  private async syncWithServerKey(subscription: PushSubscription): Promise<void> {
    if (this.keySyncRunning) return;
    this.keySyncRunning = true;
    try {
      let publicKey: string | undefined;
      try {
        publicKey = (
          await firstValueFrom(this.http.get<PublicKeyResponse>(`${this.pushUrl}/public-key`))
        ).publicKey?.trim();
      } catch {
        if (typeof window !== 'undefined') {
          window.addEventListener('online', () => void this.syncWithServerKey(subscription), { once: true });
        }
        return;
      }

      if (!publicKey || checkSubscriptionKey(subscription.options?.applicationServerKey, publicKey) !== 'rotated') {
        return;
      }

      const location = this.savedLocation();
      if (typeof Notification !== 'undefined' && Notification.permission === 'granted' && location) {
        try {
          await this.replaceSubscription(subscription, publicKey, location);
          this.successMessage.set('Notifications re-enabled automatically (server key renewed).');
          return;
        } catch (error) {
          console.warn('Réabonnement Push automatique impossible.', error);
        }
      }

      localStorage.removeItem(this.storageKey);
      this.isSubscribed.set(false);
      this.errorMessage.set(
        'Notifications must be re-enabled: the server notification key was renewed.'
      );
    } finally {
      this.keySyncRunning = false;
    }
  }

  /** Retire l'ancien abonnement (serveur puis navigateur) et en crée un avec la clé actuelle. */
  private async replaceSubscription(
    old: PushSubscription,
    publicKey: string,
    location: PushLocation
  ): Promise<void> {
    try {
      await firstValueFrom(
        this.http.delete(`${this.pushUrl}/subscriptions`, {
          params: new HttpParams().set('endpoint', old.endpoint)
        })
      );
    } catch {
      // Enregistrement serveur déjà absent ou serveur injoignable : le serveur supprime les abonnements
      // définitivement invalides (HTTP 404/410) au prochain envoi.
    }
    await this.swPush.unsubscribe();
    const subscription = await this.swPush.requestSubscription({ serverPublicKey: publicKey });
    await this.register(subscription, location);
  }

  /** Enregistre l'abonnement côté serveur (identifiant : endpoint, donc sans doublon) et le mémorise. */
  private async register(subscription: PushSubscription, location: PushLocation): Promise<void> {
    const json = subscription.toJSON();
    const p256dh = json.keys?.['p256dh'];
    const auth = json.keys?.['auth'];

    if (!subscription.endpoint || !p256dh || !auth) {
      throw new Error('Abonnement navigateur incomplet.');
    }

    await firstValueFrom(
      this.http.post(`${this.pushUrl}/subscriptions`, {
        subscription: {
          endpoint: subscription.endpoint,
          keys: { p256dh, auth }
        },
        buildingId: location.buildingId,
        floor: location.floor,
        roomId: location.roomId
      })
    );

    localStorage.setItem(this.storageKey, subscription.endpoint);
    localStorage.setItem(this.locationKey, JSON.stringify(location));
    this.isSubscribed.set(true);
  }

  private savedLocation(): PushLocation | null {
    try {
      const value = JSON.parse(localStorage.getItem(this.locationKey) ?? 'null') as PushLocation | null;
      return value && value.buildingId && value.roomId && Number.isInteger(value.floor) ? value : null;
    } catch {
      return null;
    }
  }

  /**
   * Notification de DÉMONSTRATION (POST /api/push/test) : envoyée par le backend, via VAPID et le service Push
   * du navigateur, au seul abonnement de ce navigateur. Aucun incident n'est créé.
   */
  async sendTest(): Promise<void> {
    this.errorMessage.set(null);
    this.successMessage.set(null);
    this.isBusy.set(true);

    try {
      const subscription = await firstValueFrom(this.swPush.subscription.pipe(take(1)));
      if (!subscription) {
        this.errorMessage.set('No Push subscription in this browser: enable notifications first.');
        return;
      }
      await firstValueFrom(this.http.post(`${this.pushUrl}/test`, { endpoint: subscription.endpoint }));
      this.successMessage.set('Test notification sent by the server: it should appear within a few seconds.');
    } catch (error: unknown) {
      const status = error instanceof HttpErrorResponse ? error.status : 0;
      this.errorMessage.set(
        status === 404
          ? 'Subscription unknown to the server: disable and re-enable notifications.'
          : `Could not send the test notification${status ? ` (HTTP ${status})` : ''}.`
      );
    } finally {
      this.isBusy.set(false);
    }
  }

  async disable(): Promise<void> {
    this.errorMessage.set(null);
    this.successMessage.set(null);

    if (!this.isSupported) {
      this.errorMessage.set('Push Service Worker not active.');
      return;
    }

    this.isBusy.set(true);

    try {
      const subscription = await firstValueFrom(
        this.swPush.subscription.pipe(take(1))
      );

      if (subscription) {
        const params = new HttpParams().set(
          'endpoint',
          subscription.endpoint
        );

        // Retirer d'abord l'abonnement serveur.
        await firstValueFrom(
          this.http.delete(`${this.pushUrl}/subscriptions`, { params })
        );

        // Puis désabonner le navigateur.
        await this.swPush.unsubscribe();
      }

      localStorage.removeItem(this.storageKey);
      localStorage.removeItem(this.locationKey);
      this.isSubscribed.set(false);
      this.successMessage.set('Notifications disabled in this browser.');
    } catch (error) {
      console.error('Désactivation Push impossible.', error);

      this.errorMessage.set(
        error instanceof Error
          ? error.message
          : 'Could not disable notifications.'
      );
    } finally {
      this.isBusy.set(false);
    }
  }
}