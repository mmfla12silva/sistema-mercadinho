import { afterEach } from 'vitest';

// A sessão da aba (sessionStorage) não pode vazar de um teste para o seguinte.
afterEach(() => {
  try {
    window.sessionStorage?.clear();
  } catch {
    /* ambiente sem armazenamento */
  }
});
