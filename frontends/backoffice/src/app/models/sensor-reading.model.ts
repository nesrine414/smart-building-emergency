
export interface SensorReading {
  id?: string;
  buildingId?: string;
  roomId?: string;
  sensorId: string;
  type: 'GAS' | 'SMOKE' | 'TEMPERATURE' | 'HUMIDITY' | 'MOTION';
  timestamp: number;
  value: number;
  unit: string;
  /** Edge émetteur (pi-etage-1...) ; null/absent : mesure antérieure à edgeId (source inconnue). */
  edgeId?: string | null;
}
