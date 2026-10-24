export default function termFootnotes() {
  return (tree, file) => {
    if (!String(file.path).replaceAll('\\', '/').includes('/src/term-deep-dives/')) return;

    const prefix = `deep-${file.stem}-`;
    const ids = new Map();
    function walk(node, visit) {
      visit(node);
      for (const child of node.children ?? []) walk(child, visit);
    }

    // A definition and a deep dive render together, each with its own footnotes.
    walk(tree, (node) => {
      const id = node.properties?.id;
      if (typeof id === 'string' && (id === 'footnote-label' || id.startsWith('user-content-fn'))) {
        ids.set(id, `${prefix}${id}`);
        node.properties.id = ids.get(id);
      }
    });
    walk(tree, (node) => {
      const properties = node.properties;
      if (!properties) return;
      if (typeof properties.href === 'string' && properties.href.startsWith('#')) {
        const target = ids.get(properties.href.slice(1));
        if (target) properties.href = `#${target}`;
      }
      for (const attribute of ['ariaDescribedBy', 'ariaLabelledBy', 'aria-describedby', 'aria-labelledby']) {
        const value = properties[attribute];
        if (Array.isArray(value)) properties[attribute] = value.map((id) => ids.get(id) ?? id);
        else if (typeof value === 'string') properties[attribute] = value.split(' ').map((id) => ids.get(id) ?? id).join(' ');
      }
    });
  };
}
