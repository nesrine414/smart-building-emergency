// Connexion WebSocket avec reconnexion exponentielle, sans dépendance Angular ni RxJS :
// partagée par les services temps réel des deux PWA et testée par tests/realtime-utils.test.ts
// (socket et minuteries simulées).

import { type ParsedRealtimeMessage, parseRealtimeMessage } from './realtime-utils';

/** Sous-ensemble de l'API WebSocket du navigateur utilisé ici (permet une socket simulée en test). */
export interface SocketLike {
  readyState: number;
  onopen: ((event: unknown) => void) | null;
  onmessage: ((event: { data: unknown }) => void) | null;
  onclose: ((event: { code?: number; reason?: string }) => void) | null;
  onerror: ((event: unknown) => void) | null;
  close(code?: number, reason?: string): void;
}

const CONNECTING = 0;
const OPEN = 1;

export interface ReconnectingSocketOptions {
  /** URL complète, token compris, recalculée à chaque tentative ; null : pas de session, pas de connexion. */
  url: () => string | null;
  onMessage: (message: ParsedRealtimeMessage) => void;
  onStatus?: (connected: boolean) => void;
  /** Message illisible ou mal formé : ignoré, la connexion reste ouverte. Le contenu n'est pas transmis. */
  onInvalidMessage?: () => void;
  createSocket?: (url: string) => SocketLike;
  setTimer?: (callback: () => void, delayMs: number) => unknown;
  clearTimer?: (handle: unknown) => void;
  initialDelayMs?: number;
  maxDelayMs?: number;
}

export class ReconnectingSocket {
  private socket: SocketLike | null = null;
  private timer: unknown = null;
  private delay: number;
  private stopped = false;
  private isConnected = false;

  private readonly createSocket: (url: string) => SocketLike;
  private readonly setTimer: (callback: () => void, delayMs: number) => unknown;
  private readonly clearTimer: (handle: unknown) => void;
  private readonly initialDelay: number;
  private readonly maxDelay: number;

  private readonly options: ReconnectingSocketOptions;

  // Pas de « parameter property » : syntaxe non supportée par l'exécution TypeScript native de Node.
  constructor(options: ReconnectingSocketOptions) {
    this.options = options;
    this.createSocket = options.createSocket ?? (url => new WebSocket(url) as unknown as SocketLike);
    this.setTimer = options.setTimer ?? ((callback, delayMs) => setTimeout(callback, delayMs));
    this.clearTimer = options.clearTimer ?? (handle => clearTimeout(handle as ReturnType<typeof setTimeout>));
    this.initialDelay = options.initialDelayMs ?? 1000;
    this.maxDelay = options.maxDelayMs ?? 30000;
    this.delay = this.initialDelay;
  }

  get connected(): boolean {
    return this.isConnected;
  }

  /** Délai de la prochaine tentative programmée (null si aucune). Exposé pour les tests. */
  get scheduledDelay(): number | null {
    return this.timer === null ? null : this.delay;
  }

  /**
   * Ouvre la connexion si elle ne l'est pas déjà (aucune connexion en double).
   * Renvoie false si aucune URL n'est disponible (pas de token).
   */
  connect(): boolean {
    this.stopped = false;

    if (this.socket && (this.socket.readyState === CONNECTING || this.socket.readyState === OPEN)) {
      return true;
    }

    if (this.timer !== null) {
      this.clearTimer(this.timer);
      this.timer = null;
    }

    const url = this.options.url();
    if (!url) {
      return false;
    }

    let socket: SocketLike;
    try {
      socket = this.createSocket(url);
    } catch {
      this.scheduleReconnect();
      return true;
    }

    this.socket = socket;

    socket.onopen = () => {
      if (this.socket !== socket) return;
      this.delay = this.initialDelay;
      this.setConnected(true);
    };

    socket.onmessage = event => {
      if (this.socket !== socket) return;
      const message = parseRealtimeMessage(event.data);
      if (message === null) {
        this.options.onInvalidMessage?.();
        return;
      }
      this.options.onMessage(message);
    };

    // L'événement d'erreur n'est jamais transmis : sa cible contient l'URL, donc le JWT.
    socket.onerror = () => undefined;

    socket.onclose = () => {
      if (this.socket !== socket) return;
      this.socket = null;
      this.setConnected(false);
      if (!this.stopped) this.scheduleReconnect();
    };

    return true;
  }

  disconnect(): void {
    this.stopped = true;

    if (this.timer !== null) {
      this.clearTimer(this.timer);
      this.timer = null;
    }

    const socket = this.socket;
    this.socket = null;

    if (socket && (socket.readyState === CONNECTING || socket.readyState === OPEN)) {
      socket.close(1000, 'client disconnect');
    }

    this.setConnected(false);
    this.delay = this.initialDelay;
  }

  private scheduleReconnect(): void {
    if (this.stopped || this.timer !== null) return;

    this.timer = this.setTimer(() => {
      this.timer = null;
      this.delay = Math.min(this.delay * 2, this.maxDelay);
      this.connect();
    }, this.delay);
  }

  private setConnected(value: boolean): void {
    if (this.isConnected === value) return;
    this.isConnected = value;
    this.options.onStatus?.(value);
  }
}
