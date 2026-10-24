import { getAccountState, fetchAccountState } from './account';
import { required, showError } from './personal-ui';

const feedback = required<HTMLElement>(document, '#account-feedback');
const signIn = required<HTMLAnchorElement>(document, '.account-sign-in');
const signOut = required<HTMLButtonElement>(document, '#account-sign-out');
const changes = typeof BroadcastChannel === 'function' ? new BroadcastChannel('engg-md-account-change') : undefined;
if (changes) changes.onmessage = () => location.reload();
signIn.href = `/login/?returnTo=${encodeURIComponent(location.pathname + location.search + location.hash)}`;

void getAccountState().then(({ user, enabled }) => {
  signIn.hidden = !!user;
  signIn.title = enabled ? 'Sign in with Google to save your notebook online' : 'Cloud sync setup is pending; browser-local tools still work';
  signOut.hidden = !user;
  const name = required<HTMLElement>(document, '#account-name');
  name.hidden = !user;
  name.textContent = user?.name || user?.email || '';
  for (const label of document.querySelectorAll('[data-storage-badge]')) label.textContent = user ? 'SYNCED TO YOUR ACCOUNT' : 'ON THIS DEVICE';
  for (const label of document.querySelectorAll('[data-storage-privacy]')) label.textContent = user ? 'Private to your account. Saved online.' : 'Private to this browser.';
  let checkedAt = 0;
  window.addEventListener('focus', () => {
    if (Date.now() - checkedAt < 5000) return;
    checkedAt = Date.now();
    void fetchAccountState().then((next) => {
      if (next.user?.id !== user?.id) location.reload();
    }).catch((error: unknown) => { feedback.classList.remove('visually-hidden'); showError(feedback, error); });
  });
}).catch((error: unknown) => { feedback.classList.remove('visually-hidden'); showError(feedback, error); });

signOut.addEventListener('click', () => {
  const event = new Event('notebook-before-account-change', { cancelable: true });
  document.dispatchEvent(event);
  if (event.defaultPrevented) {
    feedback.classList.remove('visually-hidden');
    showError(feedback, new Error('Save or discard open edits and wait for pending saves before signing out.'));
    return;
  }
  signOut.disabled = true;
  void import('better-auth/client').then(async ({ createAuthClient }) => {
    const result = await createAuthClient().signOut();
    if (result.error) throw new Error(result.error.message || 'Sign-out failed. Please retry.');
    changes?.postMessage('changed');
    location.reload();
  }).catch((error: unknown) => {
    signOut.disabled = false;
    feedback.classList.remove('visually-hidden');
    showError(feedback, error);
  });
});
