import { createMarkdownEditor } from './rich-editor';
import {
  getPersonalStore, isPersonalRecord, newRecordId, personalRecordUrl,
  type DocumentRecord, type PersonalRecord,
} from './personal-store';
import { downloadFile, required, showError, showStatus } from './personal-ui';
import { protectPendingWrites } from './pending-writes';
import { getAccountState, savedLocation, storageDescription } from './account';
import { IndexedDbPersonalStore } from './personal-store';

const store = getPersonalStore();
const status = required<HTMLElement>(document, '#self-status');
const trackWrite = protectPendingWrites(status);
const title = required<HTMLInputElement>(document, '#self-title');
const search = required<HTMLInputElement>(document, '#self-search');
const saveButton = required<HTMLButtonElement>(document, '#self-save');
const saveState = required<HTMLElement>(document, '#self-save-state');
const edit = required<HTMLElement>(document, '#self-edit');
let records: PersonalRecord[] = [];
let draft: DocumentRecord | undefined;
let dirty = false;
let saving = false;
let refreshGeneration = 0;
const editor = createMarkdownEditor(required(document, '#self-editor-host'), () => setDirty(true), 'Document body');

function setDirty(value: boolean) {
  dirty = value;
  saveState.textContent = value ? 'Unsaved changes' : '';
}
function canDiscard() { return !dirty || confirm('Discard the unsaved page edits?'); }
async function run(action: () => Promise<void>) {
  try { await action(); } catch (error) { showError(status, error); }
}
function selectDocument(record?: DocumentRecord): boolean {
  if (saving || !canDiscard()) return false;
  draft = record ?? {
    id: newRecordId('document'), kind: 'document', resource: '/self/', title: '',
    markdown: '', revision: 0, updatedAt: new Date().toISOString(),
  };
  title.value = draft.title;
  editor.setMarkdown(draft.markdown);
  required<HTMLElement>(document, '#self-empty').hidden = true;
  edit.hidden = false;
  required<HTMLElement>(document, '#self-delete').hidden = !draft.revision;
  setDirty(false);
  showStatus(status, '');
  history.replaceState(null, '', personalRecordUrl(draft));
  renderLibrary();
  title.focus();
  return true;
}
function renderLibrary() {
  const pages = required<HTMLElement>(document, '#self-pages');
  const notes = required<HTMLElement>(document, '#self-reading-notes');
  const boards = required<HTMLElement>(document, '#self-boards');
  pages.replaceChildren();
  notes.replaceChildren();
  boards.replaceChildren();
  const query = search.value.toLocaleLowerCase().trim();
  for (const record of [...records].sort((a, b) => b.updatedAt.localeCompare(a.updatedAt))) {
    if (record.kind !== 'document' && record.kind !== 'note' && record.kind !== 'highlight' && record.kind !== 'board') continue;
    const heading = record.kind === 'highlight' ? `Highlight · ${record.anchor.exact.slice(0, 100)}` : record.title || 'Untitled';
    const body = record.kind === 'highlight' ? record.anchor.exact : record.kind === 'board'
      ? record.pages.map((page) => `${page.title} ${page.explanation}`).join(' ')
      : `${record.markdown} ${record.kind === 'note' ? record.anchor?.exact ?? '' : ''}`;
    if (query && !`${heading} ${body}`.toLocaleLowerCase().includes(query)) continue;
    const entry = document.createElement(record.kind === 'document' ? 'button' : 'a');
    entry.className = 'personal-entry';
    entry.textContent = heading;
    if (entry instanceof HTMLButtonElement && record.kind === 'document') {
      entry.type = 'button';
      entry.setAttribute('aria-current', String(record.id === draft?.id));
      entry.addEventListener('click', () => void run(async () => { selectDocument(record); }));
      pages.append(entry);
    } else if (entry instanceof HTMLAnchorElement) {
      entry.href = personalRecordUrl(record);
      (record.kind === 'board' ? boards : notes).append(entry);
    }
  }
  if (!pages.childElementCount) pages.textContent = query ? 'No matching pages.' : 'Your next idea starts here.';
  if (!notes.childElementCount) notes.textContent = query ? 'No matching notes or highlights.' : 'Notes and highlights from your reading appear here.';
  if (!boards.childElementCount) boards.textContent = query ? 'No matching boards.' : 'Sketch an architecture in your whiteboard.';
}
async function refresh() {
  const generation = ++refreshGeneration;
  const loaded = await store.list();
  if (generation !== refreshGeneration) return;
  records = loaded;
  renderLibrary();
}
for (const id of ['self-new', 'self-start']) {
  required(document, `#${id}`).addEventListener('click', () => void run(async () => { selectDocument(); }));
}
title.addEventListener('input', () => setDirty(true));
search.addEventListener('input', renderLibrary);
saveButton.addEventListener('click', () => void run(async () => {
  if (!draft || saving) return;
  const heading = title.value.trim();
  if (!heading) { title.focus(); throw new Error('Give the page a title before saving.'); }
  saving = true;
  saveButton.disabled = true;
  const markdown = editor.getMarkdown();
  try {
    draft = await trackWrite(store.save({ ...draft, title: heading, markdown }, draft.revision || null));
    const unchanged = title.value.trim() === heading && editor.getMarkdown() === markdown;
    setDirty(!unchanged);
    saveState.textContent = unchanged ? savedLocation() : 'Newer edits are not saved yet';
    required<HTMLElement>(document, '#self-delete').hidden = false;
    await refresh();
  } finally { saving = false; saveButton.disabled = false; }
}));
required(document, '#self-delete').addEventListener('click', () => void run(async () => {
  if (!draft?.revision || saving || !confirm('Delete this saved page?')) return;
  await trackWrite(store.remove(draft.id, draft.revision));
  draft = undefined;
  setDirty(false);
  edit.hidden = true;
  required<HTMLElement>(document, '#self-empty').hidden = false;
  history.replaceState(null, '', '/self/');
  await refresh();
  showStatus(status, 'Page deleted.');
}));
required(document, '#self-export-markdown').addEventListener('click', () => {
  const filename = (title.value.trim() || 'untitled').replace(/[^\p{L}\p{N}_-]+/gu, '-').slice(0, 100);
  downloadFile(`${filename}.md`, editor.getMarkdown(), 'text/markdown;charset=utf-8');
});
required(document, '#self-backup').addEventListener('click', () => void run(async () => {
  if (dirty || saving) throw new Error('Save the open page before exporting all personal data. Export .md can download the current draft.');
  const saved = await store.list();
  downloadFile('engg-md-personal-backup.json', JSON.stringify({ format: 'engg-md-personal', version: 1, records: saved }, null, 2), 'application/json');
  showStatus(status, `Exported ${saved.length} saved items. Keep the backup private.`);
}));
required<HTMLInputElement>(document, '#self-restore').addEventListener('change', (event) => void run(async () => {
  const input = event.currentTarget as HTMLInputElement;
  const file = input.files?.[0];
  input.value = '';
  if (!file) return;
  const backup: unknown = JSON.parse(await file.text());
  if (typeof backup !== 'object' || backup === null || !('format' in backup) || backup.format !== 'engg-md-personal'
    || !('version' in backup) || backup.version !== 1 || !('records' in backup) || !Array.isArray(backup.records)
    || !backup.records.every(isPersonalRecord)) throw new Error('This is not a supported engg-md backup. Nothing was imported.');
  if (new Set(backup.records.map((record) => record.id)).size !== backup.records.length) throw new Error('The backup contains duplicate IDs. Nothing was imported.');
  const existing = new Set((await store.list()).map((record) => record.id));
  const fresh = backup.records.filter((record) => !existing.has(record.id));
  let imported = 0;
  let reused = 0;
  try {
    for (const record of fresh) {
      const saved = await trackWrite(store.save(record, null));
      if (saved.id === record.id) imported++;
      else reused++;
    }
  } catch (error) {
    const detail = error instanceof Error ? error.message : 'Storage failed.';
    throw new Error(`Import stopped after ${imported}/${fresh.length} new items. Those items remain saved; retry skips existing IDs. ${detail}`);
  }
  await refresh();
  const existingCount = backup.records.length - fresh.length + reused;
  showStatus(status, `Imported ${imported} item${imported === 1 ? '' : 's'}; ${existingCount} existing item${existingCount === 1 ? ' was' : 's were'} left unchanged.`);
}));
required<HTMLInputElement>(document, '#self-import-markdown').addEventListener('change', (event) => void run(async () => {
  const input = event.currentTarget as HTMLInputElement;
  const file = input.files?.[0];
  input.value = '';
  if (!file || saving || !canDiscard()) return;
  const record = await trackWrite(store.save<DocumentRecord>({
    id: newRecordId('document'), kind: 'document', resource: '/self/', title: file.name.replace(/\.(md|markdown)$/i, ''),
    markdown: await file.text(), revision: 0, updatedAt: new Date().toISOString(),
  }, null));
  setDirty(false);
  await refresh();
  selectDocument(record);
  showStatus(status, `Markdown imported. ${savedLocation()}.`);
}));
window.addEventListener('keydown', (event) => {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 's' && draft) {
    event.preventDefault();
    saveButton.click();
  }
});
window.addEventListener('beforeunload', (event) => { if (dirty || saving) event.preventDefault(); });
document.addEventListener('notebook-before-account-change', (event) => { if (dirty || saving) event.preventDefault(); });
window.addEventListener('hashchange', () => void run(async () => {
  const id = decodeURIComponent(location.hash.slice(1));
  const record = records.find((item): item is DocumentRecord => item.kind === 'document' && item.id === id);
  if (record && !selectDocument(record) && draft) history.replaceState(null, '', personalRecordUrl(draft));
}));
store.subscribe(() => void run(refresh));
void run(async () => {
  await refresh();
  for (const id of ['self-new', 'self-start', 'self-backup']) required<HTMLButtonElement>(document, `#${id}`).disabled = false;
  const id = decodeURIComponent(location.hash.slice(1));
  const record = records.find((item): item is DocumentRecord => item.kind === 'document' && item.id === id);
  if (record) selectDocument(record);
  else if (id) showStatus(status, `This page is not stored in ${storageDescription()}. Restore a backup to bring it here.`);
  const { user } = await getAccountState();
  if (user) {
    const local = new IndexedDbPersonalStore();
    const saved = await local.list();
    const section = required<HTMLElement>(document, '#cloud-local-import');
    section.hidden = !saved.length;
    required(section, '#cloud-local-import-copy').textContent = `${saved.length} saved browser-local item${saved.length === 1 ? '' : 's'} can be imported into ${user.email}.`;
    required<HTMLButtonElement>(section, '#cloud-local-import-button').addEventListener('click', () => {
      const importStatus = required<HTMLElement>(section, '#cloud-local-import-status');
      const button = required<HTMLButtonElement>(section, '#cloud-local-import-button');
      void (async () => {
        let imported = 0;
        try {
          if (dirty || saving) throw new Error('Save or discard the open draft before importing browser data.');
          saving = true;
          button.disabled = true;
          const existing = new Set((await store.list()).map((record) => record.id));
          let skipped = 0;
          await trackWrite((async () => {
            for (const record of await local.list()) {
              if (existing.has(record.id)) { skipped++; continue; }
              const saved = await store.save(record, null);
              existing.add(saved.id);
              if (saved.id === record.id) imported++; else skipped++;
            }
          })());
          await refresh();
          showStatus(importStatus, `Imported ${imported} items; ${skipped} existing items were left unchanged. Browser copies are untouched.`);
        } catch (error) {
          const detail = error instanceof Error ? error.message : 'The import failed.';
          showError(importStatus, new Error(`${detail} ${imported} items were imported. Browser copies are untouched; retry skips existing account IDs.`));
        } finally { saving = false; button.disabled = false; }
      })();
    });
  }
});
