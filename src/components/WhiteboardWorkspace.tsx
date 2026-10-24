import { useCallback, useEffect, useRef, useState } from 'react';
import { exportToSvg, getNonDeletedElements, loadFromBlob } from '@excalidraw/excalidraw';
import WhiteboardCanvas from './WhiteboardCanvas';
import { boardByteLimit, boardExchange, emptyBoardPage, isBoardPages, parseBoardExchange, type BoardPage } from '../lib/board-model';
import { getPersonalStore, newRecordId, personalRecordUrl, type BoardRecord } from '../lib/personal-store';
import { savedLocation } from '../lib/account';
import { downloadFile, required } from '../lib/personal-ui';
import { protectPendingWrites } from '../lib/pending-writes';
import { requestJourney } from '../lib/board-starter';
import '@excalidraw/excalidraw/index.css';
import '../styles/whiteboard.css';

function newBoard(title = '', pages = [emptyBoardPage()]): BoardRecord {
  return { id: newRecordId('board'), kind: 'board', resource: '/whiteboard/', revision: 0, updatedAt: new Date().toISOString(), title, pages };
}

export default function WhiteboardWorkspace() {
  const [store] = useState(getPersonalStore);
  const [boards, setBoards] = useState<BoardRecord[]>([]);
  const [ready, setReady] = useState(false);
  const [draft, setDraft] = useState<BoardRecord>();
  const [pageIndex, setPageIndex] = useState(0);
  const [canvasVersion, setCanvasVersion] = useState(0);
  const [sourceOpen, setSourceOpen] = useState(false);
  const [source, setSource] = useState('');
  const [sourceDirty, setSourceDirty] = useState(false);
  const [dirty, setDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [query, setQuery] = useState('');
  const [feedback, setFeedback] = useState({ message: '', error: false });
  const state = useRef({ dirty, saving, sourceDirty });
  state.current = { dirty, saving, sourceDirty };
  const changes = useRef(0);
  const busy = useRef(false);
  const track = useRef<ReturnType<typeof protectPendingWrites>>();
  const selection = useRef<string>();
  const generation = useRef(0);
  const activePage = draft?.pages[pageIndex];
  const fail = useCallback((error: unknown) => {
    console.error(error);
    setFeedback({ message: error instanceof Error ? error.message : 'The operation failed. Your saved boards were not replaced.', error: true });
  }, []);
  const run = (action: () => Promise<void>) => { void action().catch(fail); };
  const changed = () => { changes.current++; setDirty(true); setFeedback({ message: '', error: false }); };
  const canReplace = () => !busy.current && (!(state.current.dirty || state.current.sourceDirty) || confirm('Discard the unsaved board edits?'));
  const select = useCallback((record: BoardRecord) => {
    selection.current = record.id;
    setDraft(structuredClone(record));
    setPageIndex(0);
    setCanvasVersion((value) => value + 1);
    setDirty(false);
    setSourceDirty(false);
    setSourceOpen(false);
    setFeedback({ message: '', error: false });
    history.replaceState(null, '', personalRecordUrl(record));
  }, []);
  const refresh = useCallback(async () => {
    const token = ++generation.current;
    const records = await store.list();
    if (token === generation.current) setBoards(records.filter((record): record is BoardRecord => record.kind === 'board').sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)));
    return records;
  }, [store]);
  useEffect(() => {
    track.current = protectPendingWrites(required(document, '#board-write-feedback'));
    let active = true;
    void refresh().then((records) => {
      if (!active || !records) return;
      setReady(true);
      const id = decodeURIComponent(location.hash.slice(1));
      const record = records.find((record): record is BoardRecord => record.kind === 'board' && record.id === id);
      if (record) select(record);
      else if (id) setFeedback({ message: 'This board is not in the active notebook. Check the account or import a backup.', error: true });
    }).catch(fail);
    const unsubscribe = store.subscribe(() => { void refresh().catch(fail); });
    const unload = (event: BeforeUnloadEvent) => { if (state.current.dirty || state.current.saving || state.current.sourceDirty) event.preventDefault(); };
    const accountChange = (event: Event) => { if (state.current.dirty || state.current.saving || state.current.sourceDirty) event.preventDefault(); };
    window.addEventListener('beforeunload', unload);
    document.addEventListener('notebook-before-account-change', accountChange);
    return () => {
      active = false; unsubscribe();
      window.removeEventListener('beforeunload', unload);
      document.removeEventListener('notebook-before-account-change', accountChange);
    };
  }, [store, refresh, select, fail]);
  useEffect(() => {
    const hash = () => run(async () => {
      const id = decodeURIComponent(location.hash.slice(1));
      if (id === selection.current) return;
      const record = boards.find((board) => board.id === id);
      if (record && canReplace()) select(record);
      else if (selection.current) history.replaceState(null, '', `/whiteboard/#${encodeURIComponent(selection.current)}`);
    });
    window.addEventListener('hashchange', hash);
    return () => window.removeEventListener('hashchange', hash);
  });
  const updatePage = (update: Partial<BoardPage>, markDirty = true) => {
    setDraft((current) => current ? { ...current, pages: current.pages.map((page, index) => index === pageIndex ? { ...page, ...update } : page) } : current);
    if (markDirty) changed();
  };
  const save = async () => {
    if (!draft || busy.current) return;
    if (sourceDirty) throw new Error('Apply the edited JSON before saving, or close JSON to discard only those source edits.');
    if (!draft.title.trim()) throw new Error('Give the board a title before saving.');
    if (!isBoardPages(draft.pages)) throw new Error('This board exceeds the supported format or 2 MB limit. Split large diagrams into separate boards; use PNG/JPEG/WebP/GIF images only.');
    busy.current = true; setSaving(true);
    const version = changes.current;
    try {
      if (!track.current) throw new Error('The workspace is not ready yet.');
      const saved = await track.current(store.save({ ...draft, title: draft.title.trim() }, draft.revision || null));
      setDraft((current) => current?.id === saved.id ? { ...current, revision: saved.revision, updatedAt: saved.updatedAt } : current);
      setDirty(version !== changes.current);
      setFeedback({ message: version === changes.current ? savedLocation() : 'Newer edits are not saved yet.', error: false });
      await refresh();
    } finally { busy.current = false; setSaving(false); }
  };
  const saveAction = useRef(save);
  saveAction.current = save;
  useEffect(() => {
    const key = (event: KeyboardEvent) => {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 's') {
        event.preventDefault(); void saveAction.current().catch(fail);
      }
    };
    window.addEventListener('keydown', key);
    return () => window.removeEventListener('keydown', key);
  }, [fail]);
  const changePage = (index: number) => {
    if (sourceDirty) { fail(new Error('Apply or close the edited JSON before switching steps.')); return; }
    setPageIndex(index); setSourceOpen(false); setCanvasVersion((value) => value + 1);
  };
  const exportJson = () => {
    if (!draft) return;
    if (sourceDirty) throw new Error('Apply or close the edited JSON before exporting.');
    downloadFile(`${draft.title || 'board'}.engg-board.json`, JSON.stringify(boardExchange(draft.title, draft.pages), null, 2), 'application/json');
  };
  return <div className="board-workspace">
    <aside className="board-library" aria-label="Your whiteboards">
      <div className="notes-section-heading"><h2>Your boards</h2><button className="personal-button" disabled={!ready || saving} onClick={() => { if (canReplace()) select(newBoard()); }}>+ New board</button></div>
      <label className="visually-hidden" htmlFor="board-search">Find boards</label>
      <input id="board-search" className="personal-input" type="search" placeholder="Find a thought or architecture…" value={query} onChange={(event) => setQuery(event.target.value)} />
      <div className="personal-entry-list board-list">
        {!ready && <p>Loading your boards…</p>}
        {ready && !boards.length && <p>Your diagrams live here. Start from a blank canvas or a guided sequence.</p>}
        {boards.filter((board) => `${board.title} ${board.pages.map((page) => `${page.title} ${page.explanation}`).join(' ')}`.toLowerCase().includes(query.toLowerCase())).map((board) =>
          <button key={board.id} className="personal-entry" aria-current={draft?.id === board.id} onClick={() => { if (canReplace()) select(board); }}>{board.title || 'Untitled board'}<small>{board.pages.length} steps</small></button>)}
      </div>
      <div className="board-starter"><p className="eyebrow">THINK IN SEQUENCES</p><h3>One request. Three boundaries.</h3><p>Trace the request, a lost reply, and a safe retry. Change any part.</p><button className="personal-button" disabled={!ready || saving} onClick={() => { if (canReplace()) select(newBoard('Request, commit, retry', requestJourney())); }}>Use request journey</button><a href="/system/learn/follow-one-request/">Read the connected lesson →</a></div>
      <label className={`personal-button file-button${!ready || saving ? ' board-disabled' : ''}`}>Import board JSON<input aria-label="Import board JSON" disabled={!ready || saving} type="file" accept=".json,.excalidraw,application/json" onChange={(event) => {
        const file = event.target.files?.[0]; event.target.value = '';
        if (!file || !canReplace()) return;
        run(async () => {
          if (file.size > boardByteLimit * 2) throw new Error('Import a JSON file under 4 MB; its stored page data must fit within 2 MB. Split a larger sequence into separate boards.');
          const imported = parseBoardExchange(JSON.parse(await file.text()));
          select(newBoard(imported.title, imported.pages)); changed();
        });
      }} /></label>
      <p className="board-small">Native Excalidraw scenes. Editable JSON for humans and agents. No public sharing or live collaboration.</p>
      <a className="board-small" href="/whiteboard/format/">Board format & agent workflow →</a>
      <a className="board-small" href="/self/">Open your writing desk →</a>
    </aside>
    <section className="board-desk" aria-label="Architecture drawing desk">
      {!draft && <div className="board-empty"><span className="eyebrow">DRAW → EXPLAIN → REFINE</span><div className="board-empty-diagram" aria-hidden="true"><span>Client</span><i>→</i><span>Service</span><i>→</i><span>State</span></div><h2>Give the idea a shape.</h2><p>Sketch an HLD. Walk through a failure. Build a sequence where every diagram explains the next.</p><button className="button button-primary" disabled={!ready} onClick={() => select(newBoard())}>Open a blank canvas</button></div>}
      {draft && activePage && <>
        <div className="board-title-row"><label className="visually-hidden" htmlFor="board-title">Board title</label><input className="personal-input board-title" id="board-title" placeholder="An architecture worth understanding" maxLength={240} value={draft.title} onChange={(event) => { setDraft({ ...draft, title: event.target.value }); changed(); }} />
          <button className="button button-primary" disabled={saving} onClick={() => run(save)}>{saving ? 'Saving…' : 'Save board'}</button></div>
        <div className="board-actions">
          <span className="board-save-state">{dirty || sourceDirty ? 'Unsaved changes' : draft.revision ? 'Saved board' : 'New board'}</span>
          <button className="personal-button" disabled={saving} onClick={() => run(async () => {
            if (sourceOpen) { if (sourceDirty && !confirm('Discard the unapplied JSON edits?')) return; setSourceOpen(false); setSourceDirty(false); }
            else { setSource(JSON.stringify(boardExchange(draft.title, draft.pages), null, 2)); setSourceOpen(true); }
          })}>{sourceOpen ? 'Close JSON' : 'Edit JSON'}</button>
          <button className="personal-button" onClick={() => run(async () => exportJson())}>Export board</button>
          <button className="personal-button" onClick={() => run(async () => {
            if (sourceDirty) throw new Error('Apply or close the edited JSON before exporting.');
            downloadFile(`${activePage.title || 'step'}.excalidraw`, activePage.scene, 'application/json');
          })}>Export step</button>
          <button className="personal-button" onClick={() => run(async () => {
            if (sourceDirty) throw new Error('Apply or close the edited JSON before exporting.');
            const scene = await loadFromBlob(new Blob([activePage.scene], { type: 'application/json' }), null, null);
            const svg = await exportToSvg({ elements: getNonDeletedElements(scene.elements), appState: scene.appState, files: scene.files });
            downloadFile(`${activePage.title || 'diagram'}.svg`, svg.outerHTML, 'image/svg+xml');
          })}>Export SVG</button>
          {draft.revision > 0 && <button className="personal-button" disabled={saving} onClick={() => run(async () => {
            if (!canReplace() || !confirm('Delete this saved board and all its steps?')) return;
            busy.current = true; setSaving(true);
            try {
              if (!track.current) throw new Error('The workspace is not ready yet.');
              await track.current(store.remove(draft.id, draft.revision));
              setDraft(undefined); selection.current = undefined; setDirty(false); setSourceDirty(false); setSourceOpen(false);
              history.replaceState(null, '', '/whiteboard/'); await refresh();
              setFeedback({ message: 'Board deleted.', error: false });
            } finally { busy.current = false; setSaving(false); }
          })}>Delete board</button>}
        </div>
        <nav className="board-steps" aria-label="Diagram sequence">
          {draft.pages.map((page, index) => <button className="board-step" key={page.id} aria-current={index === pageIndex ? 'step' : undefined} onClick={() => changePage(index)}><span>{String(index + 1).padStart(2, '0')}</span>{page.title || 'Untitled step'}</button>)}
          <button className="personal-button" disabled={draft.pages.length >= 12 || sourceDirty} onClick={() => {
            setDraft({ ...draft, pages: [...draft.pages, emptyBoardPage()] }); changePage(draft.pages.length); changed();
          }}>+ Add step</button>
        </nav>
        <div className="board-step-heading">
          <label className="visually-hidden" htmlFor="board-step-title">Step title</label><input id="board-step-title" className="personal-input" maxLength={160} value={activePage.title} onChange={(event) => updatePage({ title: event.target.value })} />
          <button className="personal-button" disabled={pageIndex === 0 || sourceDirty} onClick={() => {
            const pages = [...draft.pages]; [pages[pageIndex - 1], pages[pageIndex]] = [pages[pageIndex]!, pages[pageIndex - 1]!];
            setDraft({ ...draft, pages }); setPageIndex(pageIndex - 1); changed();
          }}>Move earlier</button>
          <button className="personal-button" disabled={sourceDirty} onClick={() => {
            if (draft.pages.length >= 12) { fail(new Error('A board supports up to 12 steps. Export or start a separate board for the next sequence.')); return; }
            const duplicate = { ...activePage, id: crypto.randomUUID(), title: `${activePage.title.slice(0, 145)} (copy)` };
            const pages = [...draft.pages]; pages.splice(pageIndex + 1, 0, duplicate);
            setDraft({ ...draft, pages }); changePage(pageIndex + 1); changed();
          }}>Duplicate step</button>
          <button className="personal-button" disabled={draft.pages.length === 1 || sourceDirty} onClick={() => {
            if (!confirm('Remove this step from the draft? Save the board to keep the change.')) return;
            setDraft({ ...draft, pages: draft.pages.filter((page) => page.id !== activePage.id) });
            changePage(Math.max(0, pageIndex - 1)); changed();
          }}>Remove step</button>
        </div>
        {sourceOpen ? <div className="board-source">
          <label htmlFor="board-json">Editable board JSON</label>
          <p>Each step contains a standard Excalidraw scene. An agent can generate or revise this file; review it here before saving to your notebook.</p>
          <textarea id="board-json" spellCheck={false} value={source} onChange={(event) => { setSource(event.target.value); setSourceDirty(true); }} />
          <button className="personal-button" onClick={() => run(async () => {
            const imported = parseBoardExchange(JSON.parse(source));
            setDraft({ ...draft, title: imported.title, pages: imported.pages });
            setPageIndex(0); setCanvasVersion((value) => value + 1); setSourceOpen(false); setSourceDirty(false); changed();
          })}>Apply JSON to draft</button>
        </div> : <div className="board-canvas" role="region" aria-label="Excalidraw canvas">
          <WhiteboardCanvas key={`${draft.id}:${activePage.id}:${canvasVersion}`} scene={activePage.scene} onScene={(scene, markDirty) => updatePage({ scene }, markDirty)} onError={fail} />
        </div>}
        <div className="board-explanation"><label className="field-label" htmlFor="board-explanation">Explain this step</label><textarea id="board-explanation" className="personal-input" maxLength={10_000} placeholder="What changes here? Which invariant, boundary, or tradeoff should the reader notice?" value={activePage.explanation} onChange={(event) => updatePage({ explanation: event.target.value })} /></div>
        <div className="board-sequence-footer"><button className="personal-button" disabled={!pageIndex} onClick={() => changePage(pageIndex - 1)}>← Previous step</button><span>{pageIndex + 1} / {draft.pages.length}</span><button className="personal-button" disabled={pageIndex === draft.pages.length - 1} onClick={() => changePage(pageIndex + 1)}>Next step →</button></div>
      </>}
      <p className="personal-status" role={feedback.error ? 'alert' : 'status'} data-state={feedback.error ? 'error' : 'ok'}>{feedback.message}</p>
      <p id="board-write-feedback" className="personal-status" role="status"></p>
    </section>
  </div>;
}
