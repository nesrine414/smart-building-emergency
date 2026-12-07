
import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import {
  Observable,
  map,
  catchError,
  of,
  throwError
} from 'rxjs';

import { SensorReading } from '../models/sensor-reading.model';
import { environment } from '../../environments/environment';
import { pollWithRecovery } from '../core/realtime/polling';

@Injectable({
  providedIn: 'root'
})
export class ReadingService {
  private http = inject(HttpClient);

  // Récupérer les mesures des capteurs
  getReadings(): Observable<SensorReading[]> {
    if (environment.useMock) {
      return this.http.get<SensorReading[]>('/mock/readings.json');
    }

    return this.http.get<SensorReading[]>(
      `${environment.apiUrl}/readings?limit=50`
    );
  }

  // Dernière mesure de chaque capteur et de chaque Edge (GET /api/readings/latest) : chargement
  // initial et rechargement après une reconnexion WebSocket. Contrairement à ?limit=50, un Edge
  // silencieux ou moins bavard n'est pas évincé par les autres.
  getLatestPerSensor(): Observable<SensorReading[]> {
    if (environment.useMock) {
      return this.http.get<SensorReading[]>('/mock/readings.json');
    }

    return this.http.get<SensorReading[]>(
      `${environment.apiUrl}/readings/latest`
    ).pipe(
      // Backend antérieur à /readings/latest (route absente : 404) : ancien chargement.
      catchError((error: unknown) =>
        error instanceof HttpErrorResponse && error.status === 404
          ? this.getReadings()
          : throwError(() => error)
      )
    );
  }

  // Actualiser les mesures toutes les 5 secondes (filet de sécurité du WebSocket).
  // L'erreur est traitée par requête : une panne passagère de l'API n'arrête plus
  // définitivement le rafraîchissement (auparavant, le flux se terminait à la première erreur).
  watchReadings(): Observable<SensorReading[]> {
    return pollWithRecovery(
      () => this.getReadings(),
      5000,
      error => console.error(
        'Erreur lors de la récupération des mesures :',
        (error as { status?: number })?.status ?? error
      )
    );
  }

  // Vérifier si l'API est accessible
  checkApiStatus(): Observable<boolean> {
    return this.http
      .get<SensorReading[]>(
        `${environment.apiUrl}/readings?limit=1`
      )
      .pipe(
        map(() => true),
        catchError(() => of(false))
      );
  }
}
