// Release F: the Android app's microphone is for the AI assistant only, and call sync never uses it.
// Reads the app's files (no build, no phone) and checks the web's "may this app use voice" rule with a fake window.
import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { after, test } from 'node:test';

const root = join(import.meta.dirname, '..');
const read = (p: string) => readFileSync(join(root, p), 'utf8').replace(/\r\n/g, '\n');
const permissions = (xml: string) => [...xml.matchAll(/<uses-permission[^>]*android:name="([^"]+)"/g)].map((m) => m[1]);

function sources(dir: string): string[] {
  const out: string[] = [];
  for (const name of readdirSync(join(root, dir))) {
    const rel = join(dir, name);
    if (name === 'build' || name === '.gradle') continue;
    if (statSync(join(root, rel)).isDirectory()) out.push(...sources(rel));
    else if (/\.(java|kt)$/.test(name)) out.push(rel);
  }
  return out;
}

test('the main app asks for the microphone; camera only for photo uploads (app 1.6)', () => {
  const xml = read('mobile/android/app/src/main/AndroidManifest.xml');
  const p = permissions(xml);
  assert.ok(p.includes('android.permission.RECORD_AUDIO'));
  assert.ok(p.includes('android.permission.MODIFY_AUDIO_SETTINGS'));
  // App 1.6: the camera is for taking a photo to upload in the CRM, never in the background.
  assert.ok(!xml.includes('FOREGROUND_SERVICE_CAMERA'), 'no camera in the background');
  assert.ok(!xml.includes('FOREGROUND_SERVICE_MICROPHONE'), 'no recording in the background');
  assert.match(xml, /android\.hardware\.microphone" android:required="false"/);
  assert.match(xml, /Call sync never uses it/);
});

test('call sync (built in and the separate app) never asks for the microphone', () => {
  for (const f of ['mobile/android/callsync-lib/AndroidManifest.xml', 'callsync/app/src/main/AndroidManifest.xml']) {
    const p = permissions(read(f));
    assert.ok(!p.includes('android.permission.RECORD_AUDIO'), f);
    assert.ok(!p.some((x) => /MICROPHONE|CAMERA/.test(x)), f);
  }
  const files = [...sources('callsync'), ...sources('mobile/android/callsync-lib')];
  assert.ok(files.length > 5, 'call sync sources were found');
  for (const f of files) {
    const code = read(f);
    assert.doesNotMatch(code, /\bMediaRecorder\b|\bAudioRecord\b|RECORD_AUDIO/, f);
  }
});

test('version 1.6 (code 8), same debug signing as before', () => {
  const gradle = read('mobile/android/app/build.gradle');
  assert.match(gradle, /versionCode 8\b/);
  assert.match(gradle, /versionName "1\.6"/);
  assert.doesNotMatch(gradle, /signingConfig/);
});

test('MainActivity: mic for the CRM only, sound only, and tells the web it can do voice', () => {
  const java = read('mobile/android/app/src/main/java/com/archstone/connect/MainActivity.java');
  assert.match(java, /extends BridgeWebChromeClient/);
  const at = java.indexOf('public void onPermissionRequest');
  assert.ok(at > 0, 'onPermissionRequest is overridden');
  const body = java.slice(at, java.indexOf('super.onPermissionRequest', at));
  assert.match(body, /getOrigin\(\)/);
  assert.match(body, /isCrmOrigin\(/);
  assert.match(body, /request\.deny\(\)/);
  assert.match(java, /RESOURCE_AUDIO_CAPTURE/);
  assert.match(java, /static boolean isCrmOrigin\(String origin\)/);
  assert.match(java, /@JavascriptInterface\s+public boolean micVoice\(\) \{\s+return onCrmPage\(\);/);
  assert.match(java, /setWebChromeClient\(new VoiceChromeClient\(this, getBridge\(\)\)\)/);
  // App 1.5: RECORD_AUDIO is asked for only when the person switches "Hey CRM" on, never at app start.
  const create = java.slice(java.indexOf('public void onCreate(Bundle'), java.indexOf('\n    }\n', java.indexOf('public void onCreate(Bundle')));
  assert.ok(create.length > 50, 'onCreate was found');
  assert.doesNotMatch(create, /RECORD_AUDIO|requestPermissions|startWake|listenForWake/, 'the mic is never asked for at app start');
  assert.equal([...java.matchAll(/requestPermissions\([^;]*RECORD_AUDIO/g)].length, 1, 'asked for in the wake start path only');
});

// ---------- The web side, with a fake window ----------
const savedNavigator = Object.getOwnPropertyDescriptor(globalThis, 'navigator');
after(() => {
  const g = globalThis as any;
  for (const k of ['window', 'MediaRecorder', 'SpeechSynthesisUtterance']) delete g[k];
  if (savedNavigator) Object.defineProperty(globalThis, 'navigator', savedNavigator);
});

test('appVoiceOk(): browser yes, old app no, app 1.4 yes', async () => {
  const { appVoiceOk } = await import('../web/src/lib/device.ts');
  assert.equal(appVoiceOk({}), true, 'not in the app');
  assert.equal(appVoiceOk({ ArchstoneApp: { pushToken: () => '', takeLink: () => '' } }), false, 'app 1.3 and older');
  assert.equal(appVoiceOk({ ArchstoneApp: { pushToken: () => '', takeLink: () => '', micVoice: () => true } }), true, 'app 1.4');
  assert.equal(appVoiceOk({ ArchstoneApp: { pushToken: () => '', takeLink: () => '', micVoice: () => { throw new Error('x'); } } }), false);
});

test('voiceSupport() inside app 1.4: mic and recorder on, browser speech recognition off', async () => {
  const g = globalThis as any;
  g.window = {
    isSecureContext: true,
    ArchstoneApp: { pushToken: () => '', takeLink: () => '', micVoice: () => true },
    webkitSpeechRecognition: class {},
    speechSynthesis: { getVoices: () => [], speak: () => undefined, cancel: () => undefined },
  };
  Object.defineProperty(globalThis, 'navigator', { value: { userAgent: 'test', mediaDevices: { getUserMedia: async () => ({}) } }, configurable: true, writable: true });
  g.MediaRecorder = class { static isTypeSupported = (t: string) => t === 'audio/webm;codecs=opus'; };
  g.SpeechSynthesisUtterance = class {};
  const voice = await import('../web/src/lib/voice.ts');
  const s = voice.voiceSupport();
  assert.deepEqual([s.mic, s.recorder, s.browserStt, s.reason], [true, true, false, null]);

  g.window = { ...g.window, ArchstoneApp: { pushToken: () => '', takeLink: () => '' } };
  const old = voice.voiceSupport();
  assert.deepEqual([old.mic, old.reason], [false, 'Update the Archstone Connect app to use voice.']);
});
