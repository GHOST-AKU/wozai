'use strict';

const chat = document.querySelector('#chat');
const nearby = document.querySelector('#nearby');
const status = document.querySelector('#status');
const composer = document.querySelector('#composer');
const history = document.querySelector('#history');
const room = window.roomLab;
const chatRows = [];
const liveRows = [];
let live = false;
let ready = false;

function render() {
  history.replaceChildren();
  for (const [kind, time, body] of live ? liveRows : chatRows) {
    const bubble = document.createElement('div');
    bubble.className = 'bubble';
    if (kind === 'outgoing') bubble.classList.add('outgoing');
    if (kind === 'image') {
      const image = document.createElement('img');
      image.src = '../../assets/wozai.png';
      image.alt = body;
      bubble.append(image);
    }
    const label = document.createElement('div');
    label.textContent = body;
    const stamp = document.createElement('small');
    stamp.textContent = time;
    bubble.append(label, stamp);
    history.append(bubble);
  }
  history.scrollTop = history.scrollHeight;
}

function updateStatus() {
  status.textContent = live ? (ready ? '本地回环 · 已加入' : '正在启动本地 Mesh…') : '私聊 · 样例';
}

function page(showNearby) {
  live = showNearby;
  chat.setAttribute('aria-pressed', String(!live));
  nearby.setAttribute('aria-pressed', String(live));
  document.querySelector('#title').textContent = live ? '附近' : '林间 · 设计';
  updateStatus();
  render();
  composer.focus();
  if (live) room.open();
}

chat.addEventListener('click', () => page(false));
nearby.addEventListener('click', () => page(true));
document.addEventListener('keydown', event => {
  if (event.ctrlKey && (event.key === '1' || event.key === '2')) {
    event.preventDefault();
    page(event.key === '2');
  }
});
document.querySelector('form').addEventListener('submit', async event => {
  event.preventDefault();
  const message = composer.value.trim();
  const currentRoom = live;
  if (!message || (currentRoom && !await room.send(message))) return;
  (currentRoom ? liveRows : chatRows).push(['outgoing', '现在', message]);
  composer.value = '';
  render();
});
document.querySelector('#attach').addEventListener('click', async () => {
  const target = live ? liveRows : chatRows;
  const file = await room.chooseFile();
  if (file) {
    target.push(['outgoing', '附件样例', file]);
    render();
  }
});
room.onLine(line => {
  if (line.startsWith('Nearby · ')) {
    ready = true;
    updateStatus();
    room.observe('ready');
  } else if (line.startsWith('Core error')) {
    status.textContent = '无法启动本地 Mesh';
  } else {
    const match = /^\d+  (.+?)  (.*)$/.exec(line);
    if (!match) return;
    liveRows.push(['incoming', match[1], match[2]]);
    if (live) render();
    room.observe('received|' + match[2]);
  }
});
room.scene().then(async rows => {
  chatRows.push(...rows);
  render();
  await Promise.allSettled([...history.querySelectorAll('img')].map(image => image.decode()));
  room.ready();
});
