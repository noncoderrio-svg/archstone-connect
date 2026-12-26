import { Suspense, useState, type ReactNode } from 'react';
import { lazyPage } from '../../lib/lazy.ts';
import type { PartChoice, Who } from './types.ts';

const WhoseDialog = lazyPage(() => import('./WhoseDialog.tsx'));

export interface Ask { title: string; people: PartChoice[]; first?: number | null; none?: string; allowClosed?: boolean }

/**
 * Asks whose part of a lead an action is for. The promise gives null when the window is closed, so the action stops.
 * `none` adds a last choice that names nobody.
 */
export function useWhose(): { ask: (o: Ask) => Promise<Who | null>; dialog: ReactNode } {
  const [open, setOpen] = useState<(Ask & { resolve: (w: Who | null) => void }) | null>(null);
  const ask = (o: Ask) => new Promise<Who | null>((resolve) => setOpen({ ...o, resolve }));
  const done = (w: Who | null) => { open?.resolve(w); setOpen(null); };
  return { ask, dialog: open ? <Suspense fallback={null}><WhoseDialog {...open} onDone={done} /></Suspense> : null };
}
