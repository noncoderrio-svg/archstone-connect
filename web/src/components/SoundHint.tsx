import { Volume2 } from 'lucide-react';
import { useEffect, useState } from 'react';
import { soundHint, unlockSound } from '../lib/sounds.ts';

/** Shown once when the browser has blocked a sound because nothing has been tapped yet. */
export function SoundHint() {
  const [show, setShow] = useState(false);
  useEffect(() => {
    const on = () => setShow(true);
    const off = () => setShow(false);
    soundHint.addEventListener('show', on);
    soundHint.addEventListener('hide', off);
    return () => { soundHint.removeEventListener('show', on); soundHint.removeEventListener('hide', off); };
  }, []);
  if (!show) return null;
  return (
    <button type="button" onClick={() => { unlockSound(); setShow(false); }}
      className="fixed bottom-20 left-1/2 z-50 flex min-h-11 -translate-x-1/2 items-center gap-2 rounded-full brand-grad px-4 text-sm font-medium text-white shadow-[var(--shadow-pop)] sm:bottom-6">
      <Volume2 size={16} />Tap to turn on sounds
    </button>
  );
}
