
export interface Building {
  id: string;
  name: string;
  address: string;
  floors: BuildingFloor[];
}

export interface BuildingFloor {
  id: string;
  name: string;
  level?: number;
  rooms: BuildingRoom[];
}

export interface BuildingRoom {
  id: string;
  name: string;
  type: 'OFFICE' | 'HALLWAY' | 'EXIT' | 'STAIRCASE' | 'OTHER';

  // Champs de l'entité Room du backend (GET /api/buildings/{id}/rooms).
  buildingId?: string;
  roomNumber?: string;
  floor?: number;
  x?: number;
  y?: number;
  width?: number;
  height?: number;
  exit?: string;
}

/** Réponses REST brutes (entités Building et Room de middleware/core). */
export interface ApiBuilding {
  id: string;
  name: string;
  address: string;
  floors: number;
}

export interface ApiRoom {
  id: string;
  buildingId: string;
  roomNumber: string;
  floor: number;
  x: number;
  y: number;
  width: number;
  height: number;
  exit: string;
}
