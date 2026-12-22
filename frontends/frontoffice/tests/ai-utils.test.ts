// Tests unitaires de l'assistant IA (fonctions pures). Lancement : npm run test:realtime
// Les réponses ci-dessous imitent le format réel de AiService.java ; elles ne valident pas Ollama.
import { test } from 'node:test';
import assert from 'node:assert/strict';

import {
  AI_SLOW_NOTICE_MS,
  AI_TIMEOUT_MS,
  answerText,
  describeAiError,
  describeAiSource,
  thinkingMessage,
  toolsOf
} from '../src/app/core/ai/ai-utils.ts';

test('délai maximal : au-delà des 180 s du backend (réponses Ollama mesurées jusqu’à 200 s), au plus 4 min', () => {
  assert.ok(AI_TIMEOUT_MS > 180_000 && AI_TIMEOUT_MS <= 240_000);
});

test('réponse vide, blanche ou absente : null (aucune réponse inventée)', () => {
  assert.equal(answerText({ answer: '' }), null);
  assert.equal(answerText({ answer: '   ' }), null);
  assert.equal(answerText({}), null);
  assert.equal(answerText(null), null);
  assert.equal(answerText({ answer: 42 }), null);
  assert.equal(answerText({ answer: '  Salle 101 : normal. ' }), 'Salle 101 : normal.');
});

test('outils : seules les chaînes non vides sont gardées', () => {
  assert.deepEqual(toolsOf({ toolsUsed: ['get_active_incidents', '', 3, null] }), ['get_active_incidents']);
  assert.deepEqual(toolsOf({ toolsUsed: 'x' }), []);
});

test('provenance : données vérifiées Java distinguées du LLM et des outils MCP', () => {
  assert.equal(
    describeAiSource({ model: 'java-verified-readings', toolsUsed: ['getRecentReadings'] }),
    'Données vérifiées MongoDB (java-verified-readings) · outils : getRecentReadings'
  );
  assert.equal(
    describeAiSource({ model: 'llama3.2:3b', toolsUsed: ['get_active_incidents'] }),
    'Modèle llama3.2:3b · outils : get_active_incidents'
  );
  assert.equal(describeAiSource({ model: 'llama3.2:3b', toolsUsed: [] }), 'Modèle llama3.2:3b · aucun outil appelé');
  assert.equal(describeAiSource({}), 'Modèle non indiqué · aucun outil appelé');
});

test('erreurs : délai dépassé (TimeoutError de RxJS)', () => {
  assert.match(describeAiError({ name: 'TimeoutError', message: 'Timeout has occurred' }), /n’a pas répondu en 190 s/);
});

test('erreurs : réseau (status 0), session (401), droits (403)', () => {
  assert.match(describeAiError({ status: 0 }), /connexion réseau/);
  assert.match(describeAiError({ status: 401 }), /session a expiré/);
  assert.match(describeAiError({ status: 403 }), /pas autorisé/);
});

test('erreurs : le message du backend est repris (404, 400, 503, 500)', () => {
  assert.equal(describeAiError({ status: 404, error: { error: 'Incident introuvable : x' } }),
    'Élément introuvable : Incident introuvable : x');
  assert.equal(describeAiError({ status: 400, error: { error: 'question est obligatoire' } }),
    'Requête refusée : question est obligatoire');
  assert.match(describeAiError({ status: 503, error: { error: 'Ollama indisponible' } }), /indisponible : Ollama indisponible/);
  assert.equal(describeAiError({ status: 500 }), 'Le service IA a renvoyé une erreur HTTP 500.');
  assert.equal(describeAiError({ status: 502, error: '<html>' }), 'Le service IA a renvoyé une erreur HTTP 502.');
});

test('erreurs : objet inconnu', () => {
  assert.match(describeAiError(new Error('x')), /inattendue/);
  assert.match(describeAiError(undefined), /inattendue/);
});

test('message d’attente : secondes écoulées, avertissement après 10 s', () => {
  assert.equal(thinkingMessage(3_400), 'L’IA réfléchit… 3 s');
  assert.match(thinkingMessage(AI_SLOW_NOTICE_MS + 2_000), /12 s .*jusqu’à 3 minutes/);
  assert.equal(thinkingMessage(-5), 'L’IA réfléchit… 0 s');
});

import { roomForQuestion } from '../src/app/core/ai/ai-utils.ts';

test('salle envoyée : la salle citée dans la question l’emporte sur celle du profil', () => {
  assert.equal(roomForQuestion('État de l’étage 2 : dernières mesures de la salle 201 ?', 'room-101'), undefined);
  assert.equal(roomForQuestion('Dernières mesures de room-301', '101'), undefined);
  assert.equal(roomForQuestion('Quelles consignes d’évacuation ?', 'room-101'), '101');
  assert.equal(roomForQuestion('Quelles consignes ?', '201'), '201');
  assert.equal(roomForQuestion('Quelles consignes ?', ''), undefined);
  assert.equal(roomForQuestion('Quelles consignes ?', 'salle B'), undefined);
});
