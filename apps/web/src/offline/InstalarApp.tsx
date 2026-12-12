import { useEffect, useState } from 'react';

interface EventoInstalacao extends Event {
  prompt(): Promise<void>;
  userChoice: Promise<{ outcome: 'accepted' | 'dismissed' }>;
}

const jaInstalado = () =>
  window.matchMedia?.('(display-mode: standalone)').matches || (navigator as Navigator & { standalone?: boolean }).standalone === true;

const ehIos = () => /iPad|iPhone|iPod/.test(navigator.userAgent);

/** Convite para instalar a PWA: botão nativo onde o navegador oferece; instrução no iOS, que não oferece. */
export function InstalarApp() {
  const [evento, setEvento] = useState<EventoInstalacao | null>(null);
  const [instalado, setInstalado] = useState(() => (typeof window === 'undefined' ? false : jaInstalado()));

  useEffect(() => {
    const aoOferecer = (e: Event) => {
      e.preventDefault();
      setEvento(e as EventoInstalacao);
    };
    const aoInstalar = () => {
      setInstalado(true);
      setEvento(null);
    };
    window.addEventListener('beforeinstallprompt', aoOferecer);
    window.addEventListener('appinstalled', aoInstalar);
    return () => {
      window.removeEventListener('beforeinstallprompt', aoOferecer);
      window.removeEventListener('appinstalled', aoInstalar);
    };
  }, []);

  if (instalado || window.mercadinho) return null;
  if (evento) {
    return (
      <p className="instalar">
        <button
          type="button"
          onClick={async () => {
            await evento.prompt();
            await evento.userChoice.catch(() => undefined);
            setEvento(null);
          }}
        >
          Instalar aplicativo
        </button>
      </p>
    );
  }
  if (ehIos()) {
    return <p className="instalar">Para instalar: toque em Compartilhar e em “Adicionar à Tela de Início”.</p>;
  }
  return null;
}
