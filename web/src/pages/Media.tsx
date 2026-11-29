import { AlertTriangle, Copy, ExternalLink, FileText, Film, FolderOpen, Trash2, Upload } from 'lucide-react';
import { useState } from 'react';
import { downloadFile, useFileViewer, type ViewerFile } from '../components/FileViewer.tsx';
import { FilterBar, FilterPill, SearchBox, filterRows, useFilters } from '../components/Filters.tsx';
import { Page } from '../components/Layout.tsx';
import { Badge, Button, Card, Empty, ErrorNote, IconButton, Modal, PageHeader, Progress, SelectField, Spinner, TextField, cx, toneClass, useAction, useCardLink, useToast } from '../components/ui.tsx';
import { api, uploadWithProgress, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';

const sizeText = (b: number) => (b > 1048576 ? `${(b / 1048576).toFixed(1)} MB` : `${Math.round(b / 1024)} KB`);

const VIDEO_LIMIT = 16 * 1048576;
const IMAGE_LIMIT = 5 * 1048576;
/** A plain-words warning when WhatsApp may refuse the file, or an empty string. */
const sizeWarning = (m: any) =>
  m.kind === 'video' && m.size > VIDEO_LIMIT ? 'Over 16 MB: WhatsApp will not take this video. Send the link instead.'
    : m.kind === 'image' && m.size > IMAGE_LIMIT ? 'Over 5 MB: WhatsApp may refuse this photo. Send the link instead.' : '';

const copyText = async (text: string) => {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    const box = document.createElement('textarea');
    box.value = text;
    box.setAttribute('readonly', '');
    box.style.position = 'fixed';
    box.style.opacity = '0';
    document.body.appendChild(box);
    box.select();
    let ok = false;
    try { ok = document.execCommand('copy'); } catch { ok = false; }
    box.remove();
    return ok;
  }
};

/** A property file as the viewer wants it. */
export const mediaFile = (m: any): ViewerFile => ({ url: m.preview, name: m.title, type: m.kind === 'document' ? 'application/pdf' : m.kind === 'image' ? 'image/jpeg' : undefined });

/** Opens a property file: PDFs and photos in the viewer (with next and previous), videos as `onVideo` says, anything else downloads. */
export function useMediaOpener(onVideo?: (m: any) => void) {
  const { openFile, viewer } = useFileViewer();
  const openMedia = (m: any, list: any[] = []) => {
    if (m.kind === 'video') { if (onVideo) onVideo(m); else window.open(m.preview, '_blank', 'noopener'); return; }
    const file = mediaFile(m);
    if (!openFile(file, list.filter((x) => x.kind !== 'video').map(mediaFile))) downloadFile(file);
  };
  return { openMedia, viewer };
}

function Thumb({ item }: { item: any }) {
  if (item.kind === 'image') return <img src={item.preview} alt={item.title} loading="lazy" className="h-36 w-full object-cover" />;
  return (
    <div className={cx('flex h-36 items-center justify-center', item.kind === 'video' ? 'bg-violet-soft text-violet-ink' : 'bg-gold-soft text-gold-ink')}>
      {item.kind === 'video' ? <Film size={34} /> : <FileText size={34} />}
    </div>
  );
}

/** A picker used by the inbox and the template form. */
export function MediaPicker({ onPick, onClose, kinds }: { onPick: (item: any) => void; onClose: () => void; kinds?: string[] }) {
  const { data, error } = useApi('/media');
  const [q, setQ] = useState('');
  const [kind, setKind] = useState('');
  const available = data?.media.filter((m: any) => !kinds || kinds.includes(m.kind)) ?? [];
  const words = q.trim().toLowerCase();
  const items = available.filter((m: any) => (!kind || m.kind === kind) && (!words || [m.title, m.project_name].join(' ').toLowerCase().includes(words)));
  const kindOptions = [{ value: 'image', label: 'Photos' }, { value: 'document', label: 'PDFs' }, { value: 'video', label: 'Videos' }].filter((o) => !kinds || kinds.includes(o.value));
  return (
    <Modal title="Choose a property file" onClose={onClose} wide>
      {error && <ErrorNote>{error}</ErrorNote>}
      {!data && !error && <Spinner />}
      {data && available.length > 0 && (
        <div className="mb-3 flex flex-wrap gap-2">
          <div className="min-w-48 flex-1"><SearchBox placeholder="Search files" value={q} onChange={setQ} /></div>
          {kindOptions.length > 1 && (
            <div className="flex gap-1.5" role="group" aria-label="File type">
              {kindOptions.map((o) => (
                <button key={o.value} type="button" aria-pressed={kind === o.value} onClick={() => setKind(kind === o.value ? '' : o.value)}
                  className={cx('press min-h-10 rounded-full border px-3 text-[13px]', kind === o.value ? 'border-brand bg-brand-soft font-medium text-brand-ink' : 'border-line text-body hover:bg-surface-2')}>{o.label}</button>
              ))}
            </div>
          )}
        </div>
      )}
      {data && !available.length && <Empty art="files" title="No files yet">Upload them in Property Files.</Empty>}
      {data && !!available.length && !items.length && <Empty art="search" title="No files match">Try a different word.</Empty>}
      <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
        {items.map((m: any) => {
          const warn = sizeWarning(m);
          return (
            <button key={m.id} onClick={() => onPick(m)} className="press overflow-hidden rounded-lg border border-line text-left transition-colors hover:border-brand">
              <Thumb item={m} />
              <span className="block truncate px-2 pt-1.5 text-[13px] text-ink">{m.title}</span>
              <span className="block truncate px-2 pb-1.5 text-xs text-muted">{sizeText(m.size)}</span>
              {warn && <span className="flex items-start gap-1 border-t border-line bg-warn-soft px-2 py-1 text-xs text-warn-ink"><AlertTriangle size={13} className="mt-px shrink-0" />{warn}</span>}
            </button>
          );
        })}
      </div>
    </Modal>
  );
}

function StorageMeter({ used, limit }: { used: number; limit: number }) {
  if (!limit) return null;
  const share = Math.min(100, Math.round((used / limit) * 100));
  return (
    <div className="mb-3 max-w-md text-[13px] text-muted">
      <div className="flex justify-between"><span>Storage</span><span className="tabular-nums">{sizeText(used)} of {sizeText(limit)}</span></div>
      <div className="mt-1"><Progress label={`${share}% of storage used`} value={share} tone={share >= 90 ? 'danger' : share >= 75 ? 'warn' : 'brand'} /></div>
    </div>
  );
}

function UploadModal({ projects, maxFile, onClose }: { projects: any[]; maxFile: number; onClose: () => void }) {
  const [title, setTitle] = useState('');
  const [project, setProject] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const { busy, run } = useAction();
  const [dragging, setDragging] = useState(false);
  const tooBig = Boolean(file && file.size > maxFile);
  const choose = (picked?: File) => {
    if (!picked) return;
    setFile(picked);
    setTitle((t) => t || picked.name.replace(/\.[^.]+$/, '').replace(/[-_]+/g, ' '));
  };
  const upload = async () => {
    const q = new URLSearchParams({ title: title || file!.name, name: file!.name });
    if (project) q.set('project_id', project);
    setProgress(0);
    const done = await run(() => uploadWithProgress(`/media?${q}`, file!, setProgress), 'File saved');
    setProgress(null);
    if (done) onClose();
  };
  return (
    <Modal title="Upload a property file" onClose={onClose}>
      <div className="space-y-3">
        <label
          onDragOver={(e) => { e.preventDefault(); setDragging(true); }}
          onDragLeave={() => setDragging(false)}
          onDrop={(e) => { e.preventDefault(); setDragging(false); choose(e.dataTransfer.files[0]); }}
          className={cx('flex cursor-pointer flex-col items-center gap-1 rounded-xl border-2 border-dashed p-6 text-center transition-colors has-[:focus-visible]:outline-2 has-[:focus-visible]:outline-brand', dragging || file ? 'border-brand bg-brand-soft' : 'border-brand/50 bg-brand-soft/40 hover:bg-brand-soft')}
        >
          <Upload size={26} className="text-brand-ink" />
          <span className="max-w-full truncate font-semibold text-ink">{file ? file.name : 'Choose a file'}</span>
          <span className="text-[13px] text-muted">{file ? `${sizeText(file.size)}. Tap to change.` : 'Tap here, or drag a file onto this box'}</span>
          <input type="file" aria-label="Choose a file" accept=".pdf,.jpg,.jpeg,.png,.webp,.mp4" className="sr-only" onChange={(e) => choose(e.target.files?.[0])} />
        </label>
        <p className="text-xs text-muted">Brochures, floor plans, photos or walkthrough videos. PDF, JPG, PNG, WebP or MP4, up to 100 MB. WhatsApp accepts PDFs up to 100 MB, videos up to 16 MB and photos up to 5 MB. For larger files, send the share link.</p>
        {tooBig && <ErrorNote>This file is {sizeText(file!.size)}, which is over the 100 MB limit. Please compress it first.</ErrorNote>}
        <TextField label="Title" placeholder="e.g. Skyline Residences brochure" value={title} onChange={(e) => setTitle(e.target.value)} />
        <SelectField label="Project" value={project} onChange={(e) => setProject(e.target.value)}>
          <option value="">General</option>
          {projects.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
        </SelectField>
        {progress !== null && (
          <div role="status" aria-label={`Uploading, ${progress}%`}>
            <div className="h-2 overflow-hidden rounded-full bg-surface-2"><div className="h-full bg-brand transition-[width]" style={{ width: `${progress}%` }} /></div>
            <p className="mt-1 text-xs text-muted">{progress < 100 ? `Uploading ${progress}%` : 'Saving…'}</p>
          </div>
        )}
        <div className="flex items-center justify-end gap-2">
          {!file && <span className="mr-auto text-[13px] text-muted">Choose a file first</span>}
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" busy={busy} disabled={!file || tooBig} onClick={upload}>Upload</Button>
        </div>
      </div>
    </Modal>
  );
}

function MediaCard({ m, onOpen, onCopy, onDelete }: { m: any; onOpen: () => void; onCopy: () => void; onDelete?: () => void }) {
  const link = useCardLink({ onOpen, label: `${m.kind === 'video' ? 'Play' : 'Open'} ${m.title}` });
  const tone = m.kind === 'video' ? 'violet' : m.kind === 'document' ? 'gold' : 'brand';
  return (
    <div {...link} className={cx(link.className, 'card card-accent overflow-hidden rounded-2xl border border-line/80 bg-surface', toneClass(tone))}>
      <Thumb item={m} />
      <div className="p-3">
        <p className="truncate font-medium text-ink">{m.title}</p>
        <p className="truncate text-xs text-muted">{m.project_name ?? 'General'} · {sizeText(m.size)}</p>
        {sizeWarning(m) && <p className="mt-1 flex items-start gap-1 text-xs text-warn-ink"><AlertTriangle size={13} className="mt-px shrink-0" />{sizeWarning(m)}</p>}
        <div className="mt-2 flex items-center justify-between">
          <Badge tone={m.kind === 'video' ? 'violet' : m.kind === 'document' ? 'amber' : 'brand'}>{m.kind === 'document' ? 'PDF' : m.kind}</Badge>
          <span className="flex">
            <IconButton label="Copy share link" onClick={onCopy}><Copy size={15} /></IconButton>
            {onDelete && <IconButton label="Delete file" onClick={onDelete}><Trash2 size={15} /></IconButton>}
          </span>
        </div>
      </div>
    </div>
  );
}

export default function Media() {
  const { can } = useAuth();
  const toast = useToast();
  const { f, set, clear, activeCount } = useFilters(['q', 'project', 'kind', 'sort'] as const);
  const [uploading, setUploading] = useState(false);
  const { data: p } = useApi('/projects');
  const { data, error, loading, reload } = useApi(`/media${f.project ? `?project=${f.project}` : ''}`);
  const rows = filterRows<any>(data?.media, f, {
    search: (m) => [m.title, m.project_name],
    match: { kind: (m) => m.kind },
    sort: { name: (a, b) => a.title.localeCompare(b.title), size: (a, b) => b.size - a.size },
  });
  const { run } = useAction();
  const [viewing, setViewing] = useState<any>(null);
  const { openMedia, viewer } = useMediaOpener(setViewing);
  const copyLink = async (url: string) => toast(await copyText(url) ? 'Link copied' : 'Could not copy. Open the file and copy its address.', false);
  const remove = async (id: number) => {
    if (confirm('Delete this file? Links already sent will stop working.')) {
      await run(() => api.del(`/media/${id}`), 'File deleted');
      void reload();
    }
  };
  return (
    <Page>
      <PageHeader band icon={<FolderOpen size={22} />} tone="gold" title="Property Files" subtitle="Brochures, images, floor plans and videos, ready to send on WhatsApp"
        actions={can('media.manage') && <Button variant="primary" onClick={() => setUploading(true)}><Upload size={16} />Upload</Button>} />
      {data?.storage && <StorageMeter used={data.storage.used} limit={data.storage.limit} />}
      <FilterBar search={<SearchBox placeholder="Search files" value={f.q} onChange={(q) => set({ q })} />} activeCount={activeCount} onClear={clear} shown={rows.length} total={data?.media.length} noun="files">
        <FilterPill label="Project" value={f.project} options={p?.projects.map((x: any) => ({ value: String(x.id), label: x.name })) ?? []} onChange={(project) => set({ project })} />
        <FilterPill label="Type" value={f.kind} options={[{ value: 'image', label: 'Images' }, { value: 'document', label: 'PDFs' }, { value: 'video', label: 'Videos' }]} onChange={(kind) => set({ kind })} />
        <FilterPill label="Sort" value={f.sort} options={[{ value: '', label: 'Newest first' }, { value: 'name', label: 'Name A to Z' }, { value: 'size', label: 'Largest first' }]} onChange={(sort) => set({ sort })} clearable={false} />
      </FilterBar>
      {error && <ErrorNote>{error}</ErrorNote>}
      {loading && !data && <Spinner />}
      {data && !rows.length && <Card><Empty art={activeCount ? 'search' : 'files'} title={activeCount ? 'No files match' : 'No files yet'} action={!activeCount && can('media.manage') ? { label: 'Upload a file', onClick: () => setUploading(true) } : undefined}>{activeCount ? 'Try clearing a filter.' : 'Upload your first brochure or photo.'}</Empty></Card>}
      <div className="grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-4">
        {rows.map((m: any) => (
          <MediaCard key={m.id} m={m} onOpen={() => openMedia(m, rows)} onCopy={() => copyLink(m.url)} onDelete={can('media.manage') ? () => remove(m.id) : undefined} />
        ))}
      </div>
      {viewing && (
        <Modal title={viewing.title} onClose={() => setViewing(null)} wide>
          <div className="space-y-3">
            {viewing.kind === 'video' && <video src={viewing.preview} controls preload="metadata" className="mx-auto max-h-[60vh] w-full rounded-lg bg-black" />}
            <p className="text-[13px] text-muted">{viewing.project_name ?? 'General'} · {sizeText(viewing.size)}</p>
            {sizeWarning(viewing) && <p className="flex items-start gap-1.5 text-[13px] text-warn-ink"><AlertTriangle size={15} className="mt-px shrink-0" />{sizeWarning(viewing)}</p>}
            <div className="flex flex-wrap justify-end gap-2">
              <Button onClick={() => copyLink(viewing.url)}><Copy size={15} />Copy link</Button>
              <a href={viewing.preview} target="_blank" rel="noreferrer"><Button variant="primary"><ExternalLink size={15} />Open in new tab</Button></a>
            </div>
          </div>
        </Modal>
      )}
      {viewer}
      {uploading && <UploadModal projects={p?.projects ?? []} maxFile={data?.storage.max_file ?? 100 * 1048576} onClose={() => { setUploading(false); void reload(); }} />}
    </Page>
  );
}
