'use strict';
// Puente con el backend Rust: misma interfaz window.api que el
// preload de Electron, para reutilizar la interfaz tal cual.
// Autor: Ángel
window.api = {
  call: async (name, ...args) => {
    const r = await window.__TAURI__.core.invoke('api_call', { name, args });
    if (!r.ok) throw new Error(r.error);
    return r.data;
  },
  onProgress: fn => { window.__TAURI__.event.listen('progress', e => fn(e.payload)); },
  onAuthPrompt: fn => { window.__TAURI__.event.listen('auth-prompt', e => fn(e.payload)); },
};
