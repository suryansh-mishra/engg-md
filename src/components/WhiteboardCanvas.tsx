import { useMemo, useRef, useState } from 'react';
import { Excalidraw, loadFromBlob, serializeAsJSON } from '@excalidraw/excalidraw';
import type { ExcalidrawImperativeAPI } from '@excalidraw/excalidraw/types';

export default function WhiteboardCanvas({ scene, onScene, onError }: {
  scene: string; onScene: (scene: string, changed: boolean) => void; onError: (error: unknown) => void;
}) {
  const [initialScene] = useState(scene);
  const previous = useRef<string>();
  const api = useRef<ExcalidrawImperativeAPI>();
  const fitted = useRef(false);
  const initialData = useMemo(() => loadFromBlob(new Blob([initialScene], { type: 'application/json' }), null, null)
    .then((restored) => ({ ...restored, scrollToContent: true }))
    .catch((error: unknown) => { onError(error); throw error; }), [initialScene]);
  return <Excalidraw
    initialData={initialData}
    excalidrawAPI={(value) => { api.current = value; }}
    aiEnabled={false}
    validateEmbeddable={false}
    handleKeyboardGlobally={false}
    UIOptions={{ canvasActions: { loadScene: false, saveToActiveFile: false, export: false, saveAsImage: false, toggleTheme: false } }}
    onLinkOpen={(element, event) => {
      if (!element.link) return;
      const url = new URL(element.link, location.origin);
      if (!['http:', 'https:'].includes(url.protocol)) event.preventDefault();
    }}
    onChange={(elements, appState, files) => {
      if (appState.isLoading) return;
      if (!fitted.current && api.current) {
        fitted.current = true;
        if (elements.length) api.current.scrollToContent(elements, { fitToContent: true, animate: false });
      }
      const next = serializeAsJSON(elements.filter((element) => !element.isDeleted), {
        viewBackgroundColor: appState.viewBackgroundColor, gridSize: appState.gridSize,
      }, files, 'local');
      if (previous.current === next) return;
      const changed = previous.current !== undefined;
      previous.current = next;
      onScene(next, changed);
    }}
  />;
}
