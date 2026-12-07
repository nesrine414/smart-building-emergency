// Tests du rafraîchissement périodique des mesures du Back Office (ReadingService.watchReadings).
// Lancement : npm run test:realtime
//
// DONNÉES DE TEST : la « requête REST » est simulée par un Observable RxJS ; aucun appel réseau.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Observable, firstValueFrom, of, take, throwError, timer, map, toArray } from 'rxjs';

import { pollWithRecovery } from '../src/app/core/realtime/polling.ts';

test('erreur REST SIMULÉE : le rafraîchissement continue après des échecs (500, réseau)', async () => {
  let call = 0;
  const errors: unknown[] = [];

  const request = (): Observable<number> => {
    call++;
    if (call === 2) return throwError(() => ({ status: 500 }));
    if (call === 3) return throwError(() => ({ status: 0 }));
    return of(call);
  };

  const values = await firstValueFrom(
    pollWithRecovery(request, 5, error => errors.push(error)).pipe(take(3), toArray())
  );

  assert.deepEqual(values, [1, 4, 5], 'les ticks en erreur sont ignorés, les suivants sont émis');
  assert.deepEqual(errors, [{ status: 500 }, { status: 0 }]);
});

test('erreur REST SIMULÉE : avant le correctif, la première erreur terminait le flux', async () => {
  // Reproduction du comportement d'origine (catchError autour du flux entier).
  let call = 0;
  const original = timer(0, 5).pipe(
    map(() => {
      call++;
      if (call === 2) throw new Error('500');
      return call;
    })
  );

  await assert.rejects(firstValueFrom(original.pipe(take(3), toArray())));
});

test('requête lente SIMULÉE : annulée par le tick suivant, sans accumulation', async () => {
  let started = 0;
  let completed = 0;
  const slow = () => new Observable<number>(subscriber => {
    started++;
    const handle = setTimeout(() => { completed++; subscriber.next(started); subscriber.complete(); }, 30);
    return () => clearTimeout(handle);
  });

  const values = await firstValueFrom(
    pollWithRecovery(slow, 50).pipe(take(2), toArray())
  );

  assert.equal(values.length, 2);
  assert.equal(completed, 2);
});
