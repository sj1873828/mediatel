'use strict';
// Autor: Ángel
const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('api', {
  call: async (name, ...args) => {
    const r = await ipcRenderer.invoke(name, ...args);
    if (!r.ok) throw new Error(r.error);
    return r.data;
  },
  onProgress: fn => ipcRenderer.on('progress', (_e, text) => fn(text)),
  onAuthPrompt: fn => ipcRenderer.on('auth-prompt', (_e, kind) => fn(kind)),
});
