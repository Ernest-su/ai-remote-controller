const toast = (message) => {
  const element = document.querySelector('#toast');
  element.textContent = message;
  element.hidden = false;
  clearTimeout(window.toastTimer);
  window.toastTimer = setTimeout(() => { element.hidden = true; }, 2600);
};
document.addEventListener('click', async (event) => {
  const copy = event.target.closest('[data-copy]');
  if (copy) {
    try {
      if (navigator.clipboard && window.isSecureContext) await navigator.clipboard.writeText(copy.dataset.copy);
      else {
        const field = document.createElement('textarea');
        field.value = copy.dataset.copy;
        field.className = 'clipboard-field';
        document.body.append(field);
        field.select();
        const success = document.execCommand('copy');
        field.remove();
        if (!success) throw new Error('copy');
      }
      toast('地址已复制');
    } catch { toast('无法自动复制，请长按页面上的地址复制。'); }
  }
  if (event.target.closest('[data-reload]')) window.location.reload();
});
let checking = false;
setInterval(async () => {
  if (document.hidden || checking) return;
  checking = true;
  try {
    const response = await fetch(document.body.dataset.statusUrl, { cache: 'no-store' });
    if (!response.ok) return;
    const status = await response.json();
    if (status.revision !== document.body.dataset.revision) {
      document.querySelector('#update-notice').hidden = false;
    }
  } catch { /* Browsing and downloading remain available during a transient network failure. */ }
  finally { checking = false; }
}, 10000);
