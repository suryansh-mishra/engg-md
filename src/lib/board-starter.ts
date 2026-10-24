import { convertToExcalidrawElements, serializeAsJSON } from '@excalidraw/excalidraw';
import type { ExcalidrawElementSkeleton } from '@excalidraw/excalidraw/data/transform';
import { emptyBoardPage, type BoardPage } from './board-model';

export function requestJourney(): BoardPage[] {
  return [
    { title: '01 / Request boundary', explanation: 'The client sends an operation through a service boundary. A successful connection is not proof that the operation committed.', labels: ['Client', 'API service', 'Database'] },
    { title: '02 / Commit before reply', explanation: 'The database commits, then the service replies. A lost reply can leave the client uncertain even though the write succeeded.', labels: ['Client waiting', 'Service: reply lost', 'Database: committed'] },
    { title: '03 / Retry with identity', explanation: 'Reuse the operation’s idempotency key. The service atomically records the operation identity and outcome with the write; a retry can return the recorded result instead of applying the effect again.', labels: ['Retry + same key', 'Check operation ID', 'Stored outcome'] },
  ].map(({ title, explanation, labels }) => {
    const boxes: ExcalidrawElementSkeleton[] = labels.map((text, index) => ({
      type: 'rectangle', id: `boundary-${index}`, x: index * 300, y: 100, width: 220, height: 100,
      strokeColor: '#27352f', backgroundColor: '#f1f3ef', fillStyle: 'solid', roughness: 0,
      label: { text, fontSize: 19, fontFamily: 2 },
    }));
    const arrows: ExcalidrawElementSkeleton[] = [0, 1].map((index) => ({
      type: 'arrow', x: index * 300 + 225, y: 150, width: 70, height: 0,
      points: [[0, 0], [70, 0]], start: { id: `boundary-${index}` }, end: { id: `boundary-${index + 1}` },
      strokeColor: '#27352f', roughness: 0,
    }));
    return {
      ...emptyBoardPage(), title, explanation,
      scene: serializeAsJSON(convertToExcalidrawElements([...boxes, ...arrows], { regenerateIds: false }), { viewBackgroundColor: '#ffffff' }, {}, 'local'),
    };
  });
}
