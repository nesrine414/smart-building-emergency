import { Injectable, inject, signal } from '@angular/core';
import { SwUpdate, VersionReadyEvent } from '@angular/service-worker';
import { filter, interval } from 'rxjs';

/**
 * Détection des nouvelles versions déployées sur Undertow (ngsw.json modifié).
 *
 * Les jetons OAuth ne sont conservés qu'en mémoire : recharger la page impose une
 * nouvelle connexion. La nouvelle version n'est donc jamais appliquée automatiquement ;
 * l'utilisateur est prévenu et choisit le moment du rechargement.
 */
@Injectable({ providedIn: 'root' })
export class AppUpdateService {
  private readonly swUpdate = inject(SwUpdate);

  readonly updateAvailable = signal(false);
  readonly unrecoverable = signal(false);

  constructor() {
    if (!this.swUpdate.isEnabled) {
      return;
    }

    this.swUpdate.versionUpdates
      .pipe(filter((event): event is VersionReadyEvent => event.type === 'VERSION_READY'))
      .subscribe(() => this.updateAvailable.set(true));

    // Cache du Service Worker incohérent (fichiers supprimés côté serveur) : rechargement nécessaire.
    this.swUpdate.unrecoverable.subscribe(() => this.unrecoverable.set(true));

    // Vérification périodique pour les sessions longues (tableau de bord laissé ouvert).
    interval(30 * 60 * 1000).subscribe(() => {
      this.swUpdate.checkForUpdate().catch(() => undefined);
    });
  }

  reload(): void {
    document.location.reload();
  }

  dismiss(): void {
    this.updateAvailable.set(false);
  }
}
