import { showError, showStatus } from './personal-ui';

export function protectPendingWrites(feedback: HTMLElement) {
  const pending = new Set<Promise<unknown>>();
  document.addEventListener('notebook-before-account-change', (event) => { if (pending.size) event.preventDefault(); });
  let destinationUrl: string | undefined;
  let navigating = false;
  window.addEventListener('beforeunload', (event) => { if (pending.size) event.preventDefault(); });
  document.addEventListener('click', (event) => {
    if (!pending.size || event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    const link = event.target instanceof Element ? event.target.closest('a[href]') : null;
    if (!(link instanceof HTMLAnchorElement) || link.download || (link.target && link.target !== '_self')) return;
    const destination = new URL(link.href);
    if (!['http:', 'https:'].includes(destination.protocol)
      || (destination.origin === location.origin && destination.pathname === location.pathname && destination.search === location.search)) return;
    event.preventDefault();
    destinationUrl = destination.href;
    if (navigating) return;
    navigating = true;
    showStatus(feedback, 'Saving your changes before opening the next page…');
    void (async () => {
      try {
        while (pending.size) await Promise.all([...pending]);
        if (destinationUrl) location.assign(destinationUrl);
      } catch (error) { showError(feedback, error); }
      finally { navigating = false; destinationUrl = undefined; }
    })();
  }, true);
  return async function track<T>(operation: Promise<T>): Promise<T> {
    pending.add(operation);
    try { return await operation; }
    finally { pending.delete(operation); }
  };
}
