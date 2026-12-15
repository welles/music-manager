// The Android app's setup JSON to the clipboard (Einstellungen › Android-App › device › Kopieren). Handled here in
// the click itself, not over the Blazor circuit: Safari (and Firefox once the activation is over) only allow a
// clipboard write that starts in the user's gesture, so the write starts right away with the fetch as its content.
// Fetched only on the click, so the credentials are not part of the page.
(() => {
    async function copy(url) {
        const text = () => fetch(url, { cache: 'no-store' })
            .then(r => { if (!r.ok) throw new Error(`HTTP ${r.status}`); return r.text(); });
        if (window.ClipboardItem && navigator.clipboard.write) {
            const blob = text().then(t => new Blob([t], { type: 'text/plain' }));
            await navigator.clipboard.write([new ClipboardItem({ 'text/plain': blob })]);
        } else {
            await navigator.clipboard.writeText(await text());
        }
    }

    document.addEventListener('click', async e => {
        const button = e.target instanceof Element ? e.target.closest('[data-mm-copy-url]') : null;
        if (!button) return;
        const label = button.querySelector('.mud-button-label') ?? button;
        const original = button.dataset.mmLabel ??= label.textContent;
        let ok = true;
        try { await copy(button.dataset.mmCopyUrl); } catch { ok = false; }
        label.textContent = ok ? 'Kopiert' : 'Kopieren fehlgeschlagen';
        setTimeout(() => { label.textContent = original; }, 2500);
    });
})();
