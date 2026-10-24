import { defineConfig } from 'astro/config';
import termFootnotes from './scripts/rehype-term-footnotes.mjs';
import bookReferences from './scripts/rehype-book-references.mjs';
import node from '@astrojs/node';
import vercel from '@astrojs/vercel';
import react from '@astrojs/react';

export default defineConfig({
  output: 'static',
  adapter: process.env.VERCEL ? vercel() : node({ mode: 'standalone' }),
  integrations: [react()],
  trailingSlash: 'ignore',
  devToolbar: { enabled: false },
  markdown: { rehypePlugins: [termFootnotes, bookReferences] },
  vite: {
    optimizeDeps: {
      include: [
        '@tiptap/core', '@tiptap/starter-kit', '@tiptap/extension-image',
        '@tiptap/extension-table', '@tiptap/markdown', 'force-graph',
        'mdast-util-from-markdown',
        'better-auth/client',
      ],
    },
  },
});
