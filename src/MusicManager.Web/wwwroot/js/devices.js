// The Android app's setup JSON to the clipboard (Einstellungen › Android-App › device › Kopieren). Fetched only on
// the click, so the credentials are not part of the page.
window.mmDevices = {
    async copyFromUrl(url) {
        try {
            const response = await fetch(url, { cache: 'no-store' });
            if (!response.ok) return false;
            await navigator.clipboard.writeText(await response.text());
            return true;
        } catch { return false; }
    },
};
