// Fake-DOM test for AdShield.injectJs() click-ad layer:
// window.open popunder blocking, overlay click-trap neutralization,
// beforeunload/redirect traps. Real links, server buttons and
// player controls must keep working.
// Usage: node tests/AdShieldJsTest.js <injectJs-file>
'use strict';
const fs = require('fs');
let passed = 0, failed = 0;
function check(name, cond) {
  if (cond) { passed++; console.log('PASS ' + name); }
  else { failed++; console.log('FAIL ' + name); }
}

class FakeEl {
  constructor(tag, cls) {
    this.tagName = tag; this.className = cls || ''; this.id = '';
    this.nodeType = 1; this.href = ''; this.src = '';
    this.textContent = ''; this.style = {}; this.dataset = {};
    this.parentElement = null; this.children = [];
    this._rect = {left:0, top:0, right:800, bottom:450, width:800, height:450};
    this._cs = {position:'absolute', backgroundColor:'transparent',
      opacity:'1', display:'block', visibility:'visible',
      height:'450px', width:'800px',
      getPropertyValue: function() { return ''; }};
  }
  getBoundingClientRect() { return this._rect; }
  querySelector() { return null; }
  contains(other) { return this.children.indexOf(other) >= 0; }
  setAttribute() {}
  getAttribute() { return null; }
  appendChild(child) { this.children.push(child); return child; }
}

const video = new FakeEl('VIDEO', 'player-video');
const overlay = new FakeEl('A', 'click-layer');
overlay.href = 'https://rotating-ads.example.net/landing';
const playBtn = new FakeEl('DIV', 'play-button');
const controls = new FakeEl('DIV', 'player-controls');

const docHandlers = {};
const winHandlers = {};
const reports = [];
const openedTabs = [];
let intervalFn = null;
let assignCalls = [];

global.window = global;
Object.defineProperty(global, 'navigator', {value: {}, configurable: true});
global.location = {
  href: 'https://site.example/watch/123', host: 'site.example',
  assign: function(u) { assignCalls.push(u); },
  replace: function(u) { assignCalls.push(u); },
};
global.GlideBridge = {
  reportBlocked: function(kind, url) { reports.push(kind + ' ' + url); },
  openTab: function(url) { openedTabs.push(url); },
};
global.document = {
  title: 'Watch',
  head: new FakeEl('HEAD'), documentElement: new FakeEl('HTML'),
  body: new FakeEl('BODY'),
  getElementsByTagName: function() { return []; },
  createElement: function(tag) { return new FakeEl(tag.toUpperCase()); },
  querySelectorAll: function(sel) {
    if (sel === 'video') return [video];
    return [];
  },
  elementsFromPoint: function() { return [overlay, playBtn, controls, video]; },
  addEventListener: function(type, fn) {
    (docHandlers[type] = docHandlers[type] || []).push(fn);
  },
};
global.addEventListener = function(type, fn) {
  (winHandlers[type] = winHandlers[type] || []).push(fn);
};
global.getComputedStyle = function(el) { return el._cs; };
global.setInterval = function(fn) { intervalFn = fn; return 1; };

class HTMLElement {}
for (const prop of ['offsetHeight','offsetWidth','clientHeight','clientWidth','offsetParent']) {
  Object.defineProperty(HTMLElement.prototype, prop, {
    get: function() { return 0; }, configurable: true, enumerable: true,
  });
}
global.HTMLElement = HTMLElement;
class Element {}
Element.prototype.getBoundingClientRect = function() {
  return {left:0, top:0, right:0, bottom:0, width:0, height:0};
};
global.Element = Element;
class HTMLImageElement {}
Object.defineProperty(HTMLImageElement.prototype, 'src', {
  get: function() { return this._src || ''; },
  set: function(v) { this._src = v; },
  configurable: true, enumerable: true,
});
global.HTMLImageElement = HTMLImageElement;

const js = fs.readFileSync(process.argv[2], 'utf8');
eval(js);

function dispatchClick(target) {
  const ev = {target: target, prevented: false, stopped: false,
    preventDefault: function() { this.prevented = true; },
    stopPropagation: function() { this.stopped = true; },
    stopImmediatePropagation: function() { this.stopped = true; }};
  for (const fn of (docHandlers.click || [])) fn(ev);
  return ev;
}
function reported(kind) {
  return reports.some(r => r.indexOf(kind + ' ') === 0);
}

// window.open: ad URL -> fake window, reported, no tab
let w = window.open('https://htl-cdn.adtng.com/a7/creatives/1/ad.mp4');
check('window.open ad creative returns fake window',
  !!w && w.closed === false && w.location.href === 'about:blank');
check('window.open ad creative reported', reported('popup'));
check('window.open ad creative opens no tab', openedTabs.length === 0);
w.location.href = 'https://popunder.example.com/x';
check('fake window location set swallowed + reported',
  reported('popup-redirect'));

// window.open: blank popunder shell -> fake
w = window.open('about:blank');
check('window.open blank returns fake', !!w && reported('popup-blank'));

// window.open: cross-origin rotating domain, no real link -> blocked
w = window.open('https://rotating-ads.example.net/landing');
check('window.open cross-origin popunder blocked',
  !!w && reported('popup-cross-origin') && openedTabs.length === 0);

// Video click then cross-origin open -> blocked as video-click popunder
dispatchClick(video);
w = window.open('https://another-ads.example.org/go');
check('window.open after video click blocked',
  !!w && reported('popup-video-click') && openedTabs.length === 0);

// Real server-button link: click not prevented, open allowed to tab
const serverBtn = new FakeEl('A', 'server-btn');
serverBtn.href = 'https://embed.example.com/e/abcd1234';
serverBtn.textContent = 'F4';
let ev = dispatchClick(serverBtn);
check('server button click not prevented', !ev.prevented && !ev.stopped);
w = window.open(serverBtn.href);
check('window.open from real link opens tab',
  openedTabs.indexOf(serverBtn.href) >= 0);

// Same-origin open -> tab
w = window.open('https://site.example/next-episode');
check('window.open same-origin opens tab',
  openedTabs.indexOf('https://site.example/next-episode') >= 0);

// Ad anchor click prevented
const adLink = new FakeEl('A', '');
adLink.href = 'https://exoclick.com/click';
ev = dispatchClick(adLink);
check('ad link click prevented + reported',
  ev.prevented && reported('ad-link'));

// Empty overlay anchor over player, cross-origin -> prevented
ev = dispatchClick(overlay);
check('overlay link click prevented', ev.prevented);

// Overlay scan: trap gets pointer-events none, controls untouched
check('overlay scan interval registered', typeof intervalFn === 'function');
intervalFn();
check('overlay click-trap neutralized',
  overlay.style.pointerEvents === 'none' && reported('overlay-trap'));
check('play button untouched', playBtn.style.pointerEvents === undefined);
check('player controls untouched', controls.style.pointerEvents === undefined);

// beforeunload trap registration swallowed
window.addEventListener('beforeunload', function() {});
check('beforeunload listener not registered',
  !(winHandlers.beforeunload && winHandlers.beforeunload.length)
  && reported('beforeunload-trap'));
window.onbeforeunload = function() { return 'stay'; };
check('onbeforeunload setter swallowed', window.onbeforeunload === null);

// Redirect trap: ad assign blocked, same-origin assign passes
location.assign('https://popunder.example.com/away');
check('location.assign ad blocked',
  assignCalls.length === 0 && reported('redirect'));
location.assign('https://site.example/episode-2');
check('location.assign same-origin passes',
  assignCalls.indexOf('https://site.example/episode-2') >= 0);

// Form submit to ad host prevented
const formEv = {target: {action: 'https://adsterra.com/submit'},
  prevented: false,
  preventDefault: function() { this.prevented = true; },
  stopPropagation: function() {}};
for (const fn of (docHandlers.submit || [])) fn(formEv);
check('ad form submit prevented + reported',
  formEv.prevented && reported('ad-form'));

console.log('RESULT passed=' + passed + ' failed=' + failed);
process.exit(failed > 0 ? 1 : 0);
