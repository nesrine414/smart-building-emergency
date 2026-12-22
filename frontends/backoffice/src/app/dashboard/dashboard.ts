
import {
  Component,
  inject,
  AfterViewInit,
  OnDestroy,
  ViewChild,
  ElementRef,
  PLATFORM_ID
} from '@angular/core';

import { AsyncPipe, DatePipe, isPlatformBrowser } from '@angular/common';

import {
  interval,
  merge,
  startWith,
  switchMap,
  shareReplay,
  Subscription,
  catchError,
  filter,
  map,
  of,
  scan
} from 'rxjs';

import {
  ParsedRealtimeMessage,
  STALE_READING_MS,
  UNKNOWN_EDGE_FILTER,
  distinctEdges,
  edgeLabel,
  filterReadings,
  isStale,
  latestByKey,
  mergeHistory as mergeReadingHistory,
  readingKey,
  isAlertReading,
  pickDefaultBuildingId,
  riskPercent
} from '../core/realtime/realtime-utils';

/** Taille de l'historique affiché (identique à GET /api/readings?limit=50). */
const READING_HISTORY_SIZE = 50;

type ReadingsUpdate = (current: SensorReading[]) => SensorReading[];

/**
 * Historique : les READING_HISTORY_SIZE mesures les plus récentes, plus la dernière de chaque capteur.
 * Sans cela, avec plusieurs Edge (7,5 mesures/s pour 3 Edge x 5 types toutes les 2 s), un Edge qui se
 * tait sortait de la fenêtre en quelques secondes : capteurs, valeurs et alertes en cours disparaissaient.
 */
function mergeHistory(
  current: SensorReading[],
  incoming: SensorReading[]
): SensorReading[] {
  return mergeReadingHistory(current, incoming, READING_HISTORY_SIZE);
}

import { ReadingService } from '../services/reading.service';
import { SensorReading } from '../models/sensor-reading.model';

import { IncidentService } from '../services/incident.service';
import { Incident } from '../models/incident.model';

import { RealtimeService } from '../services/realtime.service';

import { BuildingService } from '../services/building.service';
import {
  Building,
  BuildingFloor,
  BuildingRoom
} from '../models/building.model';

import { OccupantProfileComponent } from '../components/occupant-profile/occupant-profile';

import { AuthService } from '../core/auth/auth.service';
import { AiAssistantComponent } from './ai-assistant/ai-assistant';

import { ActuatorControlComponent } from './actuator-control/actuator-control';
import { Chart, registerables } from 'chart.js';

Chart.register(...registerables);

@Component({
  selector: 'app-dashboard',
  standalone: true,
  imports: [
    AsyncPipe,
    DatePipe,
    OccupantProfileComponent,
    AiAssistantComponent,
    ActuatorControlComponent
  ],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.scss'
})
export class Dashboard implements AfterViewInit, OnDestroy {

  private readingService = inject(ReadingService);
  private incidentService = inject(IncidentService);
  private realtimeService = inject(RealtimeService);
  private buildingService = inject(BuildingService);
  protected readonly authService = inject(AuthService);
  private platformId = inject(PLATFORM_ID);

  // ==============================
  // INCIDENTS
  // ==============================

  incidents: Incident[] = [];
  incidentError = '';

  get openIncidentCount(): number {
    return this.incidents.filter(incident =>
      incident.status === 'OPEN' ||
      incident.status === 'ACKNOWLEDGED'
    ).length;
  }

  get hasActiveIncidents(): boolean {
    return this.openIncidentCount > 0;
  }

  private knownIncidentIds = new Set<string>();
  private initialIncidentsLoaded = false;

  // ==============================
  // SENSOR READINGS
  // ==============================

  currentReadings: SensorReading[] = [];

  get hasSafetyAlert(): boolean {
    return (
      this.hasActiveIncidents ||
      this.countAlerts(this.currentReadings) > 0
    );
  }

  // Historique des mesures : chargement REST périodique + événements WebSocket "reading"
  // appliqués immédiatement (mise à jour sans rechargement, même entre deux requêtes).
  readings$ = merge(
    this.readingService.watchReadings().pipe(
      map((list): ReadingsUpdate => current => mergeHistory(current, list ?? []))
    ),
    // Dernière mesure de chaque capteur/Edge : au démarrage et après chaque reconnexion WebSocket
    // (mesures publiées pendant la coupure, Edge silencieux), quelle que soit la fenêtre de 50.
    merge(of(null), this.realtimeService.reconnected$).pipe(
      switchMap(() => this.readingService.getLatestPerSensor().pipe(
        catchError(error => {
          console.error('Chargement des dernières mesures impossible :', error?.status ?? error);
          return of([] as SensorReading[]);
        })
      )),
      map((list): ReadingsUpdate => current => mergeHistory(current, list ?? []))
    ),
    this.realtimeService.events$.pipe(
      filter((event): event is Extract<ParsedRealtimeMessage, { kind: 'reading' }> =>
        event.kind === 'reading'
      ),
      map((event): ReadingsUpdate => current =>
        mergeHistory(current, [event.data as unknown as SensorReading])
      )
    )
  ).pipe(
    scan((current: SensorReading[], update: ReadingsUpdate) => update(current), []),
    startWith([] as SensorReading[]),
    shareReplay({ bufferSize: 1, refCount: true })
  );

  // ==============================
  // BUILDING MAP
  // ==============================

  buildings: Building[] = [];
  building: Building | null = null;
  buildingError = '';
  selectedFloorId = '';

  get floors(): BuildingFloor[] {
    return this.building?.floors ?? [];
  }

  get selectedFloor(): BuildingFloor | undefined {
    return this.floors.find(
      floor => floor.id === this.selectedFloorId
    );
  }

  get selectedFloorRooms(): BuildingRoom[] {
    return this.selectedFloor?.rooms ?? [];
  }

  loadBuilding(): void {
    this.buildingService.getBuildings().subscribe({
      next: buildings => {
        this.buildings = buildings;
        // Conserver le bâtiment choisi lors d'un rechargement (reconnexion temps réel).
        const keep = this.building
          ? buildings.find(item => item.id === this.building?.id)
          : undefined;
        this.applyBuilding(keep ?? this.defaultBuilding(), !keep);
        this.buildingError = '';
      },
      error: error => {
        console.error('Erreur de chargement du bâtiment :', error?.status ?? error);
        this.buildingError = 'Impossible de charger le bâtiment.';
      }
    });
  }

  /** Bâtiment par défaut : mesure la plus récente, sinon premier bâtiment avec des salles (pickDefaultBuildingId). */
  private defaultBuilding(): Building | null {
    const id = pickDefaultBuildingId(
      this.buildings.map(item => ({
        id: item.id,
        roomCount: item.floors.reduce((total, floor) => total + floor.rooms.length, 0)
      })),
      this.currentReadings ?? []
    );
    return this.buildings.find(item => item.id === id) ?? null;
  }

  /** Vrai dès que l'administrateur a choisi un bâtiment : le choix par défaut ne le remplace plus. */
  private buildingChosenByUser = false;

  selectBuilding(buildingId: string): void {
    this.buildingChosenByUser = true;
    this.applyBuilding(this.buildings.find(item => item.id === buildingId) ?? null, true);
  }

  private applyBuilding(building: Building | null, resetFloor: boolean): void {
    this.building = building;

    if (!building) {
      this.selectedFloorId = '';
      return;
    }

    const floors = building.floors;
    if (resetFloor || !floors.some(floor => floor.id === this.selectedFloorId)) {
      // Premier étage possédant des salles (les étages déclarés peuvent être vides).
      this.selectedFloorId =
        (floors.find(floor => floor.rooms.length > 0) ?? floors[0])?.id ?? '';
    }
  }

  selectFloor(floorId: string): void {
    this.selectedFloorId = floorId;
  }

  /** Vrai si l'entité (mesure ou incident) appartient au bâtiment affiché (ou n'indique pas de bâtiment). */
  private inCurrentBuilding(item: { buildingId?: string | null }): boolean {
    return !item.buildingId || !this.building || item.buildingId === this.building.id;
  }

  /** « Bâtiment · Floor N · Office X » d'après /api/buildings ; identifiants bruts sinon. */
  readingLocation(reading: { buildingId?: string; roomId?: string }): string {
    for (const building of this.buildings) {
      if (reading.buildingId && building.id !== reading.buildingId) continue;
      for (const floor of building.floors) {
        const room = floor.rooms.find(item => item.id === reading.roomId);
        if (room) {
          return `${building.name} · ${floor.name} · ${room.name}`;
        }
      }
    }
    return [reading.buildingId, reading.roomId].filter(Boolean).join(' · ') || '—';
  }

  isRoomAffected(roomId: string): boolean {
    const hasActiveIncident = this.getRoomIncidents(roomId).length > 0;

    // Seules les mesures du bâtiment affiché comptent : deux bâtiments peuvent
    // posséder une salle de même identifiant.
    const hasReadingAlert = this.getLatestReadingsBySensor(
      this.currentReadings
    ).some(reading =>
      reading.roomId === roomId &&
      this.inCurrentBuilding(reading) &&
      this.isReadingAlert(reading)
    );

    return hasActiveIncident || hasReadingAlert;
  }

  getRoomIncidents(roomId: string): Incident[] {
    return this.incidents.filter(incident => {
      if (!this.inCurrentBuilding(incident)) return false;

      const active =
        incident.status === 'OPEN' ||
        incident.status === 'ACKNOWLEDGED';

      return active && (
        incident.roomId === roomId ||
        incident.affectedRoomIds?.includes(roomId)
      );
    });
  }

  getRoomStatusClass(room: BuildingRoom): string {
    if (room.type === 'EXIT') return 'room-exit';
    if (room.type === 'HALLWAY') return 'room-hallway';
    if (room.type === 'STAIRCASE') return 'room-staircase';

    return this.isRoomAffected(room.id)
      ? 'room-danger'
      : 'room-safe';
  }

  /**
   * Position d'une salle sur le plan SVG (viewBox 600 x 350).
   * Les coordonnées Room (x, y, width, height) du backend sont exprimées dans un repère
   * 100 x 60, comme sur la carte du Front Office. Sans coordonnées valides,
   * les salles sont réparties sur une grille de 3 colonnes.
   */
  roomBox(room: BuildingRoom, index: number): {
    x: number; y: number; width: number; height: number; cx: number; cy: number;
  } {
    const originX = 30;
    const originY = 30;
    const areaWidth = 540;
    const areaHeight = 290;

    const hasCoordinates =
      Number.isFinite(room.x) && Number.isFinite(room.y) &&
      (room.width ?? 0) > 0 && (room.height ?? 0) > 0;

    let x: number;
    let y: number;
    let width: number;
    let height: number;

    if (hasCoordinates) {
      x = originX + (room.x as number) * (areaWidth / 100);
      y = originY + (room.y as number) * (areaHeight / 60);
      width = (room.width as number) * (areaWidth / 100);
      height = (room.height as number) * (areaHeight / 60);
    } else {
      const columns = 3;
      const rows = Math.max(1, Math.ceil(this.selectedFloorRooms.length / columns));
      const cellWidth = areaWidth / columns;
      const cellHeight = areaHeight / rows;
      x = originX + (index % columns) * cellWidth + 6;
      y = originY + Math.floor(index / columns) * cellHeight + 6;
      width = cellWidth - 12;
      height = cellHeight - 12;
    }

    return { x, y, width, height, cx: x + width / 2, cy: y + height / 2 };
  }

  getAffectedRoomCount(): number {
    return this.selectedFloorRooms.filter(
      room => this.isRoomAffected(room.id)
    ).length;
  }

  // ==============================
  // CHARTS
  // ==============================

  @ViewChild('gasCanvas')
  gasCanvas?: ElementRef<HTMLCanvasElement>;

  @ViewChild('temperatureCanvas')
  temperatureCanvas?: ElementRef<HTMLCanvasElement>;

  gasChart: Chart | null = null;
  temperatureChart: Chart | null = null;

  // ==============================
  // SUBSCRIPTIONS
  // ==============================

  private readingsSubscription?: Subscription;
  private realtimeSubscription?: Subscription;

  // ==============================
  // LOAD INCIDENTS
  // ==============================

  loadIncidents(notifyNew = false): void {
    this.incidentService.getIncidents().subscribe({
      next: data => {

        if (!this.initialIncidentsLoaded) {
          data.forEach(incident => {
            this.knownIncidentIds.add(incident.id);
          });

          this.initialIncidentsLoaded = true;
        } else if (notifyNew) {
          data.forEach(incident => {
            if (!this.knownIncidentIds.has(incident.id)) {
              console.log('NOUVEL INCIDENT DÉTECTÉ :', incident);
              this.showIncidentNotification(incident);
              this.knownIncidentIds.add(incident.id);
            }
          });
        }

        this.incidents = data;
        this.incidentError = '';
      },
      error: error => {
        console.error('Erreur de chargement des incidents :', error);
        this.incidentError = 'Impossible de charger les incidents.';
      }
    });
  }

  // ==============================
  // BROWSER NOTIFICATIONS
  // ==============================

  private showIncidentNotification(incident: Incident): void {
    if (!isPlatformBrowser(this.platformId)) return;

    if (!('Notification' in window)) {
      console.error('API Notification non disponible.');
      return;
    }

    if (Notification.permission !== 'granted') {
      console.warn('Autorisation de notification non accordée.');
      return;
    }

    try {
      const title = incident.type === 'GAS_LEAK'
        ? 'Nouvelle fuite de gaz'
        : 'Nouvel incident incendie';

      const notification = new Notification(title, {
        body: `${incident.description}\nGravité : ${incident.severity}`,
        icon: '/favicon.ico',
        tag: `incident-${incident.id}`,
        requireInteraction: true
      });

      notification.onclick = () => {
        window.focus();
        notification.close();
      };

    } catch (error) {
      console.error('Impossible de créer la notification :', error);
    }
  }

  // ==============================
  // API STATUS
  // ==============================

  apiOnline$ = interval(5000).pipe(
    startWith(0),
    switchMap(() =>
      this.readingService.checkApiStatus().pipe(
        catchError(error => {
          console.error('API indisponible :', error);
          return of(false);
        })
      )
    ),
    shareReplay({ bufferSize: 1, refCount: true })
  );

  // ==============================
  // INITIALIZATION
  // ==============================

  ngAfterViewInit(): void {
    this.loadBuilding();
    this.loadIncidents();

    this.readingsSubscription = this.readings$.subscribe(readings => {
      this.currentReadings = readings;
      // Premières mesures arrivées après le chargement des bâtiments : choix par défaut recalculé (sans
      // jamais remplacer un choix de l'administrateur).
      if (!this.buildingChosenByUser && this.buildings.length > 1) {
        const preferred = this.defaultBuilding();
        if (preferred && preferred.id !== this.building?.id) {
          this.applyBuilding(preferred, true);
        }
      }
      this.updateHistoryCharts(readings);
    });

    this.realtimeService.connect();

    // Les mesures temps réel sont intégrées par readings$ ; les actionneurs par
    // ActuatorControlComponent. Seuls les événements "incident" rechargent les incidents
    // (auparavant, chaque mesure déclenchait un GET /api/incidents).
    this.realtimeSubscription =
      this.realtimeService.events$
        .pipe(filter(event => event.kind === 'incident'))
        .subscribe(() => this.loadIncidents(true));

    // Après une coupure WebSocket : rechargement des incidents (et des bâtiments, si l'API
    // était indisponible au démarrage). Les mesures sont couvertes par le polling.
    this.realtimeSubscription.add(
      this.realtimeService.reconnected$.subscribe(() => {
        this.loadIncidents(true);
        this.loadBuilding();
      })
    );
  }

  // ==============================
  // TIMESTAMP
  // ==============================

  private toMilliseconds(timestamp: number): number {
    return timestamp < 1000000000000
      ? timestamp * 1000
      : timestamp;
  }

  // ==============================
  // LATEST READINGS
  // ==============================

  // Clé bâtiment + salle + sensorId : deux Edge peuvent publier le même sensorId
  // dans des salles différentes sans que leurs mesures soient fusionnées.
  private getLatestReadingsBySensor(
    readings: SensorReading[]
  ): SensorReading[] {
    return latestByKey(readings);
  }

  // ==============================
  // HISTORY CHARTS
  // ==============================

  updateHistoryCharts(readings: SensorReading[]): void {
    if (!this.gasCanvas || !this.temperatureCanvas) return;

    this.updateOneChart(
      this.gasCanvas.nativeElement,
      readings,
      'GAS',
      'Gas concentration (ppm)',
      '#ef4444',
      'gas'
    );

    this.updateOneChart(
      this.temperatureCanvas.nativeElement,
      readings,
      'TEMPERATURE',
      'Temperature (°C)',
      '#f59e0b',
      'temperature'
    );
  }

  updateOneChart(
    canvas: HTMLCanvasElement,
    readings: SensorReading[],
    sensorType: string,
    label: string,
    color: string,
    chartType: 'gas' | 'temperature'
  ): void {

    const history = readings
      .filter(reading =>
        reading.type === sensorType &&
        Number.isFinite(reading.timestamp) &&
        Number.isFinite(reading.value)
      )
      .slice()
      .sort((a, b) =>
        this.toMilliseconds(a.timestamp) -
        this.toMilliseconds(b.timestamp)
      );

    const labels = history.map(reading =>
      new Date(this.toMilliseconds(reading.timestamp))
        .toLocaleTimeString()
    );

    const values = history.map(reading => reading.value);

    let chart = chartType === 'gas'
      ? this.gasChart
      : this.temperatureChart;

    if (!chart) {
      chart = new Chart(canvas, {
        type: 'line',
        data: {
          labels,
          datasets: [{
            label,
            data: values,
            borderColor: color,
            backgroundColor: color + '33',
            borderWidth: 2,
            pointRadius: 3,
            pointHoverRadius: 5,
            fill: true,
            tension: 0.3
          }]
        },
        options: {
          responsive: true,
          maintainAspectRatio: false,
          animation: false,
          plugins: {
            legend: {
              display: true,
              labels: { color: '#cbd5e1' }
            }
          },
          scales: {
            x: {
              ticks: {
                color: '#94a3b8',
                maxTicksLimit: 8
              },
              grid: {
                color: 'rgba(148, 163, 184, 0.12)'
              },
              title: {
                display: true,
                text: 'Time',
                color: '#94a3b8'
              }
            },
            y: {
              beginAtZero: true,
              ticks: { color: '#94a3b8' },
              grid: {
                color: 'rgba(148, 163, 184, 0.12)'
              },
              title: {
                display: true,
                text: label,
                color: '#94a3b8'
              }
            }
          }
        }
      });

      if (chartType === 'gas') {
        this.gasChart = chart;
      } else {
        this.temperatureChart = chart;
      }

    } else {
      chart.data.labels = labels;
      chart.data.datasets[0].data = values;
      chart.update('none');
    }
  }

  // ==============================
  // ALERTES PAR MESURE
  // ==============================

  /** Mesure au-delà du seuil du moteur de détection (GAS > 1000 ppm, SMOKE > 300 ppm, TEMPERATURE > 45 °C). */
  /** Score ML en % (0-100), affiché comme indicateur et jamais comme alerte. */
  readonly riskPercent = riskPercent;

  isReadingAlert(reading: SensorReading): boolean {
    return isAlertReading(reading);
  }

  alertTitle(reading: SensorReading): string {
    switch (reading.type) {
      case 'GAS': return 'High gas concentration detected';
      case 'SMOKE': return 'Smoke above alert threshold';
      case 'TEMPERATURE': return 'Temperature above alert threshold';
      default: return 'Abnormal measurement';
    }
  }

  /** Capteur muet depuis plus de STALE_READING_MS (Edge déconnecté ?) : valeur affichée mais signalée. */
  isReadingStale(reading: SensorReading): boolean {
    return isStale(reading, Date.now(), STALE_READING_MS);
  }

  countAlerts(readings: SensorReading[]): number {
    return this.getLatestReadingsBySensor(readings).filter(
      reading => this.isReadingAlert(reading)
    ).length;
  }

  getLatestAlerts(readings: SensorReading[]): SensorReading[] {
    return this.getLatestReadingsBySensor(readings).filter(
      reading => this.isReadingAlert(reading)
    );
  }

  // ==============================
  // SENSOR COUNTS
  // ==============================

  countUniqueSensors(readings: SensorReading[]): number {
    return new Set(
      readings
        .filter(reading => reading.sensorId)
        .map(reading => readingKey(reading))
    ).size;
  }

  countActiveSensors(readings: SensorReading[]): number {
    // A sensor is considered active as soon as a valid reading
    // is present in the received readings stream.
    return this.getLatestReadingsBySensor(readings).filter(
      reading =>
        !!reading.sensorId &&
        Number.isFinite(reading.timestamp) &&
        Number.isFinite(reading.value)
    ).length;
  }

  // (getCurrentValue / getCurrentUnit / getBarWidth retirés : inutilisés par le gabarit, et ils
  // renvoyaient la dernière mesure d'un type tous Edge confondus — trompeur en multi-Edge.)

  // ==============================
  // FILTRES (Edge, salle, capteur ; le bâtiment est celui sélectionné)
  // ==============================

  readonly edgeLabel = edgeLabel;
  readonly UNKNOWN_EDGE_FILTER = UNKNOWN_EDGE_FILTER;
  edgeFilter = '';
  roomFilter = '';
  sensorFilter = '';

  edgeOptions(readings: SensorReading[]): string[] {
    return distinctEdges(readings);
  }

  hasUnknownEdge(readings: SensorReading[]): boolean {
    return readings.some(reading => !reading.edgeId);
  }

  roomOptions(readings: SensorReading[]): string[] {
    return [...new Set(readings
      .filter(reading => this.inCurrentBuilding(reading))
      .map(reading => reading.roomId)
      .filter((room): room is string => !!room))].sort();
  }

  sensorOptions(readings: SensorReading[]): string[] {
    return [...new Set(filterReadings(readings, { roomId: this.roomFilter })
      .filter(reading => this.inCurrentBuilding(reading))
      .map(reading => reading.sensorId))].sort();
  }

  setReadingFilter(kind: 'edge' | 'room' | 'sensor', event: Event): void {
    const value = (event.target as HTMLSelectElement).value;
    if (kind === 'edge') this.edgeFilter = value;
    if (kind === 'room') { this.roomFilter = value; this.sensorFilter = ''; }
    if (kind === 'sensor') this.sensorFilter = value;
  }

  /** Historique filtré (Edge, bâtiment sélectionné, salle, capteur), du plus récent au plus ancien. */
  getFilteredReadings(readings: SensorReading[]): SensorReading[] {
    return this.getSortedReadings(
      filterReadings(readings, { edgeId: this.edgeFilter, roomId: this.roomFilter, sensorId: this.sensorFilter })
        .filter(reading => this.inCurrentBuilding(reading))
    );
  }

  // ==============================
  // SORT READINGS
  // ==============================

  getSortedReadings(readings: SensorReading[]): SensorReading[] {
    return [...readings].sort((a, b) =>
      this.toMilliseconds(b.timestamp) -
      this.toMilliseconds(a.timestamp)
    );
  }

  trackReading(index: number, reading: SensorReading): string {
    return reading.id ||
      `${reading.sensorId}-${reading.timestamp}-${index}`;
  }

  // ==============================
  // INCIDENT ACTIONS
  // ==============================

  acknowledgeIncident(id: string): void {
    this.incidentService.updateStatus(id, 'ACKNOWLEDGED').subscribe({
      next: () => this.loadIncidents(),
      error: error => {
        console.error("Erreur lors de l'acquittement :", error);
        this.incidentError = "Impossible d'acquitter cet incident.";
      }
    });
  }

  resolveIncident(id: string): void {
    this.incidentService.updateStatus(id, 'RESOLVED').subscribe({
      next: () => this.loadIncidents(),
      error: error => {
        console.error('Erreur lors de la résolution :', error);
        this.incidentError = 'Impossible de résoudre cet incident.';
      }
    });
  }

  // ==============================
  // CLEANUP
  // ==============================

  ngOnDestroy(): void {
    this.readingsSubscription?.unsubscribe();
    this.realtimeSubscription?.unsubscribe();

    this.realtimeService.disconnect();

    this.gasChart?.destroy();
    this.temperatureChart?.destroy();
  }
    scrollToSection(event: Event, sectionId: string): void {
    event.preventDefault();

    if (!isPlatformBrowser(this.platformId)) {
      return;
    }

    const section = document.getElementById(sectionId);

    section?.scrollIntoView({
      behavior: 'smooth',
      block: 'start'
    });
  }
  protected logout(): void {
    this.realtimeService.disconnect();
    this.authService.logout();
  }
}
