import { cpSync, mkdirSync } from 'node:fs';

const target = new URL('../public/vendor/excalidraw/fonts/', import.meta.url);
mkdirSync(target, { recursive: true });
cpSync(new URL('../node_modules/@excalidraw/excalidraw/dist/prod/fonts/', import.meta.url), target, { recursive: true });
