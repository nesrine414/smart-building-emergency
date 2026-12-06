// Résolution des imports TypeScript sans extension pour les tests Node (node --test).
// Le code Angular importe './realtime-utils' ; Node exige l'extension : on tente '.ts' en repli.
// Utilisé uniquement par le script npm "test:realtime" ; n'intervient pas dans le build Angular.
import { registerHooks } from 'node:module';

registerHooks({
  resolve(specifier, context, nextResolve) {
    try {
      return nextResolve(specifier, context);
    } catch (error) {
      if (specifier.startsWith('.') && !/\.[cm]?[jt]s$/.test(specifier)) {
        return nextResolve(`${specifier}.ts`, context);
      }
      throw error;
    }
  }
});
