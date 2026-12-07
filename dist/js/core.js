// Çekirdek istemcisi: worker ile mesajlaşma (her çağrı bir Promise döndürür)
export class Core {
  constructor() {
    this.w = new Worker('worker.js');
    this.seq = 0; this.waiting = new Map(); this.onProgress = null;
    this.w.onmessage = (e) => {
      const d = e.data;
      if (d.type === 'progress') { this.onProgress && this.onProgress(d.phase, d.value); return; }
      const p = this.waiting.get(d.id);
      if (!p) return;
      this.waiting.delete(d.id);
      d.error ? p.reject(new Error(d.error)) : p.resolve(d.result);
    };
    this.w.onerror = (e) => { for (const p of this.waiting.values()) p.reject(new Error('Çekirdek hatası: ' + (e.message || 'bilinmiyor'))); this.waiting.clear(); };
  }
  call(cmd, args = {}, transfer = []) {
    const id = ++this.seq;
    return new Promise((resolve, reject) => { this.waiting.set(id, { resolve, reject }); this.w.postMessage({ id, cmd, args }, transfer); });
  }
}
