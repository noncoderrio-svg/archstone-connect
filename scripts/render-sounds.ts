// Renders the CRM's built-in notification sounds (shared/sounds.ts BUILTIN_NOTES) into WAV files for the Android app,
// so a phone alert plays the same sound the CRM plays in the browser. Same maths as the browser's Web Audio:
// each note and overtone is an oscillator with a 12 ms rise and an exponential fade, through a master gain of 0.5.
// Run: node --import tsx scripts/render-sounds.ts   (writes mobile/android/app/src/main/res/raw/crm_<name>.wav)
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { BUILTIN_NOTES, type SoundNote } from '../shared/sounds.ts';

const RATE = 44100;
const FLOOR = 0.0001;
const MASTER = 0.5;

/** Value of an exponential ramp from a to b over [t0, t1] at time t, like AudioParam.exponentialRampToValueAtTime. */
const expRamp = (a: number, b: number, t0: number, t1: number, t: number) => a * Math.pow(b / a, Math.min(1, Math.max(0, (t - t0) / (t1 - t0))));

export function render(notes: SoundNote[]) {
  const end = Math.max(...notes.map((n) => n.at + n.dur)) + 0.1;
  const out = new Float32Array(Math.ceil(end * RATE));
  const start = 0.02; // the browser starts 20 ms ahead
  for (const n of notes) {
    for (const [ratio, level] of [[1, 1] as [number, number], ...(n.partials ?? [])]) {
      const t0 = start + n.at;
      const peak = 0.5 * (n.gain ?? 1) * level;
      let phase = 0;
      const from = Math.floor(t0 * RATE);
      const to = Math.min(out.length, Math.ceil((t0 + n.dur + 0.05) * RATE));
      for (let i = from; i < to; i++) {
        const t = i / RATE;
        const f = (n.to ? expRamp(n.f, n.to, t0, t0 + n.dur, t) : n.f) * ratio;
        phase += (2 * Math.PI * f) / RATE;
        const wave = n.type === 'triangle' ? (2 / Math.PI) * Math.asin(Math.sin(phase)) : Math.sin(phase);
        const env = t < t0 + 0.012 ? expRamp(FLOOR, peak, t0, t0 + 0.012, t) : t <= t0 + n.dur ? expRamp(peak, FLOOR, t0 + 0.012, t0 + n.dur, t) : 0;
        out[i] += wave * env * MASTER;
      }
    }
  }
  return out;
}

export function wav(samples: Float32Array) {
  const data = Buffer.alloc(samples.length * 2);
  samples.forEach((s, i) => data.writeInt16LE(Math.round(Math.max(-1, Math.min(1, s)) * 32767), i * 2));
  const head = Buffer.alloc(44);
  head.write('RIFF', 0); head.writeUInt32LE(36 + data.length, 4); head.write('WAVE', 8);
  head.write('fmt ', 12); head.writeUInt32LE(16, 16); head.writeUInt16LE(1, 20); head.writeUInt16LE(1, 22);
  head.writeUInt32LE(RATE, 24); head.writeUInt32LE(RATE * 2, 28); head.writeUInt16LE(2, 32); head.writeUInt16LE(16, 34);
  head.write('data', 36); head.writeUInt32LE(data.length, 40);
  return Buffer.concat([head, data]);
}

if (process.argv[1]?.endsWith('render-sounds.ts')) {
  const dir = join(import.meta.dirname, '..', 'mobile', 'android', 'app', 'src', 'main', 'res', 'raw');
  mkdirSync(dir, { recursive: true });
  for (const [name, notes] of Object.entries(BUILTIN_NOTES)) {
    const file = wav(render(notes));
    writeFileSync(join(dir, `crm_${name}.wav`), file);
    console.log(`crm_${name}.wav  ${(file.length / 1024).toFixed(0)} KB`);
  }
}
