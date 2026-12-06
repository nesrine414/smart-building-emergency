
import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable, forkJoin, map, of, switchMap } from 'rxjs';

import {
  ApiBuilding,
  ApiRoom,
  Building,
  BuildingFloor
} from '../models/building.model';
import { environment } from '../../environments/environment';

@Injectable({
  providedIn: 'root'
})
export class BuildingService {
  private readonly http = inject(HttpClient);
  private readonly apiUrl = `${environment.apiUrl}/buildings`;

  // Données de démonstration, utilisées uniquement si environment.useMock est vrai.
  private readonly mockBuildings: Building[] = [
    {
      id: 'building-1',
      name: 'Smart Building',
      address: 'Main Building',
      floors: [
        {
          id: 'floor-0',
          name: 'Ground Floor',
          rooms: [
            { id: 'room-101', name: 'Office 101', type: 'OFFICE' },
            { id: 'room-102', name: 'Office 102', type: 'OFFICE' },
            { id: 'room-103', name: 'Office 103', type: 'OFFICE' }
          ]
        }
      ]
    }
  ];

  /**
   * Bâtiments réels : GET /api/buildings puis GET /api/buildings/{id}/rooms,
   * salles regroupées par étage (Room.floor). Auparavant, ce service renvoyait
   * un bâtiment codé en dur : la carte et les actionneurs visaient des salles fictives.
   */
  getBuildings(): Observable<Building[]> {
    if (environment.useMock) {
      return of(this.mockBuildings);
    }

    return this.http.get<ApiBuilding[]>(this.apiUrl).pipe(
      switchMap(buildings => {
        if (!buildings?.length) {
          return of([] as Building[]);
        }

        return forkJoin(
          buildings.map(building =>
            this.http
              .get<ApiRoom[]>(`${this.apiUrl}/${encodeURIComponent(building.id)}/rooms`)
              .pipe(map(rooms => this.toBuilding(building, rooms ?? [])))
          )
        );
      })
    );
  }

  getBuildingById(id: string): Observable<Building | undefined> {
    return this.getBuildings().pipe(
      map(buildings => buildings.find(building => building.id === id))
    );
  }

  private toBuilding(building: ApiBuilding, rooms: ApiRoom[]): Building {
    const levels = new Set<number>();

    for (let level = 1; level <= (building.floors ?? 0); level++) {
      levels.add(level);
    }
    rooms.forEach(room => levels.add(room.floor));

    const floors: BuildingFloor[] = Array.from(levels)
      .sort((a, b) => a - b)
      .map(level => ({
        id: `floor-${level}`,
        name: `Floor ${level}`,
        level,
        rooms: rooms
          .filter(room => room.floor === level)
          .sort((a, b) => a.roomNumber.localeCompare(b.roomNumber, undefined, { numeric: true }))
          .map(room => ({
            ...room,
            name: `Office ${room.roomNumber}`,
            type: 'OFFICE' as const
          }))
      }));

    return {
      id: building.id,
      name: building.name,
      address: building.address,
      floors
    };
  }
}
