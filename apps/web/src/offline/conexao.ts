import { useCallback, useEffect, useRef, useState } from 'react';

const INTERVALO_MS = 20_000;

/**
 * Estado de conexão com a API. `navigator.onLine` sozinho engana (Wi-Fi sem internet), então o aparelho só
 * conta como online quando a API responde. Sonda ao voltar a rede, a cada 20 s e sob demanda (`verificar`).
 */
export function useConexao(sondar: () => Promise<unknown>) {
  const [online, setOnline] = useState(() => (typeof navigator === 'undefined' ? true : navigator.onLine));
  const sondarAtual = useRef(sondar);
  sondarAtual.current = sondar;

  const verificar = useCallback(async (): Promise<boolean> => {
    if (typeof navigator !== 'undefined' && !navigator.onLine) {
      setOnline(false);
      return false;
    }
    try {
      await sondarAtual.current();
      setOnline(true);
      return true;
    } catch {
      setOnline(false);
      return false;
    }
  }, []);

  useEffect(() => {
    const aoVoltar = () => void verificar();
    const aoCair = () => setOnline(false);
    window.addEventListener('online', aoVoltar);
    window.addEventListener('offline', aoCair);
    const timer = setInterval(aoVoltar, INTERVALO_MS);
    return () => {
      window.removeEventListener('online', aoVoltar);
      window.removeEventListener('offline', aoCair);
      clearInterval(timer);
    };
  }, [verificar]);

  return { online, verificar, informarFalhaDeRede: () => setOnline(false) };
}

/** Registra o service worker só em http(s) de produção; no Electron (file://) e no desenvolvimento não há cache. */
export function registrarServiceWorker(): void {
  if (!import.meta.env.PROD || !('serviceWorker' in navigator)) return;
  if (!/^https?:$/.test(location.protocol) || window.mercadinho) return;
  const registrar = () => void navigator.serviceWorker.register('./sw.js').catch(() => undefined);
  if (document.readyState === 'complete') registrar();
  else window.addEventListener('load', registrar, { once: true });
}
