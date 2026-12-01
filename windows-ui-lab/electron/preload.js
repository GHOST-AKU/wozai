'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('roomLab', {
  scene: () => ipcRenderer.invoke('scene'),
  ready: () => ipcRenderer.send('scene-ready'),
  open: () => ipcRenderer.send('nearby'),
  send: text => ipcRenderer.invoke('send', text),
  chooseFile: () => ipcRenderer.invoke('choose-file'),
  observe: text => ipcRenderer.send('observed', text),
  onLine: callback => ipcRenderer.on('core-line', (_, text) => callback(text))
});
