import { Injectable, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Observable, of, throwError } from 'rxjs';
import { catchError, tap } from 'rxjs/operators';

import { SensorReading } from '../models';
import { RealtimeService } from './realtime.service';
import { environment } from '../../../environments/environment';
import { latestByKey, mergeReadings } from '../realtime/realtime-utils';

@Injectable({ providedIn: 'root' })
export class ReadingService {
  private readonly http = inject(HttpClient);
  private readonly realtime = inject(RealtimeService);

  private readonly readingList = signal<SensorReading[]>([]);
  readonly readings = this.readingList.asReadonly();

  // Une entrée par capteur, identifié par bâtiment + salle + sensorId (plusieurs Edge
  // peuvent publier en parallèle des capteurs portant le même sensorId).
  readonly latestReadings = computed(() =>
    latestByKey(this.readingList()).sort((a, b) =>
      (a.buildingId ?? '').localeCompare(b.buildingId ?? '') ||
      (a.roomId ?? '').localeCompare(b.roomId ?? '') ||
      (a.type ?? '').localeCompare(b.type ?? '') ||
      a.sensorId.localeCompare(b.sensorId)
    )
  );

  constructor() {
    this.loadSafely();

    // Mesures publiées pendant une coupure WebSocket : rechargement à la reconnexion.
    this.realtime.reconnected$.subscribe(() => this.loadSafely());

    this.realtime.readings$.subscribe(reading => {
      this.upsert(reading);
    });
  }

  private loadSafely(): void {
    this.refresh().subscribe({
      error: error => console.error('Chargement des mesures impossible.', error?.status ?? error)
    });
  }

  refresh(): Observable<SensorReading[]> {
    const request = environment.useMock
      ? of(this.getMockReadings())
      // Dernière mesure de chaque capteur et de chaque Edge (et non les 100 dernières mesures,
      // tous capteurs confondus, où un Edge bavard évinçait les autres après une reconnexion).
      : this.http.get<SensorReading[]>(
          `${environment.apiUrl}/readings/latest`
        ).pipe(
          // Backend antérieur à /readings/latest (route absente : 404) : ancien chargement.
          catchError((error: unknown) =>
            error instanceof HttpErrorResponse && error.status === 404
              ? this.http.get<SensorReading[]>(`${environment.apiUrl}/readings?limit=100`)
              : throwError(() => error)
          )
        );

    return request.pipe(
      tap(readings => this.replaceLatest(readings))
    );
  }

  // La réponse REST peut arriver après des événements WebSocket plus récents :
  // fusion plutôt que remplacement, en gardant la mesure la plus récente par capteur.
  private replaceLatest(readings: SensorReading[]): void {
    this.readingList.update(current => mergeReadings(current, readings));
  }

  private upsert(reading: SensorReading): void {
    this.readingList.update(current => mergeReadings(current, [reading]));
  }

  private getMockReadings(): SensorReading[] {
    const now = Date.now();

    return [
      {
        id: 'mock-gas-101',
        buildingId: 'bld-01',
        roomId: 'room-101',
        sensorId: 'gas-101',
        type: 'GAS',
        timestamp: now,
        value: 420,
        unit: 'ppm'
      },
      {
        id: 'mock-temp-101',
        buildingId: 'bld-01',
        roomId: 'room-101',
        sensorId: 'temp-101',
        type: 'TEMPERATURE',
        timestamp: now,
        value: 24,
        unit: 'C'
      },
      {
        id: 'mock-hum-101',
        buildingId: 'bld-01',
        roomId: 'room-101',
        sensorId: 'hum-101',
        type: 'HUMIDITY',
        timestamp: now,
        value: 40,
        unit: '%'
      }
    ];
  }
}