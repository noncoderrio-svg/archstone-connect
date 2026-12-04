// Shows AI text the way chat apps do: **bold**, *italic*, `code`, bullet and numbered lists, short headings.
// It builds React elements, never HTML, so nothing in the text can run as code.
// Release G: with `leadLinks`, "Rahul Sharma (#123)" and "#123" become links to the normal lead page.
import type { ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { leadHref, splitLeadRefs } from '../../../shared/leadRefs.ts';
import { cx } from './ui.tsx';

type Linker = ((text: string, key: string) => ReactNode[]) | null;

/** Plain text with lead references turned into links (when links are on). */
function linked(text: string, key: string, link: Linker): ReactNode[] {
  return link ? link(text, key) : [text];
}

/** Bold, italic and code inside one line. */
function inline(text: string, key: string, link: Linker = null): ReactNode[] {
  const out: ReactNode[] = [];
  const re = /(\*\*[^*]+\*\*|__[^_]+__|`[^`]+`|\*[^*\s][^*]*\*|_[^_\s][^_]*_)/g;
  let last = 0;
  let m: RegExpExecArray | null;
  let i = 0;
  while ((m = re.exec(text))) {
    const k = `${key}-${i++}`;
    if (m.index > last) out.push(...linked(text.slice(last, m.index), `${k}t`, link));
    const t = m[0];
    if (t.startsWith('**') || t.startsWith('__')) out.push(<strong key={k} className="font-semibold text-ink">{linked(t.slice(2, -2), `${k}s`, link)}</strong>);
    else if (t.startsWith('`')) out.push(<code key={k} className="rounded-md bg-brand-soft/70 px-1 py-0.5 text-[0.92em] text-brand-ink">{t.slice(1, -1)}</code>);
    else out.push(<em key={k}>{linked(t.slice(1, -1), `${k}e`, link)}</em>);
    last = m.index + t.length;
  }
  if (last < text.length) out.push(...linked(text.slice(last), `${key}-end`, link));
  return out;
}

type Block = { kind: 'p' | 'h'; text: string } | { kind: 'ul' | 'ol'; items: string[] };

function blocks(text: string): Block[] {
  const out: Block[] = [];
  let para: string[] = [];
  const flush = () => { if (para.length) { out.push({ kind: 'p', text: para.join('\n') }); para = []; } };
  for (const raw of text.replace(/\r/g, '').split('\n')) {
    const line = raw.trimEnd();
    const bullet = /^\s*(?:[-*•])\s+(.*)$/.exec(line);
    const number = /^\s*\d+[.)]\s+(.*)$/.exec(line);
    const heading = /^\s*#{1,6}\s+(.*)$/.exec(line);
    if (!line.trim()) { flush(); continue; }
    if (heading) { flush(); out.push({ kind: 'h', text: heading[1] }); continue; }
    if (bullet || number) {
      flush();
      const kind = bullet ? 'ul' : 'ol';
      const item = (bullet ?? number)![1];
      const prev = out[out.length - 1];
      if (prev && prev.kind === kind) prev.items.push(item);
      else out.push({ kind, items: [item] });
      continue;
    }
    if (/^\s*([-*_])\1{2,}\s*$/.test(line)) { flush(); continue; } // a horizontal rule adds nothing in a chat
    para.push(line);
  }
  flush();
  return out;
}

export function RichText({ text, className, leadLinks, onLeadOpen }: {
  text: string; className?: string;
  /** Turn "Name (#123)" into a link to the lead page. */
  leadLinks?: boolean;
  /** Runs when a lead link is opened (the assistant closes its phone sheet so the lead page shows). */
  onLeadOpen?: (id: number) => void;
}) {
  const link: Linker = leadLinks ? (part, key) => splitLeadRefs(part).map((p, n) => (p.kind !== 'lead' ? p.text : (
    <Link key={`${key}-${n}`} to={leadHref(p.id)} onClick={() => onLeadOpen?.(p.id)}
      className="rounded-sm font-semibold text-brand-ink underline decoration-brand/40 underline-offset-2 hover:decoration-brand focus-visible:outline-2 focus-visible:outline-brand">
      {p.text}
    </Link>
  ))) : null;
  const run = (t: string, key: string) => inline(t, key, link);
  return (
    <div className={cx('space-y-2 break-words', className)}>
      {blocks(text).map((b, i) => {
        const key = `b${i}`;
        if (b.kind === 'h') return <p key={key} className="flex items-center gap-2 pt-0.5 font-semibold text-ink"><span className="brand-grad h-3.5 w-1 shrink-0 rounded-full" aria-hidden="true" />{run(b.text, key)}</p>;
        if (b.kind === 'p') return <p key={key} className="whitespace-pre-line">{run(b.text, key)}</p>;
        if (b.kind !== 'ul' && b.kind !== 'ol') return null;
        const List = b.kind === 'ul' ? 'ul' : 'ol';
        return (
          <List key={key} className={cx('space-y-1 pl-5 marker:text-brand', b.kind === 'ul' ? 'list-disc' : 'list-decimal marker:font-semibold')}>
            {b.items.map((item, j) => <li key={j} className="pl-0.5">{run(item, `${key}-${j}`)}</li>)}
          </List>
        );
      })}
    </div>
  );
}

/** For places that must stay plain text, such as a WhatsApp message box: drops the ** and # marks. */
export const plainText = (text: string) =>
  text.replace(/\*\*([^*]+)\*\*/g, '$1').replace(/__([^_]+)__/g, '$1').replace(/^\s*#{1,6}\s+/gm, '').replace(/`([^`]+)`/g, '$1');
