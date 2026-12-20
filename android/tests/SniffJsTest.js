// Fake-DOM test for the sniff JS embedded in MainActivity.
// Usage: node tests/SniffJsTest.js /tmp/glide-sniff.js
const fs = require('fs');
const vm = require('vm');
const js = fs.readFileSync(process.argv[2], 'utf8');

let passed = 0, failed = 0;
function check(name, cond) {
  if (cond) { passed++; console.log('PASS ' + name); }
  else { failed++; console.log('FAIL ' + name); }
}

const calls = [];
global.GlideBridge = {
  addStreamFrom: (url, referer, fromVideo) =>
    calls.push(['stream', url, referer, fromVideo]),
  addStream: (url) => calls.push(['stream', url, '', 0]),
  addVideoStream: (url) => calls.push(['stream', url, '', 1]),
  addEmbed: (url) => calls.push(['embed', url]),
  reportMse: (info) => calls.push(['mse', info]),
  reportPlaying: (src, title, dur, w, h, playing) =>
    calls.push(['playing', src, title, dur, playing]),
  logSniff: (line) => calls.push(['log', line]),
};

const video = {
  currentSrc: 'https://cdn.example.com/movie/playlist.txt?tok=1',
  src: '', videoWidth: 1280, videoHeight: 720, duration: 5400,
  paused: false, ended: false, readyState: 4,
  querySelectorAll: () => [],
};
const iframe = {
  src: 'https://f4splay.vip/e/tqqga38n',
  addEventListener: () => {},
  get contentWindow() { throw new Error('cross-origin'); },
};
const listeners = {};
const documentStub = {
  title: 'Real Movie',
  documentElement: {
    innerHTML: '<script>var c={"file":"https:\\/\\/cdn.example.com\\/master.m3u8"};</script>',
  },
  querySelectorAll: (sel) => {
    if (sel === 'video') return [video];
    if (sel === 'iframe') return [iframe];
    if (sel === 'source') return [];
    return [];
  },
  addEventListener: (name, fn) => { listeners[name] = fn; },
};
class FakeXHR {
  open(method, url) { this._url = url; }
  addEventListener(name, fn) { this._load = fn; }
}
class FakeMediaSource {}
class FakeSourceBuffer { appendBuffer() {} }

global.window = global;
global.document = documentStub;
global.location = { href: 'https://site.example.com/watch/123' };
global.navigator = {};
global.performance = { getEntriesByType: () => [
  { name: 'https://cdn.example.com/movie/720p/seg_00001.ts' },
  { name: 'https://cdn.twinrdengine.com/abc_360p.mp4' },
] };
global.XMLHttpRequest = FakeXHR;
global.MediaSource = FakeMediaSource;
global.SourceBuffer = FakeSourceBuffer;
global.jwplayer = () => ({
  getPlaylist: () => [{ file: 'https://cdn.example.com/jw/master.m3u8',
    sources: [{ file: 'https://cdn.example.com/jw/720.m3u8' }] }],
  getPlaylistItem: () => null,
});
global.fetch = (url) => Promise.resolve({
  clone: () => ({ text: () => Promise.resolve(
    '{"src":"https://cdn.example.com/api/playlist.txt"}') }),
});
const realSetInterval = setInterval;
global.setInterval = () => 0;

vm.runInThisContext(js);

const streams = calls.filter(c => c[0] === 'stream').map(c => c[1]);
check('playing video playlist.txt sent fromVideo',
  calls.some(c => c[0] === 'stream'
    && c[1].includes('playlist.txt') && c[3] === 1));
check('playing reported with title/duration',
  calls.some(c => c[0] === 'playing' && c[2] === 'Real Movie'
    && c[3] === 5400 && c[4] === true));
check('cross-origin iframe embed reported',
  calls.some(c => c[0] === 'embed'
    && c[1] === 'https://f4splay.vip/e/tqqga38n'));
check('innerHTML master.m3u8 scanned',
  streams.some(u => u.includes('master.m3u8')));
check('JW playlist sent', streams.some(u => u.includes('/jw/master.m3u8')));
check('performance segment sent',
  streams.some(u => u.includes('seg_00001.ts')));

// fetch hook + response-body scan
(async () => {
  calls.length = 0;
  await window.fetch('https://f4splay.vip/api/play/tqqga38n');
  await new Promise(r => realSetInterval(r, 10));
  check('fetch URL sent', calls.some(c => c[0] === 'stream'
    && c[1].includes('/api/play/')));
  check('fetch body media scanned', calls.some(c => c[0] === 'stream'
    && c[1].includes('/api/playlist.txt')));

  // XHR hook
  calls.length = 0;
  const xhr = new XMLHttpRequest();
  xhr.open('GET', 'https://cdn.example.com/xhr/index.m3u8');
  xhr.responseText = '{"file":"https://cdn.example.com/xhr/movie.mp4"}';
  if (xhr._load) xhr._load();
  check('XHR URL sent', calls.some(c => c[0] === 'stream'
    && c[1].includes('/xhr/index.m3u8')));
  check('XHR body media scanned', calls.some(c => c[0] === 'stream'
    && c[1].includes('/xhr/movie.mp4')));

  // MSE hooks
  calls.length = 0;
  const ms = new MediaSource();
  // Node URL.createObjectURL only accepts Blob; stub base first is
  // already wrapped, so just verify appendBuffer reporting.
  const sb = new SourceBuffer();
  sb.appendBuffer(new ArrayBuffer(8));
  check('MSE appendBuffer reported',
    calls.some(c => c[0] === 'mse' && c[1].includes('appendBuffer')));

  console.log(`RESULT passed=${passed} failed=${failed}`);
  process.exit(failed > 0 ? 1 : 0);
})();
