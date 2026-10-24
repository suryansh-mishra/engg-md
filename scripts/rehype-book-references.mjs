const books = [
  {
    match: /Designing Data.Intensive Applications|\bDDIA\b/i,
    href: 'https://dataintensive.net/',
    label: 'Author & editions',
    online: 'https://learning.oreilly.com/library/view/designing-data-intensive-applications/9781098119058/',
    onlineEdition: /Riccomini|2nd ed|second edition/i,
  },
  {
    match: /Database Internals/i,
    href: 'https://www.databass.dev/',
    label: 'Author & editions',
    online: 'https://learning.oreilly.com/library/view/database-internals/9781492040330/',
  },
  {
    match: /Understanding Distributed Systems/i,
    href: 'https://understandingdistributed.systems/',
    label: 'Author & editions',
  },
  {
    match: /System Design Interview/i,
    href: 'https://www.amazon.com/dp/1736049119',
    volumeTwoHref: 'https://www.amazon.com/dp/1736049143',
    label: 'Book & preview options',
  },
];

function text(node) {
  return node.type === 'text' ? node.value : (node.children ?? []).map(text).join('');
}

function element(tagName, properties, children) {
  return { type: 'element', tagName, properties, children };
}

export default function bookReferences() {
  return (tree) => {
    function walk(node) {
      for (const child of node.children ?? []) walk(child);
      if (node.tagName !== 'li' || !String(node.properties?.id).includes('user-content-fn-')) return;
      const citation = text(node);
      const book = books.find((entry) => entry.match.test(citation));
      if (!book) return;
      const chapter = citation.match(/\bch(?:apter)?\.?\s*(\d+)\b/i)?.[1];
      const online = book.online && (!book.onlineEdition || book.onlineEdition.test(citation));
      const href = online
        ? `${book.online}${chapter ? `ch${chapter.padStart(2, '0')}.html` : ''}`
        : book.volumeTwoHref && /Volume\s*(?:2|II)\b|Vol\.?\s*2\b/i.test(citation) ? book.volumeTwoHref : book.href;
      const label = online ? chapter ? `Read chapter ${chapter} online ↗` : 'Read online ↗' : `${book.label} ↗`;
      node.children.push(element('p', { className: ['book-reference-access'] }, [
        element('span', { className: ['reference-kind'] }, [{ type: 'text', value: 'BOOK' }]),
        element('a', { href }, [{ type: 'text', value: label }]),
        element('span', {}, [{
          type: 'text',
          value: online
            ? 'Subscription may be required. Use the cited section and printed/PDF page range above to find the passage.'
            : 'Read the cited chapter, section and page range in your copy. This link is for book access, not a public full-text passage; editions may differ.',
        }]),
      ]));
    }
    walk(tree);
  };
}
