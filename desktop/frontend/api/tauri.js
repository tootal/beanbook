const tauri = window.__TAURI__;

export function invoke(cmd, args = {}) {
  return tauri.core.invoke(cmd, args);
}

export function listen(event, handler) {
  return tauri.event.listen(event, handler);
}
