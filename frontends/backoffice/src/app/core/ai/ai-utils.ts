// Fonctions pures de l'assistant IA (sans dépendance Angular), identiques dans les deux PWA (copie du Front Office) :
// testées par tests/ai-utils.test.ts avec le lanceur de tests intégré à Node (node --test).
//
// Contrat réel du backend (middleware/api, AiResource + AiService) :
//   POST /api/ai/ask               {question, roomId?}  -> 200 {interactionId, answer, toolsUsed, latencyMs, model}
//   POST /api/ai/explain-incident  {incidentId}         -> 200 (même format) | 404 incident inconnu
//   400 champ manquant, 401 jeton absent/expiré, 503 LLM (Ollama) ou données indisponibles.
// Le jeton OAuth2 est ajouté par l'intercepteur HTTP de chaque PWA : jamais dans ce code.

/**
 * Délai maximal d'attente d'une réponse, au-delà duquel la requête est abandonnée côté navigateur.
 * Mesuré en production le 22/12 (llama3.2:3b + MCP, 2 vCPU, 20 questions) : 26 à 200 s, médiane ≈ 74 s ;
 * le backend attend Ollama jusqu'à 180 s par appel. 190 s : ne jamais couper une réponse que le backend
 * peut encore fournir (l'objectif « 60 s » de la feuille de route n'est pas tenu par ce modèle).
 */
export const AI_TIMEOUT_MS = 190_000;

/** Après ce délai, le message d'attente précise que le modèle local peut être lent. */
export const AI_SLOW_NOTICE_MS = 10_000;

export interface AiAnswerLike {
  answer?: unknown;
  model?: unknown;
  toolsUsed?: unknown;
}

/** Forme minimale d'une erreur (HttpErrorResponse, TimeoutError de RxJS ou autre). */
export interface AiErrorLike {
  name?: unknown;
  status?: unknown;
  error?: unknown;
  message?: unknown;
}

export const EMPTY_ANSWER_MESSAGE =
  'Le service IA n’a renvoyé aucune réponse exploitable. Reformulez la question ou réessayez.';

/** Texte de la réponse, ou null si la réponse est vide (jamais de réponse inventée). */
export function answerText(response: AiAnswerLike | null | undefined): string | null {
  const answer = response?.answer;
  return typeof answer === 'string' && answer.trim() ? answer.trim() : null;
}

export function toolsOf(response: AiAnswerLike | null | undefined): string[] {
  const tools = response?.toolsUsed;
  return Array.isArray(tools) ? tools.filter((t): t is string => typeof t === 'string' && t.length > 0) : [];
}

/**
 * Provenance lisible de la réponse :
 * - model « java-verified-* » : valeurs lues dans MongoDB et mises en forme par Java (pas de LLM) ;
 * - sinon le modèle LLM (Ollama), avec les outils appelés (MCP ou outils Java du backend).
 */
export function describeAiSource(response: AiAnswerLike | null | undefined): string {
  const model = typeof response?.model === 'string' && response.model ? response.model : '';
  const tools = toolsOf(response);
  const toolText = tools.length ? ` · outils : ${tools.join(', ')}` : ' · aucun outil appelé';

  if (model.startsWith('java-verified')) {
    return `Données vérifiées MongoDB (${model})${toolText}`;
  }
  return `${model ? `Modèle ${model}` : 'Modèle non indiqué'}${toolText}`;
}

function bodyMessage(body: unknown): string | null {
  if (typeof body === 'object' && body !== null) {
    for (const key of ['error', 'message']) {
      const value = (body as Record<string, unknown>)[key];
      if (typeof value === 'string' && value.trim()) return value.trim();
    }
  }
  return null;
}

/** Message d'erreur en français, distinct pour : délai dépassé, réseau, session, droits, 404, 503, autres. */
export function describeAiError(error: unknown): string {
  const e = (typeof error === 'object' && error !== null ? error : {}) as AiErrorLike;

  if (e.name === 'TimeoutError') {
    return `Le service IA n’a pas répondu en ${Math.round(AI_TIMEOUT_MS / 1000)} s (modèle local surchargé). ` +
      'Réessayez dans un instant ou posez une question plus courte.';
  }

  if (typeof e.status !== 'number') {
    return 'Erreur inattendue pendant l’échange avec le service IA.';
  }

  const detail = bodyMessage(e.error);
  switch (e.status) {
    case 0:
      return 'Impossible de joindre le service IA : vérifiez la connexion réseau.';
    case 401:
      return 'Votre session a expiré. Reconnectez-vous pour utiliser l’assistant.';
    case 403:
      return 'Votre compte n’est pas autorisé à consulter cette information.';
    case 404:
      return detail ? `Élément introuvable : ${detail}` : 'Élément introuvable.';
    case 400:
      return detail ? `Requête refusée : ${detail}` : 'Requête refusée par le service IA.';
    case 503:
      return detail ? `Service IA momentanément indisponible : ${detail}` : 'Service IA momentanément indisponible.';
    default:
      return detail
        ? `Le service IA a renvoyé une erreur HTTP ${e.status} : ${detail}`
        : `Le service IA a renvoyé une erreur HTTP ${e.status}.`;
  }
}

/** Message d'attente, selon le temps écoulé. */
export function thinkingMessage(elapsedMs: number): string {
  const seconds = Math.max(0, Math.floor(elapsedMs / 1000));
  return elapsedMs >= AI_SLOW_NOTICE_MS
    ? `L’IA réfléchit… ${seconds} s (le modèle hébergé sur AWS peut mettre jusqu’à 3 minutes ; « Annuler » reste possible).`
    : `L’IA réfléchit… ${seconds} s`;
}

/** Salle citée dans la question (« salle 201 », « room-201 »), reconnue comme le fait le backend (AiService). */
const ROOM_IN_QUESTION = /\b(?:salle|room)\s*-?\s*(\d+)\b/i;

/**
 * Salle à envoyer avec la question (champ roomId de /api/ai/ask). Le backend donne la priorité au roomId reçu :
 * si la question cite elle-même une salle, rien n'est envoyé (la salle de la question fait foi) ; sinon la salle
 * du profil, au format canonique (« room-101 » -> « 101 »).
 */
export function roomForQuestion(question: string, preferredRoom?: string | null): string | undefined {
  if (ROOM_IN_QUESTION.test(question)) return undefined;
  const room = (preferredRoom ?? '').trim().replace(/^room-/i, '');
  return /^\d+$/.test(room) ? room : undefined;
}
