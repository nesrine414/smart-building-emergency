import { Component, signal, computed, inject } from '@angular/core';
import { BuildingService } from '../../core/services/building.service';
import { AlertService } from '../../core/services/alert.service';
import { BuildingView } from '../../core/models';
import { ReadingService } from '../../core/services/reading.service';
import { pickDefaultBuildingId } from '../../core/realtime/realtime-utils';

@Component({
  selector: 'app-building-map',
  templateUrl: './building-map.html',
  styleUrl: './building-map.scss'
})
export class BuildingMap {
  private readonly buildingService = inject(BuildingService);
  private readonly alertService = inject(AlertService);
  private readonly readingService = inject(ReadingService);

  protected readonly buildings = this.buildingService.buildings;
  protected readonly alerts = this.alertService.alerts;

  protected readonly selectedBuildingId = signal<string | null>(null);
  protected readonly selectedFloorLevel = signal<number>(1);
  protected readonly selectedRoomId = signal<string | null>(null);

  // Sans choix explicite (ou si l'identifiant n'existe pas dans les données réelles) : le bâtiment qui reçoit
  // les mesures les plus récentes, sinon le premier avec des salles (pickDefaultBuildingId), puis le premier.
  protected readonly defaultBuildingId = computed(() => pickDefaultBuildingId(
    this.buildings().map(b => ({ id: b.id, roomCount: b.floors.reduce((n, f) => n + (f.rooms?.length ?? 0), 0) })),
    this.readingService.readings()
  ));

  protected readonly selectedBuilding = computed<BuildingView | undefined>(() => {
    const list = this.buildings();
    return list.find(b => b.id === this.selectedBuildingId())
      ?? list.find(b => b.id === this.defaultBuildingId())
      ?? list[0];
  });

  protected readonly activeBuildingId = computed(() => this.selectedBuilding()?.id ?? null);

  protected readonly selectedFloor = computed(() => {
    const floors = this.selectedBuilding()?.floors ?? [];
    return floors.find(floor => floor.level === this.selectedFloorLevel()) ?? floors[0];
  });

  protected readonly activeFloorLevel = computed(() => this.selectedFloor()?.level ?? null);

  protected readonly selectedRoom = computed(() =>
    this.selectedFloor()?.rooms.find(room => room.id === this.selectedRoomId())
  );

  protected readonly floorAlerts = computed(() => {
    const floor = this.selectedFloor();
    if (!floor) return [];

    const roomIds = new Set(floor.rooms.map(room => room.id));

    return this.alerts().filter(alert =>
      alert.buildingId === this.activeBuildingId() &&
      alert.status === 'ACTIVE' &&
      !!alert.roomId &&
      roomIds.has(alert.roomId)
    );
  });

  selectBuilding(id: string): void {
    this.selectedBuildingId.set(id);
    this.selectedRoomId.set(null);

    const building = this.buildings().find(item => item.id === id);
    if (building?.floors.length) {
      this.selectedFloorLevel.set(building.floors[0].level);
    }
  }

  selectFloor(level: number): void {
    this.selectedFloorLevel.set(level);
    this.selectedRoomId.set(null);
  }

  selectRoom(id: string): void {
    this.selectedRoomId.set(
      this.selectedRoomId() === id ? null : id
    );
  }

  getRoomAlerts(roomId: string) {
    return this.alerts().filter(alert =>
      alert.buildingId === this.activeBuildingId() &&
      alert.roomId === roomId &&
      alert.status === 'ACTIVE'
    );
  }

  getRoomStatusClass(roomId: string): string {
    const roomAlerts = this.getRoomAlerts(roomId);

    if (roomAlerts.length === 0) return 'room-safe';

    return roomAlerts.some(alert => alert.severity === 'CRITICAL')
      ? 'room-critical'
      : 'room-warning';
  }

  getAlertIcon(type: string): string {
    switch (type) {
      case 'FIRE': return 'FIRE';
      case 'GAS_LEAK': return 'GAS';
      case 'SMOKE': return 'SMOKE';
      default: return 'ALERT';
    }
  }
}