'use strict';

const { app, BrowserWindow, dialog, ipcMain } = require('electron');
const { spawn } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const readline = require('node:readline');

const base = path.dirname(app.getPath('exe'));
let window;
let child;
let ready = false;
let profile;

ipcMain.handle('scene', () => {
  const rows = fs.readFileSync(path.join(base, 'assets', 'scene.txt'), 'utf8').trim();
  return rows.split(/\r?\n/).map(line => line.split('\t'));
});

ipcMain.on('nearby', () => {
  if (child) return;
  profile = fs.mkdtempSync(path.join(os.tmpdir(), 'wozai-ui-lab-'));
  const args = ['--profile', profile, '--name', 'Windows UI Lab',
    'nearby', '--bind', '127.0.0.1:0', '--no-discovery'];
  const peer = process.env.WOZAI_UI_PEER;
  if (peer && /^127\.0\.0\.1:[1-9][0-9]{0,4}$/.test(peer)) args.push('--peer', peer);
  child = spawn(path.join(base, 'core', 'nearbyim.exe'), args, { windowsHide: true });
  const emit = line => {
    if (window && !window.isDestroyed()) window.webContents.send('core-line', line);
  };
  readline.createInterface({ input: child.stdout }).on('line', line => {
    if (line.startsWith('Nearby · ')) ready = true;
    emit(line);
  });
  child.stderr.on('data', chunk => emit(chunk.toString('utf8').trim()));
  child.stdin.on('error', () => { ready = false; });
  child.on('error', () => emit('Core error'));
  child.once('close', () => {
    ready = false;
    child = null;
    fs.rmSync(profile, { recursive: true, force: true });
    profile = null;
  });
});

ipcMain.handle('send', (_, value) => {
  if (!ready || !child || !child.stdin.writable || typeof value !== 'string' ||
      !value || value.startsWith('/') || /[\r\n]/.test(value) || Buffer.byteLength(value) > 512) return false;
  child.stdin.write(value + '\n');
  return true;
});

ipcMain.handle('choose-file', async () => {
  if (!window) return '';
  const result = await dialog.showOpenDialog(window, { properties: ['openFile'], title: '选择一份文件' });
  return result.canceled ? '' : path.basename(result.filePaths[0]);
});

ipcMain.on('observed', (_, line) => {
  const output = process.env.WOZAI_UI_PROBE_DIR;
  if (output && typeof line === 'string' && /^(ready|received\|[^\r\n]{1,512})$/.test(line)) {
    fs.appendFileSync(path.join(output, 'observed.txt'), line + '\n', 'utf8');
  }
});

app.whenReady().then(() => {
  window = new BrowserWindow({
    width: 1080, height: 720, minWidth: 800, minHeight: 525,
    title: '我在 · Electron',
    show: false,
    backgroundColor: '#ffffff',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true, sandbox: true, nodeIntegration: false
    }
  });
  window.removeMenu();
  const firstPaint = new Promise(resolve => window.once('ready-to-show', resolve));
  const firstScene = new Promise(resolve => ipcMain.once('scene-ready', resolve));
  Promise.all([firstPaint, firstScene]).then(() => window.show());
  window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  window.webContents.on('will-navigate', event => event.preventDefault());
  window.loadFile(path.join(__dirname, 'index.html'));
});

app.on('window-all-closed', () => {
  if (!child) { app.quit(); return; }
  child.once('close', () => app.quit());
  child.stdin.end('/quit\n');
  setTimeout(() => child?.kill(), 1800).unref();
});
