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
    'Verified MongoDB data (java-verified-readings) · tools: getRecentReadings'
  );
  assert.equal(
    describeAiSource({ model: 'llama3.2:3b', toolsUsed: ['get_active_incidents'] }),
    'Model llama3.2:3b · tools: get_active_incidents'
  );
  assert.equal(describeAiSource({ model: 'llama3.2:3b', toolsUsed: [] }), 'Model llama3.2:3b · no tool called');
  assert.equal(describeAiSource({}), 'Model not specified · no tool called');
});

test('erreurs : délai dépassé (TimeoutError de RxJS)', () => {
  assert.match(describeAiError({ name: 'TimeoutError', message: 'Timeout has occurred' }), /did not answer within 190 s/);
});

test('erreurs : réseau (status 0), session (401), droits (403)', () => {
  assert.match(describeAiError({ status: 0 }), /network connection/);
  assert.match(describeAiError({ status: 401 }), /session has expired/);
  assert.match(describeAiError({ status: 403 }), /not allowed/);
});

test('erreurs : le message du backend est repris (404, 400, 503, 500)', () => {
  assert.equal(describeAiError({ status: 404, error: { error: 'Incident introuvable : x' } }),
    'Not found: Incident introuvable : x');
  assert.equal(describeAiError({ status: 400, error: { error: 'question est obligatoire' } }),
    'Request rejected: question est obligatoire');
  assert.match(describeAiError({ status: 503, error: { error: 'Ollama indisponible' } }), /unavailable: Ollama indisponible/);
  assert.equal(describeAiError({ status: 500 }), 'The AI service returned HTTP error 500.');
  assert.equal(describeAiError({ status: 502, error: '<html>' }), 'The AI service returned HTTP error 502.');
});

test('erreurs : objet inconnu', () => {
  assert.match(describeAiError(new Error('x')), /Unexpected error/);
  assert.match(describeAiError(undefined), /Unexpected error/);
});

test('message d’attente : secondes écoulées, avertissement après 10 s', () => {
  assert.equal(thinkingMessage(3_400), 'AI is thinking… 3 s');
  assert.match(thinkingMessage(AI_SLOW_NOTICE_MS + 2_000), /12 s .*up to 3 minutes/);
  assert.equal(thinkingMessage(-5), 'AI is thinking… 0 s');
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
