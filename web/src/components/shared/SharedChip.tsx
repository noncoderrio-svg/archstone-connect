import { Users } from 'lucide-react';
import { Badge } from '../ui.tsx';

/** "Shared, 3 people" on an admin's lead row. The names show on hover. */
export default function SharedChip({ people }: { people: { id: number; name: string; stage: string; status: string }[] }) {
  return (
    <span title={people.map((p) => `${p.name}: ${p.stage}${p.status === 'active' ? '' : ', closed'}`).join('\n')}>
      <Badge tone="info"><Users size={11} />Shared, {people.length} {people.length === 1 ? 'person' : 'people'}</Badge>
    </span>
  );
}
