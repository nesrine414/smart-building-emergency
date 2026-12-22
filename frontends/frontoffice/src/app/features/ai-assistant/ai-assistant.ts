import {
  Component,
  ElementRef,
  OnDestroy,
  computed,
  PLATFORM_ID,
  inject,
  signal,
  viewChild
} from '@angular/core';
import { isPlatformBrowser, DatePipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { Observable, Subscription, firstValueFrom, timeout } from 'rxjs';
import { FormsModule } from '@angular/forms';
import { AuthService } from '../../core/auth/auth.service';
import { environment } from '../../../environments/environment';
import { IncidentService } from '../../core/services/incident.service';
import { Incident } from '../../core/models';
import {
  AI_TIMEOUT_MS,
  EMPTY_ANSWER_MESSAGE,
  answerText,
  describeAiError,
  describeAiSource,
  roomForQuestion,
  thinkingMessage,
  toolsOf
} from '../../core/ai/ai-utils';

type FeedbackVote = 'UP' | 'DOWN';

interface ChatMessage {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  timestamp: Date;
  interactionId?: string;
  toolsUsed?: string[];
  latencyMs?: number;
  model?: string;
  vote?: FeedbackVote;
  feedbackChoice?: FeedbackVote;
  feedbackComment?: string;
  feedbackError?: string;
  /** Provenance lisible : données vérifiées MongoDB, modèle LLM et outils (MCP ou Java). */
  source?: string;
  empty?: boolean;
}

interface AiAskResponse {
  interactionId: string;
  answer: string;
  toolsUsed?: string[];
  latencyMs?: number;
  model?: string;
}

interface LocationPreference {
  roomId?: string;
}

interface FeedbackRequest {
  interactionId: string;
  vote: FeedbackVote;
  comment?: string;
}

@Component({
  selector: 'app-ai-assistant',
  imports: [FormsModule, DatePipe],
  templateUrl: './ai-assistant.html',
  styleUrl: './ai-assistant.scss'
})
export class AiAssistant implements OnDestroy {
  private readonly authService = inject(AuthService);
  private readonly http = inject(HttpClient);
  private readonly platformId = inject(PLATFORM_ID);
  private readonly incidentService = inject(IncidentService);

  /** Incidents non résolus du périmètre de l'occupant (filtrés par le backend). */
  protected readonly openIncidents = computed(() =>
    this.incidentService.incidents().filter(incident => incident.status !== 'RESOLVED')
  );

  /** Message d'attente (« L'IA réfléchit… N s ») et requête en cours, annulable. */
  protected readonly thinking = signal('');
  private pending?: Subscription;
  private ticker?: ReturnType<typeof setInterval>;

  private readonly chatContainer = viewChild<ElementRef>('chatContainer');

  protected readonly user = this.authService.user;
  protected readonly userInput = signal('');
  protected readonly isTyping = signal(false);
  protected readonly feedbackBusy = signal<string | null>(null);

  protected readonly currentRoomId = signal<string | null>(
    this.readPreferredRoom()
  );

  protected readonly quickActions = [
    {
      label: 'État de l’étage 2',
      // Salle 201 citée : données vérifiées (MongoDB) en moins d'une seconde, sans dépendre du LLM.
      prompt: 'État de l’étage 2 : quelles sont les dernières mesures de la salle 201 ?'
    },
    {
      label: 'Mesures salle 101',
      prompt: 'Quelles sont les dernières mesures de la salle 101 ?'
    },
    {
      label: 'Capteurs à risque',
      prompt: 'Quels capteurs présentent un niveau de risque élevé ?'
    },
    {
      label: 'État de sécurité',
      prompt: 'Quel est l’état de sécurité actuel de mon bâtiment ?'
    },
    {
      label: 'Évacuation',
      prompt: 'Quelles sont les consignes officielles d’évacuation pour ma salle ?'
    },
    {
      label: 'Analyse des risques',
      prompt: 'Quels risques sont signalés dans ma salle selon les données disponibles ?'
    },
    {
      label: 'Conseils de sécurité',
      prompt: 'Quelles précautions de sécurité dois-je prendre ?'
    }
  ];

  protected readonly messages = signal<ChatMessage[]>([
    {
      id: 'welcome',
      role: 'assistant',
      content:
        'Bonjour ! Je suis votre assistant de sécurité du bâtiment. ' +
        'Je peux vous aider à consulter les informations disponibles, ' +
        'les mesures des capteurs et les consignes d’évacuation. ' +
        'Suivez toujours les alarmes et les procédures officielles.',
      timestamp: new Date()
    }
  ]);

  private readPreferredRoom(): string | null {
    if (!isPlatformBrowser(this.platformId)) {
      return null;
    }

    try {
      const raw = localStorage.getItem('smart-building-location-preference');

      if (!raw) {
        return null;
      }

      const preference = JSON.parse(raw) as LocationPreference;

      return typeof preference.roomId === 'string' && preference.roomId.trim()
        ? preference.roomId.trim()
        : null;
    } catch {
      return null;
    }
  }

  sendMessage(): void {
    const question = this.userInput().trim();

    if (!question || this.isTyping()) {
      return;
    }

    this.addUserMessage(question);
    this.userInput.set('');

    if (!this.authService.getToken()) {
      this.addAssistantMessage(
        'Votre session a expiré ou vous n’êtes pas connecté. Veuillez vous reconnecter.'
      );
      return;
    }

    // La salle provient uniquement du profil enregistré.
    const roomId = this.readPreferredRoom();
    this.currentRoomId.set(roomId);

    const payload: { question: string; roomId?: string } = { question };
    // La salle citée dans la question l'emporte sur celle du profil (le backend privilégie roomId).
    const room = roomForQuestion(question, roomId);
    if (room) {
      payload.roomId = room;
    }

    // AuthInterceptor ajoute automatiquement le JWT.
    this.run(this.http.post<AiAskResponse>(`${environment.apiUrl}/ai/ask`, payload));
  }

  /** « Pourquoi cet incident ? » : POST /api/ai/explain-incident (incident du périmètre de l'occupant). */
  explainIncident(incident: Incident): void {
    if (this.isTyping()) {
      return;
    }

    this.addUserMessage(
      `Pourquoi cet incident ? (${incident.type}, salle ${incident.roomId ?? '?'})`
    );
    this.run(
      this.http.post<AiAskResponse>(`${environment.apiUrl}/ai/explain-incident`, {
        incidentId: incident.id
      })
    );
  }

  /** Abandonne la question en cours ; le reste de l'application reste utilisable pendant l'attente. */
  cancel(): void {
    if (!this.pending || this.pending.closed) {
      return;
    }
    this.pending.unsubscribe();
    this.finish();
    this.addAssistantMessage('Question annulée.');
  }

  ngOnDestroy(): void {
    this.pending?.unsubscribe();
    this.finish();
  }

  private run(request: Observable<AiAskResponse>): void {
    this.isTyping.set(true);
    const started = Date.now();
    this.thinking.set(thinkingMessage(0));
    this.ticker = setInterval(() => this.thinking.set(thinkingMessage(Date.now() - started)), 1000);
    this.scrollToBottom();

    this.pending = request.pipe(timeout({ first: AI_TIMEOUT_MS })).subscribe({
      next: response => {
        const answer = answerText(response);
        this.messages.update(items => [
          ...items,
          {
            id: 'msg-' + Date.now(),
            role: 'assistant',
            content: answer ?? EMPTY_ANSWER_MESSAGE,
            empty: answer === null,
            timestamp: new Date(),
            interactionId: response?.interactionId,
            toolsUsed: toolsOf(response),
            latencyMs: response?.latencyMs,
            model: response?.model,
            source: describeAiSource(response)
          }
        ]);
      },
      error: (error: unknown) => {
        this.finish();
        this.addAssistantMessage(describeAiError(error));
      },
      complete: () => this.finish()
    });
  }

  private finish(): void {
    this.pending = undefined;
    this.isTyping.set(false);
    this.thinking.set('');
    if (this.ticker) {
      clearInterval(this.ticker);
      this.ticker = undefined;
    }
    this.scrollToBottom();
  }

  private addUserMessage(content: string): void {
    this.messages.update(items => [
      ...items,
      { id: 'msg-' + Date.now() + '-u', role: 'user', content, timestamp: new Date() }
    ]);
    this.scrollToBottom();
  }

  sendQuickAction(prompt: string): void {
    this.userInput.set(prompt);
    void this.sendMessage();
  }

  showNegativeFeedback(messageId: string): void {
    this.updateMessage(messageId, {
      feedbackChoice: 'DOWN',
      feedbackError: undefined
    });
  }

  setFeedbackComment(messageId: string, comment: string): void {
    this.updateMessage(messageId, { feedbackComment: comment });
  }

  async submitFeedback(
    message: ChatMessage,
    vote: FeedbackVote
  ): Promise<void> {
    if (!message.interactionId || message.vote || this.feedbackBusy()) {
      return;
    }

    this.feedbackBusy.set(message.id);

    try {
      const payload: FeedbackRequest = {
        interactionId: message.interactionId,
        vote
      };

      const comment = message.feedbackComment?.trim();

      if (vote === 'DOWN' && comment) {
        payload.comment = comment;
      }

      // POST /api/ai/feedback ; reponse attendue : HTTP 204.
      await firstValueFrom(
        this.http.post<void>(
          `${environment.apiUrl}/ai/feedback`,
          payload
        )
      );

      this.updateMessage(message.id, {
        vote,
        feedbackChoice: undefined,
        feedbackError: undefined
      });
    } catch (error: unknown) {
      this.updateMessage(message.id, {
        feedbackError: this.getErrorMessage(error)
      });
    } finally {
      this.feedbackBusy.set(null);
    }
  }

  private updateMessage(
    id: string,
    changes: Partial<ChatMessage>
  ): void {
    this.messages.update(items =>
      items.map(message =>
        message.id === id ? { ...message, ...changes } : message
      )
    );
  }

  private addAssistantMessage(content: string): void {
    this.messages.update(items => [
      ...items,
      {
        id: 'msg-' + Date.now(),
        role: 'assistant',
        content,
        timestamp: new Date()
      }
    ]);
  }

  private getErrorMessage(error: unknown): string {
    return describeAiError(error);
  }

  private scrollToBottom(): void {
    setTimeout(() => {
      const element = this.chatContainer()?.nativeElement;

      if (element) {
        element.scrollTop = element.scrollHeight;
      }
    }, 50);
  }
}