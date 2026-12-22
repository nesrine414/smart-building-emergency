import { Injectable, inject, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { SwPush } from '@angular/service-worker';
import { firstValueFrom, take } from 'rxjs';

import { environment } from '../../environments/environment';
import { OccupantProfileService } from './occupant-profile.service';
import { checkSubscriptionKey } from '../core/pwa/push-key';

interface PushKeyResponse {
  publicKey: string;
}

interface PushLocation {
  buildingId: string;
  floor: number;
  roomId: string;
}

@Injectable({
  providedIn: 'root'
})
export class PushService {
  private readonly http = inject(HttpClient);
  private readonly swPush = inject(SwPush);
  private readonly profileService = inject(OccupantProfileService);

  private readonly apiUrl = environment.apiUrl;
  private keySyncRunning = false;

  /** Message affiché quand les notifications doivent être réactivées (clé du serveur renouvelée). */
  readonly reactivationRequired = signal<string | null>(null);

  constructor() {
    if (!this.swPush.isEnabled) {
      return;
    }
    // Au démarrage : un abonnement créé avec une ancienne clé VAPID ne reçoit plus rien.
    this.swPush.subscription.pipe(take(1)).subscribe({
      next: subscription => {
        if (subscription) {
          void this.syncWithServerKey(subscription);
        }
      },
      error: error => console.warn('Lecture abonnement Push impossible.', error)
    });
  }

  async enableNotifications(): Promise<void> {
    if (!this.swPush.isEnabled) {
      throw new Error('Service Worker non activé. Utilisez la version de production.');
    }

    const location = this.profileLocation();

    if (!('Notification' in globalThis)) {
      throw new Error('Notifications non disponibles dans ce navigateur.');
    }

    // Demander l'autorisation immédiatement après le clic.
    const permission = await Notification.requestPermission();

    if (permission !== 'granted') {
      throw new Error('Autorisation des notifications non accordée.');
    }

    const publicKey = await this.serverPublicKey();
    const existing = await firstValueFrom(this.swPush.subscription.pipe(take(1)));

    if (existing && checkSubscriptionKey(existing.options?.applicationServerKey, publicKey) === 'rotated') {
      await this.replaceSubscription(existing, publicKey, location);
    } else {
      const subscription =
        existing ?? (await this.swPush.requestSubscription({ serverPublicKey: publicKey }));
      await this.register(subscription, location);
    }
    this.reactivationRequired.set(null);
  }

  async disableNotifications(): Promise<void> {
    if (!this.swPush.isEnabled) {
      return;
    }

    const subscription = await firstValueFrom(
      this.swPush.subscription.pipe(take(1))
    );

    if (!subscription) {
      return;
    }

    await firstValueFrom(
      this.http.delete(
        `${this.apiUrl}/push/subscriptions`,
        {
          params: { endpoint: subscription.endpoint }
        }
      )
    );

    await subscription.unsubscribe();
  }

  /**
   * Clé publique du serveur changée depuis l'abonnement : réabonnement automatique si la permission est
   * déjà accordée et le profil connu, sinon message visible (reactivationRequired). Serveur injoignable :
   * nouvel essai au retour du réseau.
   */
  private async syncWithServerKey(subscription: PushSubscription): Promise<void> {
    if (this.keySyncRunning) {
      return;
    }
    this.keySyncRunning = true;
    try {
      let publicKey: string;
      try {
        publicKey = await this.serverPublicKey();
      } catch {
        globalThis.addEventListener?.('online', () => void this.syncWithServerKey(subscription), { once: true });
        return;
      }

      if (checkSubscriptionKey(subscription.options?.applicationServerKey, publicKey) !== 'rotated') {
        return;
      }

      if (typeof Notification !== 'undefined' && Notification.permission === 'granted') {
        try {
          await this.replaceSubscription(subscription, publicKey, this.profileLocation());
          return;
        } catch (error) {
          console.warn('Réabonnement Push automatique impossible.', error);
        }
      }
      this.reactivationRequired.set(
        'Les alertes doivent être réactivées : la clé de notification du serveur a été renouvelée.'
      );
    } finally {
      this.keySyncRunning = false;
    }
  }

  private async serverPublicKey(): Promise<string> {
    const response = await firstValueFrom(
      this.http.get<PushKeyResponse>(`${this.apiUrl}/push/public-key`)
    );
    const publicKey = response.publicKey?.trim();
    if (!publicKey) {
      throw new Error('La clé publique VAPID est vide côté serveur.');
    }
    return publicKey;
  }

  /** Retire l'ancien abonnement (serveur puis navigateur) et en crée un avec la clé actuelle. */
  private async replaceSubscription(
    old: PushSubscription,
    publicKey: string,
    location: PushLocation
  ): Promise<void> {
    try {
      await firstValueFrom(
        this.http.delete(`${this.apiUrl}/push/subscriptions`, { params: { endpoint: old.endpoint } })
      );
    } catch {
      // Déjà absent côté serveur, ou serveur injoignable : nettoyé au prochain envoi (HTTP 404/410).
    }
    await old.unsubscribe();
    const subscription = await this.swPush.requestSubscription({ serverPublicKey: publicKey });
    await this.register(subscription, location);
  }

  /** Enregistrement côté serveur (identifiant : endpoint, donc sans doublon). */
  private async register(subscription: PushSubscription, location: PushLocation): Promise<void> {
    await firstValueFrom(
      this.http.post(
        `${this.apiUrl}/push/subscriptions`,
        {
          subscription: subscription.toJSON(),
          buildingId: location.buildingId,
          floor: location.floor,
          roomId: location.roomId
        }
      )
    );
  }

  private profileLocation(): PushLocation {
    const profile = this.profileService.getProfile();

    if (!profile) {
      throw new Error('Veuillez enregistrer votre profil occupant.');
    }

    const floorNumber = Number(profile.floorId.match(/\d+/)?.[0]);

    if (!Number.isInteger(floorNumber) || floorNumber < 0) {
      throw new Error('Identifiant de l’étage invalide.');
    }

    return { buildingId: profile.buildingId, floor: floorNumber, roomId: profile.roomId };
  }

  /**
   * Notification de DÉMONSTRATION (POST /api/push/test) : envoyée par le backend, via VAPID et le service Push
   * du navigateur, au seul abonnement de ce navigateur. Aucun incident n'est créé.
   */
  async sendTestNotification(): Promise<void> {
    const subscription = await firstValueFrom(this.swPush.subscription.pipe(take(1)));
    if (!subscription) {
      throw new Error('Aucun abonnement Push sur ce navigateur : activez d’abord les alertes.');
    }
    await firstValueFrom(this.http.post(`${this.apiUrl}/push/test`, { endpoint: subscription.endpoint }));
  }
}
