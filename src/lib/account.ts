export interface AccountUser { id: string; name: string; email: string; }
export interface AccountState { enabled: boolean; user: AccountUser | null; }
let account: Promise<AccountState> | undefined;
let current: AccountState | undefined;

function isUser(value: unknown): value is AccountUser {
  return !!value && typeof value === 'object' && 'id' in value && typeof value.id === 'string'
    && 'name' in value && typeof value.name === 'string' && 'email' in value && typeof value.email === 'string';
}

export async function fetchAccountState(): Promise<AccountState> {
    const response = await fetch('/api/account', { credentials: 'same-origin', cache: 'no-store' });
    if (!response.ok) throw new Error('Account status is unavailable. Reading remains public; personal tools need a working connection.');
    const value: unknown = await response.json();
    if (!value || typeof value !== 'object' || !('enabled' in value) || typeof value.enabled !== 'boolean' || !('user' in value)) throw new Error('The account service returned an invalid response.');
    const user = value.user;
    if (user !== null && !isUser(user)) {
      throw new Error('The account service returned an invalid user.');
    }
    return { enabled: value.enabled, user };
}

export function getAccountState(): Promise<AccountState> {
  return account ??= fetchAccountState().then((state) => {
    current = state;
    document.dispatchEvent(new CustomEvent('notebook-account-ready', { detail: state }));
    return state;
  });
}

export function savedLocation() { return current?.user ? 'Saved to your account' : 'Saved on this device'; }
export function storageDescription() { return current?.user ? 'your account' : 'this browser'; }
export function progressLocation() { return current?.user ? 'your account' : 'on this device'; }
