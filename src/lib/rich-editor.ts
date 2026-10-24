import { Editor, type JSONContent } from '@tiptap/core';
import StarterKit from '@tiptap/starter-kit';
import Image from '@tiptap/extension-image';
import { TableKit } from '@tiptap/extension-table';
import { Markdown } from '@tiptap/markdown';
import { showError, showStatus } from './personal-ui';

export function safeLink(value: string): boolean {
  if (/^\/(?!\/)/.test(value) || /^#[^\s]*$/.test(value)) return true;
  const url = URL.parse(value);
  return !!url && ['http:', 'https:'].includes(url.protocol) && !url.username && !url.password;
}

function safeImage(value: unknown): value is string {
  if (typeof value !== 'string') return false;
  if (/^\/images\/[^\\\s]+$/.test(value)) return true;
  const url = URL.parse(value);
  return !!url && url.protocol === 'https:' && !url.username && !url.password;
}

function safeDocument(node: JSONContent): JSONContent {
  if (node.type === 'image' && !safeImage(node.attrs?.src)) {
    return { type: 'paragraph', content: [{ type: 'text', text: '[Image blocked: use an HTTPS image URL.]' }] };
  }
  return {
    ...node,
    marks: node.marks?.filter((mark) => mark.type !== 'link' || (typeof mark.attrs?.href === 'string' && safeLink(mark.attrs.href))),
    content: node.content?.map(safeDocument),
  };
}

export interface MarkdownEditor {
  getMarkdown(): string;
  setMarkdown(markdown: string): void;
  focus(): void;
  destroy(): void;
}

export function createMarkdownEditor(host: HTMLElement, onChange: () => void, label = 'Note body'): MarkdownEditor {
  const toolbar = document.createElement('div');
  toolbar.className = 'editor-toolbar';
  toolbar.setAttribute('role', 'toolbar');
  toolbar.setAttribute('aria-label', 'Text formatting');
  const modes = document.createElement('div');
  modes.className = 'editor-modes';
  const rich = document.createElement('div');
  rich.className = 'rich-editor';
  const source = document.createElement('textarea');
  source.className = 'markdown-source';
  source.setAttribute('aria-label', 'Markdown source');
  source.spellcheck = false;
  source.placeholder = 'Write Markdown here…';
  source.hidden = true;
  const message = document.createElement('p');
  message.className = 'editor-message';
  message.setAttribute('aria-live', 'polite');
  const insert = document.createElement('div');
  insert.className = 'editor-insert';
  insert.hidden = true;
  const urlInput = document.createElement('input');
  urlInput.type = 'text';
  urlInput.setAttribute('aria-label', 'URL');
  urlInput.placeholder = 'https://…';
  const altInput = document.createElement('input');
  altInput.setAttribute('aria-label', 'Image description');
  altInput.placeholder = 'Describe the image';
  const insertButton = document.createElement('button');
  insertButton.type = 'button';
  insertButton.textContent = 'Insert';
  const cancelInsert = document.createElement('button');
  cancelInsert.type = 'button';
  cancelInsert.textContent = 'Cancel';
  const insertHelp = document.createElement('p');
  insertHelp.textContent = 'Remote images load from their HTTPS host, without a referrer.';
  insert.append(urlInput, altInput, insertButton, cancelInsert, insertHelp);
  host.replaceChildren(modes, toolbar, insert, rich, source, message);
  let markdown = '';
  let richMode = true;
  let insertKind: 'image' | 'link' = 'link';
  const formatButtons: { button: HTMLButtonElement; active?: string }[] = [];
  const updateToolbar = (editor: Editor) => {
    for (const { button, active } of formatButtons) {
      button.disabled = !richMode;
      if (active) button.setAttribute('aria-pressed', String(editor.isActive(active)));
    }
  };
  const makeEditor = () => new Editor({
    element: rich,
    extensions: [
      StarterKit.configure({ link: { openOnClick: false, autolink: false, isAllowedUri: safeLink } }),
      Image.extend({
        addAttributes() {
          return {
            ...this.parent?.(),
            src: {
              default: null,
              parseHTML: (element) => {
                const src = element.getAttribute('src');
                if (!safeImage(src)) showError(message, new Error('An unsafe image URL was blocked. Use an HTTPS image URL.'));
                return safeImage(src) ? src : null;
              },
              renderHTML: (attributes) => safeImage(attributes.src) ? { src: attributes.src } : {},
            },
          };
        },
      }).configure({ allowBase64: false, HTMLAttributes: { loading: 'lazy', decoding: 'async', referrerpolicy: 'no-referrer' } }),
      TableKit,
      Markdown,
    ],
    editorProps: { attributes: { role: 'textbox', 'aria-label': label, 'aria-multiline': 'true', spellcheck: 'true' } },
    onUpdate: () => {
      markdown = editor.getMarkdown();
      source.value = markdown;
      updateToolbar(editor);
      onChange();
    },
    onSelectionUpdate: ({ editor }) => updateToolbar(editor),
  });
  let editor = makeEditor();

  const loadRich = () => {
    if (!editor.markdown) throw new Error('The Markdown parser did not initialize.');
    editor.chain().setContent(safeDocument(editor.markdown.parse(markdown)), { emitUpdate: false }).setMeta('addToHistory', false).run();
  };
  for (const mode of ['Rich text', 'Markdown']) {
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = mode;
    button.setAttribute('aria-pressed', String((mode === 'Rich text') === richMode));
    button.addEventListener('click', () => {
      try {
        if (mode === 'Rich text') loadRich();
        richMode = mode === 'Rich text';
        rich.hidden = !richMode;
        source.hidden = richMode;
        toolbar.hidden = !richMode;
        insert.hidden = true;
        for (const sibling of modes.querySelectorAll('button')) sibling.setAttribute('aria-pressed', String(sibling === button));
        updateToolbar(editor);
        if (richMode) editor.commands.focus(); else source.focus();
        showStatus(message, richMode ? 'Rich text supports standard Markdown. Keep custom syntax in Markdown mode.' : 'Markdown is saved as written.');
      } catch (error) { showError(message, error); }
    });
    modes.append(button);
  }
  const openInsert = (kind: typeof insertKind) => {
    insertKind = kind;
    insert.hidden = false;
    altInput.hidden = kind !== 'image';
    insertHelp.hidden = kind !== 'image';
    urlInput.value = '';
    altInput.value = '';
    urlInput.focus();
  };
  const actions = [
    { label: 'Bold', text: 'B', active: 'bold', run: () => editor.chain().focus().toggleBold().run() },
    { label: 'Italic', text: 'I', active: 'italic', run: () => editor.chain().focus().toggleItalic().run() },
    { label: 'Heading', text: 'H2', active: 'heading', run: () => editor.chain().focus().toggleHeading({ level: 2 }).run() },
    { label: 'Bullet list', text: 'List', active: 'bulletList', run: () => editor.chain().focus().toggleBulletList().run() },
    { label: 'Numbered list', text: '1.', active: 'orderedList', run: () => editor.chain().focus().toggleOrderedList().run() },
    { label: 'Quote', text: 'Quote', active: 'blockquote', run: () => editor.chain().focus().toggleBlockquote().run() },
    { label: 'Inline code', text: '`code`', active: 'code', run: () => editor.chain().focus().toggleCode().run() },
    { label: 'Code block', text: '</>', active: 'codeBlock', run: () => editor.chain().focus().toggleCodeBlock().run() },
    { label: 'Table', text: 'Table', run: () => editor.chain().focus().insertTable({ rows: 3, cols: 3, withHeaderRow: true }).run() },
    { label: 'Add link', text: 'Link', run: () => openInsert('link') },
    { label: 'Add image', text: 'Image', run: () => openInsert('image') },
    { label: 'Undo', text: '↶', run: () => editor.chain().focus().undo().run() },
    { label: 'Redo', text: '↷', run: () => editor.chain().focus().redo().run() },
  ];
  for (const action of actions) {
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = action.text;
    button.setAttribute('aria-label', action.label);
    button.title = action.label;
    if ('active' in action) button.setAttribute('aria-pressed', 'false');
    button.addEventListener('click', action.run);
    toolbar.append(button);
    formatButtons.push({ button, active: 'active' in action ? action.active : undefined });
  }
  insertButton.addEventListener('click', () => {
    const url = urlInput.value.trim();
    if (!(insertKind === 'image' ? safeImage(url) : safeLink(url))) {
      showError(message, new Error(insertKind === 'image' ? 'Use an HTTPS image URL or a local /images/ path.' : 'Use an HTTP(S) URL, a local path, or a heading anchor.'));
      return;
    }
    if (insertKind === 'image') editor.chain().focus().setImage({ src: url, alt: altInput.value.trim() }).run();
    else if (editor.state.selection.empty) editor.chain().focus().insertContent({
      type: 'text', text: url, marks: [{ type: 'link', attrs: { href: url } }],
    }).run();
    else editor.chain().focus().setLink({ href: url }).run();
    insert.hidden = true;
    showStatus(message, insertKind === 'image' ? 'Image inserted.' : 'Link inserted.');
  });
  cancelInsert.addEventListener('click', () => { insert.hidden = true; editor.commands.focus(); });
  source.addEventListener('input', () => { markdown = source.value; onChange(); });
  rich.addEventListener('error', (event) => {
    if (event.target instanceof HTMLImageElement) showError(message, new Error('An image could not load. Check its URL and whether the host allows embedding.'));
  }, true);
  return {
    getMarkdown: () => markdown,
    setMarkdown(value) {
      markdown = value;
      source.value = value;
      editor.destroy();
      rich.replaceChildren();
      editor = makeEditor();
      if (richMode) loadRich();
      updateToolbar(editor);
    },
    focus() { if (richMode) editor.commands.focus(); else source.focus(); },
    destroy() { editor.destroy(); host.replaceChildren(); },
  };
}
