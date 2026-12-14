/*
 * Full-screen file viewer for PDFs and pictures.
 *
 *   const { openFile, viewer } = useFileViewer();
 *   ...
 *   if (!openFile(file, allFiles, { onShare: (f) => sendOnWhatsApp(f) })) downloadFile(file);   // false = not a PDF or picture
 *   ...
 *   return <>{page}{viewer}</>;       // render `viewer` once, anywhere in the screen
 *
 * The viewer never sends anything itself: "Share on WhatsApp" only shows when the caller passes onShare.
 * The file URL is opened as it is (same-origin cookie), so the server's own permission and audit checks run as before.
 */
import { ChevronLeft, ChevronRight, Download, ExternalLink, LoaderCircle, MessageCircle, X, ZoomIn, ZoomOut } from 'lucide-react';
import { useCallback, useEffect, useRef, useState, type ReactNode, type TouchEvent as ReactTouchEvent } from 'react';
import { createPortal } from 'react-dom';
import { Button, cx, useDialog } from './ui.tsx';
import { inAndroidApp } from '../lib/device.ts';

export interface ViewerFile {
  /** The authenticated URL that shows the file. Opening it is what the server logs as a view. */
  url: string;
  /** Shown in the title bar and used as the download name. */
  name: string;
  /** Optional MIME type, for example "application/pdf". Without it the file name or URL ending decides. */
  type?: string;
  /** Optional separate URL for the Download button (if the view URL and the download URL differ). */
  downloadUrl?: string;
}

export interface OpenFileOptions {
  /** Passing this shows "Share on WhatsApp". The viewer only calls it; the caller does the sending. */
  onShare?: (file: ViewerFile) => void | Promise<void>;
  /** Called after the viewer closes. */
  onClose?: () => void;
}

const IMAGE_EXT = /\.(png|jpe?g|gif|webp|avif|bmp|svg)$/i;

export function fileKind(f: Pick<ViewerFile, 'url' | 'name' | 'type'>): 'pdf' | 'image' | 'other' {
  const mime = (f.type ?? '').toLowerCase();
  if (mime === 'application/pdf') return 'pdf';
  if (mime.startsWith('image/')) return 'image';
  const clean = (s: string) => s.split(/[?#]/)[0];
  for (const s of [f.name, f.url]) {
    const x = clean(s);
    if (/\.pdf$/i.test(x)) return 'pdf';
    if (IMAGE_EXT.test(x)) return 'image';
  }
  return 'other';
}

/** True for PDFs and pictures, the only types the viewer can show. */
export const isViewable = (f: Pick<ViewerFile, 'url' | 'name' | 'type'>) => fileKind(f) !== 'other';

/** Plain download of a file, for types the viewer cannot show. */
export function downloadFile(f: Pick<ViewerFile, 'url' | 'name' | 'downloadUrl'>) {
  const a = document.createElement('a');
  a.href = f.downloadUrl ?? f.url;
  a.download = f.name;
  a.rel = 'noopener';
  document.body.appendChild(a);
  a.click();
  a.remove();
}

const BAR_BTN = 'inline-flex size-11 shrink-0 items-center justify-center rounded-full bg-white/10 text-white hover:bg-white/20 disabled:opacity-35 max-sm:size-12';

export function FileViewer({ files, index, onIndex, onClose, onShare }: {
  files: ViewerFile[]; index: number; onIndex: (i: number) => void; onClose: () => void; onShare?: (file: ViewerFile) => void | Promise<void>;
}) {
  const ref = useDialog(onClose);
  const file = files[index];
  const kind = fileKind(file);
  const [zoom, setZoom] = useState(1);
  const [state, setState] = useState<'loading' | 'ready' | 'failed'>('loading');
  const [sharing, setSharing] = useState(false);
  const [touchX, setTouchX] = useState<number | null>(null);
  const many = files.length > 1;

  useEffect(() => { setZoom(1); setState('loading'); }, [file.url]);
  useEffect(() => { // A PDF that never fires "load" must not leave the spinner forever.
    if (state !== 'loading' || kind !== 'pdf') return;
    const t = window.setTimeout(() => setState('ready'), 6000);
    return () => window.clearTimeout(t);
  }, [state, kind, file.url]);

  const step = useCallback((d: number) => { if (files.length > 1) onIndex((index + d + files.length) % files.length); }, [files.length, index, onIndex]);
  const zoomBy = useCallback((d: number) => setZoom((z) => Math.min(4, Math.max(1, Math.round((z + d) * 100) / 100))), []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      if (t && /^(INPUT|TEXTAREA|SELECT)$/.test(t.tagName)) return;
      if (e.key === 'ArrowLeft') step(-1);
      else if (e.key === 'ArrowRight') step(1);
      else if (kind === 'image' && (e.key === '+' || e.key === '=')) zoomBy(0.5);
      else if (kind === 'image' && (e.key === '-' || e.key === '_')) zoomBy(-0.5);
      else if (kind === 'image' && e.key === '0') setZoom(1);
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [step, zoomBy, kind]);

  const swipeEnd = (e: ReactTouchEvent) => {
    if (touchX === null || zoom > 1) { setTouchX(null); return; }
    const dx = e.changedTouches[0].clientX - touchX;
    setTouchX(null);
    if (Math.abs(dx) > 70) step(dx < 0 ? 1 : -1);
  };

  const share = async () => {
    if (!onShare || sharing) return;
    setSharing(true);
    try { await onShare(file); } finally { setSharing(false); }
  };

  const fallback: ReactNode = (
    <div className="flex max-w-sm flex-col items-center gap-3 px-6 text-center text-white">
      <p className="text-base font-medium">This file could not be shown here.</p>
      <p className="text-sm text-white/70">You can still download it or open it in a new tab.</p>
      <Button variant="primary" onClick={() => downloadFile(file)}><Download size={16} aria-hidden="true" /> Download</Button>
    </div>
  );

  return createPortal(
    <div className="dialog-backdrop fixed inset-0 z-[60] flex flex-col bg-slate-950/95">
      <div ref={ref} tabIndex={-1} role="dialog" aria-modal="true" aria-label={`Viewing ${file.name}`} className="flex min-h-0 flex-1 flex-col outline-none">
        <div className="flex flex-wrap items-center gap-2 px-3 pt-[max(0.5rem,env(safe-area-inset-top))] pb-2 sm:px-4">
          <button type="button" onClick={onClose} aria-label="Close viewer" className={cx(BAR_BTN, 'bg-white/15 max-sm:size-14')}><X size={22} aria-hidden="true" /></button>
          <div className="min-w-0 flex-1">
            <p className="truncate text-sm font-semibold text-white">{file.name}</p>
            {many && <p className="text-[13px] text-white/65" aria-live="polite">{index + 1} of {files.length}</p>}
          </div>
          <div className="flex flex-wrap items-center justify-end gap-2">
            {kind === 'image' && (
              <>
                <button type="button" onClick={() => zoomBy(-0.5)} disabled={zoom <= 1} aria-label="Zoom out" className={BAR_BTN}><ZoomOut size={18} aria-hidden="true" /></button>
                <button type="button" onClick={() => setZoom(1)} disabled={zoom === 1} aria-label="Fit to screen" className={cx(BAR_BTN, 'w-auto min-w-11 px-3 text-[13px] font-medium tabular-nums')}>{Math.round(zoom * 100)}%</button>
                <button type="button" onClick={() => zoomBy(0.5)} disabled={zoom >= 4} aria-label="Zoom in" className={BAR_BTN}><ZoomIn size={18} aria-hidden="true" /></button>
              </>
            )}
            {onShare && (
              <Button variant="whatsapp" onClick={share} busy={sharing}><MessageCircle size={16} aria-hidden="true" /> Share on WhatsApp</Button>
            )}
            <a href={file.downloadUrl ?? file.url} download={file.name} className="btn inline-flex h-10 items-center justify-center gap-1.5 rounded-xl bg-white px-3.5 text-sm font-medium text-slate-900 hover:bg-white/90 max-sm:h-12">
              <Download size={16} aria-hidden="true" /> Download
            </a>
            {kind === 'pdf' && (
              <a href={file.url} target="_blank" rel="noreferrer" aria-label="Open in a new tab" className={BAR_BTN}><ExternalLink size={18} aria-hidden="true" /></a>
            )}
          </div>
        </div>

        <div className="relative min-h-0 flex-1">
          <div key={file.url} className="fv-stage scroll-thin absolute inset-0 flex items-center justify-center overflow-auto"
            onTouchStart={(e) => setTouchX(e.touches.length === 1 ? e.touches[0].clientX : null)} onTouchEnd={swipeEnd}>
            {kind === 'pdf' && state !== 'failed' && (
              // In the Android app every frame can reach the app's bridge: a file is shown without running its scripts.
              <iframe title={file.name} src={file.url} sandbox={inAndroidApp() ? 'allow-downloads' : undefined} onLoad={() => setState('ready')} className={cx('size-full border-0 bg-white', state === 'loading' && 'opacity-0')} />
            )}
            {kind === 'image' && state !== 'failed' && (
              <img src={file.url} alt={file.name} draggable={false} onLoad={() => setState('ready')} onError={() => setState('failed')}
                onDoubleClick={() => setZoom((z) => (z > 1 ? 1 : 2))}
                className={cx('select-none', zoom === 1 ? 'max-h-full max-w-full object-contain' : 'm-auto max-w-none cursor-zoom-out', state === 'loading' && 'opacity-0')}
                style={zoom === 1 ? undefined : { width: `${zoom * 100}%`, height: 'auto' }} />
            )}
            {state === 'failed' && fallback}
          </div>
          {state === 'loading' && (
            <div className="pointer-events-none absolute inset-0 flex items-center justify-center text-white" role="status" aria-label="Loading file">
              <LoaderCircle size={36} className="fv-spin" aria-hidden="true" />
            </div>
          )}
          {many && (
            <>
              <button type="button" onClick={() => step(-1)} aria-label="Previous file" className={cx(BAR_BTN, 'absolute top-1/2 left-2 size-12 -translate-y-1/2 bg-slate-900/70 sm:left-4')}><ChevronLeft size={24} aria-hidden="true" /></button>
              <button type="button" onClick={() => step(1)} aria-label="Next file" className={cx(BAR_BTN, 'absolute top-1/2 right-2 size-12 -translate-y-1/2 bg-slate-900/70 sm:right-4')}><ChevronRight size={24} aria-hidden="true" /></button>
            </>
          )}
        </div>
        <div className="h-[env(safe-area-inset-bottom)]" />
      </div>
    </div>,
    document.body,
  );
}

/**
 * The easy way in. `openFile(file, list?, options?)` returns true when the viewer opened, or false when the file is not a PDF
 * or picture (then call downloadFile(file)). `list` lets people go next and previous; unviewable files in it are skipped.
 * Render `viewer` once in your screen.
 */
export function useFileViewer() {
  const [open, setOpen] = useState<{ files: ViewerFile[]; index: number; opts: OpenFileOptions } | null>(null);
  const openFile = useCallback((file: ViewerFile, list?: ViewerFile[], opts: OpenFileOptions = {}): boolean => {
    if (!isViewable(file)) return false;
    const viewable = (list ?? []).filter(isViewable);
    let at = viewable.findIndex((f) => f.url === file.url);
    if (at < 0) { viewable.unshift(file); at = 0; }
    setOpen({ files: viewable, index: at, opts });
    return true;
  }, []);
  const onClosed = useRef<(() => void) | undefined>(undefined);
  onClosed.current = open?.opts.onClose;
  const close = useCallback(() => { setOpen(null); onClosed.current?.(); }, []);
  const viewer = open ? (
    <FileViewer files={open.files} index={open.index} onIndex={(i) => setOpen((cur) => (cur ? { ...cur, index: i } : cur))} onClose={close} onShare={open.opts.onShare} />
  ) : null;
  return { openFile, closeFile: close, viewer };
}
