// Interrogation périodique résistante aux erreurs (RxJS seul, sans Angular) :
// testée par tests/polling.test.ts.
import { EMPTY, type Observable, type SchedulerLike, asyncScheduler, catchError, switchMap, timer } from 'rxjs';

/**
 * Lance `request()` immédiatement puis toutes les `periodMs` millisecondes.
 * Une requête en échec est ignorée (callback `onError`) : le flux ne se termine pas
 * et la requête suivante est tentée au prochain tick. Une requête lente est annulée
 * par la suivante (switchMap), sans accumulation.
 */
export function pollWithRecovery<T>(
  request: () => Observable<T>,
  periodMs: number,
  onError: (error: unknown) => void = () => undefined,
  scheduler: SchedulerLike = asyncScheduler
): Observable<T> {
  return timer(0, periodMs, scheduler).pipe(
    switchMap(() =>
      request().pipe(
        catchError(error => {
          onError(error);
          return EMPTY;
        })
      )
    )
  );
}
