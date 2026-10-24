import { lazy, Suspense } from 'react';

const Workspace = lazy(() => import('./WhiteboardWorkspace'));

export default function WhiteboardIsland() {
  return <Suspense fallback={<p>Loading the drawing desk…</p>}><Workspace /></Suspense>;
}
