import { getPersonalStore, newRecordId, personalRecordUrl, type HighlightRecord, type NoteRecord, type PersonalRecord, type TextAnchor } from './personal-store';
import { captureAnchor, paintAnchors, resolveAnchor } from './text-anchors';
import { required, showError, showStatus } from './personal-ui';
import type { MarkdownEditor } from './rich-editor';
import { protectPendingWrites } from './pending-writes';
import { savedLocation, storageDescription, progressLocation } from './account';

const store = getPersonalStore();
const dialog = required<HTMLDialogElement>(document, '#notes-panel');
const feedback = required<HTMLElement>(document, '#personal-feedback');
const trackWrite = protectPendingWrites(feedback);
const status = required<HTMLElement>(dialog, '#notes-status');
const titleInput = required<HTMLInputElement>(dialog, '#note-title');
const editSection = required<HTMLElement>(dialog, '#note-edit');
const saveButton = required<HTMLButtonElement>(dialog, '#note-save');
const saveState = required<HTMLElement>(dialog, '#note-save-state');
const deleteButton = required<HTMLButtonElement>(dialog, '#note-delete');
const readingRoot = document.querySelector<HTMLElement>('[data-reading-root]');
const readingTools = document.querySelector<HTMLElement>('[data-reading-resource]');
const selectionActions = required<HTMLElement>(document, '#selection-actions');
let records: PersonalRecord[] = [];
let resource = '';
let resourceTitle = '';
let draft: NoteRecord | undefined;
let dirty = false;
let saving = false;
let editor: MarkdownEditor | undefined;
let editorLoading: Promise<MarkdownEditor> | undefined;
let selectionGeneration = 0;
let selectedAnchor: TextAnchor | undefined;
let refreshGeneration = 0;
type Annotation = NoteRecord | HighlightRecord;
let passageFocusTimer: ReturnType<typeof setTimeout> | undefined;

function pageAnnotations(): Annotation[] {
  return records.filter((record): record is Annotation =>
    (record.kind === 'highlight' || record.kind === 'note') && record.resource === readingTools?.dataset.readingResource);
}

function jumpToPassage(anchor: TextAnchor) {
  if (!readingRoot || saving || !canDiscard()) return;
  const target = resolveAnchor(readingRoot, anchor);
  if (!target) throw new Error('The original passage can no longer be located uniquely. Open Notes to see the saved quotation.');
  setDirty(false);
  selectionGeneration++;
  dialog.close();
  window.getSelection()?.removeAllRanges();
  const top = target.range.getBoundingClientRect().top + window.scrollY - 120;
  window.scrollTo({ top, behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth' });
  const element = target.range.startContainer.parentElement;
  document.querySelector('.annotation-target')?.classList.remove('annotation-target');
  clearTimeout(passageFocusTimer);
  element?.classList.add('annotation-target');
  passageFocusTimer = setTimeout(() => element?.classList.remove('annotation-target'), 2800);
}

async function removeAnnotation(record: Annotation) {
  if (saving) return;
  saving = true;
  saveButton.disabled = true;
  try {
    if (record.kind === 'highlight') await trackWrite(store.remove(record.id, record.revision));
    else {
      const { anchor, ...detached } = record;
      const saved = await trackWrite(store.save(detached, record.revision));
      if (draft?.id === record.id) {
        draft = { ...draft, revision: saved.revision };
        delete draft.anchor;
        required<HTMLElement>(dialog, '#note-anchor').hidden = true;
        required<HTMLElement>(dialog, '#note-anchor-actions').hidden = true;
      }
    }
    clearTimeout(passageFocusTimer);
    document.querySelector('.annotation-target')?.classList.remove('annotation-target');
    await refresh();
    showStatus(dialog.open ? status : feedback, record.kind === 'highlight' ? 'Highlight removed.' : 'Highlight detached. The saved note and any unsaved edits are kept.');
  } finally { saving = false; saveButton.disabled = false; }
}

function annotationButton(label: string, action: () => void | Promise<void>): HTMLButtonElement {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'personal-button';
  button.textContent = label;
  button.addEventListener('click', () => void run(async () => { await action(); }, dialog.open ? status : feedback));
  return button;
}

function renderAnnotationIndex() {
  const index = document.querySelector<HTMLElement>('#saved-annotations');
  if (!index || !readingTools) return;
  const annotations = pageAnnotations();
  index.hidden = !annotations.length;
  required(index, '#saved-annotation-count').textContent = String(annotations.length);
  const list = required(index, '#saved-annotation-list');
  list.replaceChildren();
  for (const record of annotations) {
    const entry = document.createElement('div');
    entry.className = 'saved-annotation';
    const link = document.createElement('a');
    link.href = personalRecordUrl(record);
    link.className = 'annotation-link';
    link.textContent = record.kind === 'note' ? record.title : record.anchor.exact;
    link.addEventListener('click', (event) => {
      if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
      event.preventDefault();
      void run(() => openPanel(record.resource, readingTools.dataset.readingTitle!, undefined, record.id), feedback);
    });
    entry.append(link);
    if (record.anchor) {
      const anchor = record.anchor;
      const actions = document.createElement('div');
      actions.className = 'annotation-actions';
      const jump = annotationButton('Read passage', () => jumpToPassage(anchor));
      jump.disabled = !readingRoot || !resolveAnchor(readingRoot, anchor);
      actions.append(jump, annotationButton(record.kind === 'note' ? 'Detach highlight' : 'Remove highlight', () => removeAnnotation(record)));
      entry.append(actions);
    }
    list.append(entry);
  }
}

function setDirty(value: boolean) {
  dirty = value;
  saveState.textContent = value ? 'Unsaved changes' : '';
}

async function run(operation: () => Promise<void>, target = status) {
  try { await operation(); } catch (error) { showError(target, error); }
}

function canDiscard(): boolean {
  return !dirty || window.confirm('Discard the unsaved note edits?');
}

async function selectNote(note?: NoteRecord, anchor?: TextAnchor) {
  if (saving || !canDiscard()) return;
  const generation = ++selectionGeneration;
  const targetResource = resource;
  if (!editor) {
    editorLoading ??= import('./rich-editor').then(({ createMarkdownEditor }) =>
      createMarkdownEditor(required(dialog, '#note-editor-host'), () => setDirty(true)));
    editor = await editorLoading;
  }
  if (generation !== selectionGeneration || resource !== targetResource || !dialog.open) return;
  draft = note ?? {
    id: newRecordId('note'), kind: 'note', resource, title: '', markdown: '',
    revision: 0, updatedAt: new Date().toISOString(), ...(anchor ? { anchor } : {}),
  };
  titleInput.value = draft.title;
  editor.setMarkdown(draft.markdown);
  const quote = required<HTMLElement>(dialog, '#note-anchor');
  quote.hidden = !draft.anchor;
  quote.textContent = draft.anchor?.exact ?? '';
  required<HTMLElement>(dialog, '#note-anchor-actions').hidden = !draft.anchor;
  required<HTMLButtonElement>(dialog, '#note-find-passage').disabled = !draft.anchor || !readingRoot || !resolveAnchor(readingRoot, draft.anchor);
  editSection.hidden = false;
  deleteButton.hidden = !draft.revision;
  setDirty(false);
  titleInput.focus();
}

function renderNotes() {
  const list = required<HTMLElement>(dialog, '#notes-list');
  list.replaceChildren();
  const notes = records.filter((item): item is NoteRecord => item.kind === 'note' && item.resource === resource);
  for (const note of notes.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt))) {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'personal-entry';
    button.textContent = note.title || 'Untitled note';
    button.setAttribute('aria-label', `Edit note: ${note.title || 'Untitled note'}`);
    button.addEventListener('click', () => void run(() => selectNote(note)));
    list.append(button);
  }
  if (!notes.length) list.textContent = 'No notes here yet.';
  const highlights = required<HTMLElement>(dialog, '#highlights-list');
  highlights.replaceChildren();
  for (const record of records.filter((item) => item.kind === 'highlight' && item.resource === resource)) {
    if (record.kind !== 'highlight') continue;
    const entry = document.createElement('div');
    entry.className = 'highlight-entry';
    entry.dataset.annotationId = record.id;
    entry.tabIndex = -1;
    const quote = document.createElement('blockquote');
    quote.textContent = record.anchor.exact;
    const jump = document.createElement('button');
    jump.type = 'button';
    jump.className = 'personal-button';
    jump.textContent = 'Find passage';
    const resolved = readingRoot && resolveAnchor(readingRoot, record.anchor);
    jump.disabled = !resolved;
    if (readingRoot && !resolved) {
      const warning = document.createElement('p');
      warning.textContent = 'The passage changed or is ambiguous. Your original selection is preserved.';
      warning.className = 'personal-status';
      entry.append(warning);
    }
    jump.addEventListener('click', () => void run(async () => jumpToPassage(record.anchor)));
    const remove = document.createElement('button');
    remove.type = 'button';
    remove.className = 'personal-button';
    remove.textContent = 'Remove highlight';
    remove.addEventListener('click', () => void run(async () => {
      await removeAnnotation(record);
    }));
    entry.prepend(quote);
    entry.append(jump, remove);
    highlights.append(entry);
  }
  if (!highlights.childElementCount) highlights.textContent = 'Select text in a reading page, then choose Highlight.';
}

async function refresh() {
  const generation = ++refreshGeneration;
  const loaded = await store.list();
  if (generation !== refreshGeneration) return;
  records = loaded;
  for (const input of document.querySelectorAll<HTMLInputElement>('[data-completion-resource]')) {
    const completed = records.find((record) => record.kind === 'completion' && record.resource === input.dataset.completionResource);
    input.checked = completed?.kind === 'completion' && completed.completed;
    input.disabled = false;
  }
  for (const button of document.querySelectorAll<HTMLButtonElement>('[data-note-resource]')) {
    button.disabled = false;
    const count = records.filter((record) => (record.kind === 'note' || record.kind === 'highlight') && record.resource === button.dataset.noteResource).length;
    const badge = button.querySelector<HTMLElement>('[data-note-count]');
    if (badge) { badge.hidden = !count; badge.textContent = String(count); }
  }
  for (const progress of document.querySelectorAll<HTMLElement>('[data-progress-paths]')) {
    const paths: unknown = JSON.parse(progress.dataset.progressPaths!);
    if (!Array.isArray(paths) || !paths.every((path): path is string => typeof path === 'string')) throw new Error('Invalid reading-progress manifest.');
    const done = paths.filter((path) => records.some((record) => record.kind === 'completion' && record.resource === path && record.completed)).length;
    required<HTMLProgressElement>(progress, 'progress').value = done;
    required(progress, '[data-progress-text]').textContent = `${done} / ${paths.length} read · ${progressLocation()}`;
  }
  if (readingRoot && readingTools) {
    const anchors = records.flatMap((record) => record.resource === readingTools.dataset.readingResource
      && (record.kind === 'highlight' || record.kind === 'note') && record.anchor ? [record.anchor] : []);
    const unresolved = paintAnchors(readingRoot, anchors);
    const warning = required<HTMLElement>(document, '#annotation-warning');
    warning.hidden = !unresolved;
    if (unresolved) showStatus(warning, `${unresolved} saved passage${unresolved === 1 ? '' : 's'} could not be placed after content changes. Original text remains in Notes.`);
  }
  renderAnnotationIndex();
  renderNotes();
}

async function openPanel(nextResource: string, title: string, anchor?: TextAnchor, noteId?: string) {
  if (saving || !canDiscard()) return;
  resource = nextResource;
  selectionGeneration++;
  resourceTitle = title;
  draft = undefined;
  dirty = false;
  editSection.hidden = true;
  required(dialog, '#notes-resource-title').textContent = resourceTitle;
  required(dialog, '.notes-section-heading h3').textContent = resource.includes('#') ? 'Notes on this section' : 'Notes on this page';
  showStatus(status, '');
  renderNotes();
  if (!dialog.open) dialog.showModal();
  if (anchor) await selectNote(undefined, anchor);
  else if (noteId) {
    const note = records.find((record): record is NoteRecord => record.kind === 'note' && record.id === noteId);
    if (note) await selectNote(note);
    else {
      const entry = [...dialog.querySelectorAll<HTMLElement>('[data-annotation-id]')].find((element) => element.dataset.annotationId === noteId);
      if (entry) {
        entry.scrollIntoView({ block: 'center' });
        entry.focus({ preventScroll: true });
      }
    }
  }
}

for (const input of document.querySelectorAll<HTMLInputElement>('[data-completion-resource]')) {
  input.addEventListener('change', () => void run(async () => {
    const completed = input.checked;
    const path = input.dataset.completionResource!;
    const previous = records.find((record) => record.kind === 'completion' && record.resource === path);
    input.disabled = true;
    try {
      await trackWrite(store.save({
        id: `completion:${path}`, kind: 'completion', resource: path, completed,
        revision: previous?.revision ?? 0, updatedAt: new Date().toISOString(),
      }, previous?.revision ?? null));
      await refresh();
      showStatus(feedback, `Reading progress ${savedLocation().toLowerCase()}.`);
    } catch (error) {
      input.checked = previous?.kind === 'completion' && previous.completed;
      input.disabled = false;
      throw error;
    }
  }, feedback));
}
for (const button of document.querySelectorAll<HTMLButtonElement>('[data-note-resource]')) {
  button.addEventListener('click', () => void run(() => openPanel(button.dataset.noteResource!, button.dataset.noteTitle!)));
}
required(dialog, '#note-new').addEventListener('click', () => void run(() => selectNote()));
required(dialog, '#note-find-passage').addEventListener('click', () => void run(async () => {
  if (draft?.anchor) jumpToPassage(draft.anchor);
}));
required(dialog, '#note-detach-passage').addEventListener('click', () => void run(async () => {
  if (draft?.revision) await removeAnnotation(draft);
  else if (draft) {
    delete draft.anchor;
    required<HTMLElement>(dialog, '#note-anchor').hidden = true;
    required<HTMLElement>(dialog, '#note-anchor-actions').hidden = true;
    setDirty(true);
  }
}));
titleInput.addEventListener('input', () => setDirty(true));
saveButton.addEventListener('click', () => void run(async () => {
  if (!draft || !editor || saving) return;
  const title = titleInput.value.trim();
  if (!title) { titleInput.focus(); throw new Error('Give the note a title before saving.'); }
  saving = true;
  saveButton.disabled = true;
  const markdown = editor.getMarkdown();
  try {
    draft = await trackWrite(store.save({ ...draft, title, markdown }, draft.revision || null));
    const unchanged = titleInput.value.trim() === title && editor.getMarkdown() === markdown;
    setDirty(!unchanged);
    saveState.textContent = unchanged ? savedLocation() : 'Newer edits are not saved yet';
    deleteButton.hidden = false;
    await refresh();
  } finally { saving = false; saveButton.disabled = false; }
}));
deleteButton.addEventListener('click', () => void run(async () => {
  if (!draft?.revision || saving || !window.confirm('Delete this saved note?')) return;
  await trackWrite(store.remove(draft.id, draft.revision));
  draft = undefined;
  setDirty(false);
  editSection.hidden = true;
  await refresh();
  showStatus(status, 'Note deleted.');
}));
function closePanel() {
  if (saving || !canDiscard()) return;
  setDirty(false);
  selectionGeneration++;
  dialog.close();
}
required(dialog, '#notes-close').addEventListener('click', closePanel);
dialog.addEventListener('cancel', (event) => { event.preventDefault(); closePanel(); });
dialog.addEventListener('keydown', (event) => {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') { event.preventDefault(); saveButton.click(); }
});
window.addEventListener('beforeunload', (event) => { if (dirty || saving) event.preventDefault(); });
document.addEventListener('notebook-before-account-change', (event) => { if (dirty || saving) event.preventDefault(); });
document.addEventListener('selectionchange', () => {
  selectionActions.hidden = true;
  if (!readingRoot || dialog.open) return;
  const selection = window.getSelection();
  if (!selection) return;
  try { selectedAnchor = captureAnchor(readingRoot, selection); }
  catch (error) { showError(feedback, error); selectedAnchor = undefined; }
  if (!selectedAnchor) return;
  const rect = selection.getRangeAt(0).getBoundingClientRect();
  selectionActions.style.top = `${Math.min(innerHeight - 54, Math.max(8, rect.top - 48))}px`;
  selectionActions.style.left = `${Math.max(8, Math.min(innerWidth - 238, rect.left))}px`;
  selectionActions.hidden = false;
});
for (const button of selectionActions.querySelectorAll<HTMLButtonElement>('button')) {
  button.addEventListener('pointerdown', (event) => event.preventDefault());
  button.addEventListener('click', () => void run(async () => {
    if (!selectedAnchor || !readingTools) return;
    const anchor = selectedAnchor;
    const path = readingTools.dataset.readingResource!;
    selectionActions.hidden = true;
    window.getSelection()?.removeAllRanges();
    if (button.dataset.selectionAction === 'note') {
      await openPanel(path, readingTools.dataset.readingTitle!, anchor);
    } else {
      const existing = records.find((record) => {
        if (record.kind !== 'highlight' || record.resource !== path || !readingRoot) return false;
        const resolved = resolveAnchor(readingRoot, record.anchor);
        return resolved?.start === anchor.start && resolved.end === anchor.end;
      });
      const id = newRecordId('highlight');
      const saved = await trackWrite(store.save({
        id, kind: 'highlight', resource: path,
        revision: 0, updatedAt: new Date().toISOString(), anchor: existing?.kind === 'highlight' ? existing.anchor : anchor,
      }, null));
      await refresh();
      showStatus(feedback, saved.id === id ? 'Highlight saved. Click the marked passage to open or remove it.' : 'This passage is already highlighted.');
    }
  }, feedback));
}
readingRoot?.addEventListener('click', (event) => {
  if (dialog.open || window.getSelection()?.toString() || !(event.target instanceof Element)
    || event.target.closest('a, button, input, summary, pre, [contenteditable]')) return;
  const hit = pageAnnotations().find((record) => record.anchor && [...(resolveAnchor(readingRoot, record.anchor)?.range.getClientRects() ?? [])]
    .some((rect) => event.clientX >= rect.left && event.clientX <= rect.right && event.clientY >= rect.top && event.clientY <= rect.bottom));
  if (hit && readingTools) void run(() => openPanel(hit.resource, readingTools.dataset.readingTitle!, undefined, hit.id), feedback);
});
store.subscribe(() => void run(refresh, dialog.open ? status : feedback));
void run(async () => {
  await refresh();
  const params = new URLSearchParams(location.search);
  const annotationId = params.get('note') ?? params.get('annotation');
  const annotation = records.find((record): record is Annotation =>
    (record.kind === 'note' || record.kind === 'highlight') && record.id === annotationId);
  if (annotation) await openPanel(annotation.resource, document.title.replace(' — engg-md', ''), undefined, annotation.id);
  else if (annotationId) throw new Error(`This saved annotation is not available in ${storageDescription()}. It may have been removed or saved in a different notebook.`);
}, feedback);
