import { Component, Input, OnDestroy, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Observable, Subscription } from 'rxjs';

import {
  EMPTY_ANSWER_MESSAGE,
  answerText,
  describeAiError,
  describeAiSource,
  roomForQuestion,
  thinkingMessage,
  toolsOf
} from '../../core/ai/ai-utils';

import { Incident } from '../../models/incident.model';
import {
  AiService,
  AiResponse,
  AiStats,
  AiInteraction
} from '../../services/ai.service';

interface AiMessage {
  interactionId: string;
  question: string;
  answer: string;
  toolsUsed: string[];
  model: string;
  latencyMs: number;
  comment: string;
  vote: string | null;
  feedbackSending: boolean;
  feedbackMessage: string;
  /** Provenance lisible : données vérifiées MongoDB, modèle LLM et outils (MCP ou Java). */
  source: string;
  /** Réponse vide renvoyée par le backend (affichée comme telle, jamais complétée). */
  empty: boolean;
}

@Component({
  selector: 'app-ai-assistant',
  standalone: true,
  imports: [FormsModule, DatePipe],
  templateUrl: './ai-assistant.html',
  styleUrl: './ai-assistant.scss'
})
export class AiAssistantComponent implements OnInit, OnDestroy {
  @Input() incidents: Incident[] = [];

  private readonly aiService = inject(AiService);

  question = '';
  roomId = '';
  selectedIncidentId = '';

  messages: AiMessage[] = [];

  sending = false;
  errorMessage = '';
  /** Question en cours et message d'attente (« L'IA réfléchit… N s »). */
  pendingPrompt = '';
  thinking = '';

  private pending?: Subscription;
  private ticker?: ReturnType<typeof setInterval>;

  stats: AiStats | null = null;
  interactions: AiInteraction[] = [];
  monitoringError = '';
  monitoringLoading = false;

  ngOnInit(): void {
    this.refreshMonitoring();
  }

  ngOnDestroy(): void {
    this.cancel();
  }

  /** Abandonne la question en cours (la page reste utilisable pendant l'attente). */
  cancel(): void {
    if (!this.pending || this.pending.closed) {
      return;
    }
    this.pending.unsubscribe();
    this.finishRequest();
    this.errorMessage = 'Question annulée.';
  }

  private finishRequest(): void {
    this.pending = undefined;
    this.sending = false;
    this.pendingPrompt = '';
    this.thinking = '';
    if (this.ticker) {
      clearInterval(this.ticker);
      this.ticker = undefined;
    }
  }

  /** Questions de démonstration (feuille de route) ; « Pourquoi cet incident ? » passe par « Expliquer ». */
  readonly quickQuestions = [
    'État de l’étage 2 : quelles sont les dernières mesures de la salle 201 ?',
    'Quelles sont les dernières mesures de la salle 101 ?',
    'Quel est le score de risque de la salle 201 ?',
    'Quels capteurs présentent un niveau de risque élevé ?'
  ];

  askQuick(question: string): void {
    if (this.sending) {
      return;
    }
    this.question = question;
    this.ask();
  }

  ask(): void {
    const question = this.question.trim();

    if (!question || this.sending) {
      return;
    }

    const roomId = this.roomId.trim();

    this.executeRequest(
      question,
      // La salle citée dans la question l'emporte sur le champ « Salle concernée ».
      this.aiService.askQuestion(question, roomForQuestion(question, roomId)),
      () => {
        this.question = '';
      }
    );
  }

  explainSelectedIncident(): void {
    if (!this.selectedIncidentId || this.sending) {
      return;
    }

    const incident = this.incidents.find(
      item => item.id === this.selectedIncidentId
    );

    if (!incident) {
      this.errorMessage = 'Incident sélectionné introuvable.';
      return;
    }

    const prompt = `Explication de l'incident ${incident.id} - ${incident.type}`;

    this.executeRequest(
      prompt,
      this.aiService.explainIncident(incident.id)
    );
  }

  private executeRequest(
    prompt: string,
    request: Observable<AiResponse>,
    onSuccess?: () => void
  ): void {
    this.sending = true;
    this.errorMessage = '';
    this.pendingPrompt = prompt;
    const started = Date.now();
    this.thinking = thinkingMessage(0);
    this.ticker = setInterval(() => {
      this.thinking = thinkingMessage(Date.now() - started);
    }, 1000);

    this.pending = request.subscribe({
      next: response => {
        const answer = answerText(response);
        this.messages = [
          ...this.messages,
          {
            interactionId: response?.interactionId ?? '',
            question: prompt,
            answer: answer ?? EMPTY_ANSWER_MESSAGE,
            toolsUsed: toolsOf(response),
            model: typeof response?.model === 'string' ? response.model : '',
            latencyMs: response?.latencyMs ?? 0,
            comment: '',
            vote: null,
            feedbackSending: false,
            feedbackMessage: '',
            source: describeAiSource(response),
            empty: answer === null
          }
        ];

        onSuccess?.();
        this.refreshMonitoring();
      },
      error: error => {
        this.finishRequest();
        this.errorMessage = describeAiError(error);
      },
      complete: () => this.finishRequest()
    });
  }

  submitFeedback(message: AiMessage, vote: 'UP' | 'DOWN'): void {
    if (message.feedbackSending || message.vote) {
      return;
    }

    message.feedbackSending = true;
    message.feedbackMessage = '';

    this.aiService.submitFeedback(
      message.interactionId,
      vote,
      message.comment
    ).subscribe({
      next: () => {
        message.vote = vote;
        message.feedbackMessage = 'Merci pour votre évaluation.';
        this.refreshMonitoring();
      },
      error: error => {
        message.feedbackMessage =
          error?.error?.error ??
          'Impossible d’enregistrer cette évaluation.';
      },
      complete: () => {
        message.feedbackSending = false;
      }
    }).add(() => {
      message.feedbackSending = false;
    });
  }

  refreshMonitoring(): void {
    this.monitoringLoading = true;
    this.monitoringError = '';

    let pending = 2;

    const finish = (): void => {
      pending--;

      if (pending === 0) {
        this.monitoringLoading = false;
      }
    };

    this.aiService.getStats().subscribe({
      next: data => {
        this.stats = data;
      },
      error: () => {
        this.monitoringError =
          'Impossible de charger les statistiques IA.';
        finish();
      },
      complete: finish
    });

    this.aiService.getInteractions().subscribe({
      next: data => {
        this.interactions = data ?? [];
      },
      error: () => {
        this.monitoringError =
          'Impossible de charger l’historique des interactions IA.';
        finish();
      },
      complete: finish
    });
  }
}
