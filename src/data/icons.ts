export const iconPaths = {
  arrow: 'M4 12h16m-6-6 6 6-6 6',
  chevron: 'm9 5 7 7-7 7',
  book: 'M12 6c-3-2-6-2-9-1v15c3-1 6-1 9 1m0-15c3-2 6-2 9-1v15c-3-1-6-1-9 1V6Z',
  layers: 'm12 3 9 5-9 5-9-5 9-5Zm-9 9 9 5 9-5M3 16l9 5 9-5',
  plus: 'M12 5v14M5 12h14',
  cpu: 'M8 8h8v8H8zM5 5h14v14H5zM8 2v3m8-3v3M8 19v3m8-3v3M2 8h3m-3 8h3M19 8h3m-3 8h3',
  network: 'M9 3h6v5H9zM2 16h6v5H2zm14 0h6v5h-6zM12 8v4M5 16v-4h14v4',
  deploy: 'M12 15V3m-4 4 4-4 4 4M5 13v7h14v-7M9 17h6',
  code: 'm8 6-6 6 6 6m8-12 6 6-6 6m-3-15-2 18',
  database: 'M3 6c0-4 18-4 18 0s-18 4-18 0Zm0 0v6c0 4 18 4 18 0V6M3 12v6c0 4 18 4 18 0v-6',
  cache: 'M4 4h16v16H4zM8 8h8M8 12h8M8 16h4',
  chart: 'M3 3v18h18M7 16v-5m5 5V7m5 9V4',
  stream: 'M3 6h12m-3-3 3 3-3 3M9 18h12m-3-3 3 3-3 3M3 12h18M3 18h2M19 6h2',
  search: 'M16 10a6 6 0 1 1-12 0 6 6 0 0 1 12 0Zm-2 4 7 7',
  globe: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM3 12h18M12 3c-5 5-5 13 0 18 5-5 5-13 0-18Z',
  activity: 'M2 12h5l3-8 4 16 3-8h5',
  play: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Zm-12-4 6 4-6 4V8Z',
  lock: 'M5 10h14v11H5zM8 10V6a4 4 0 0 1 8 0v4m-4 5v2',
  route: 'M7 5a2 2 0 1 1-4 0 2 2 0 0 1 4 0Zm14 14a2 2 0 1 1-4 0 2 2 0 0 1 4 0ZM7 5h9a4 4 0 0 1 0 8H8a3 3 0 0 0 0 6h9',
  workflow: 'M3 3h6v6H3zm12 12h6v6h-6zM15 3h6v6h-6zM9 6h6M6 9v9h9',
  check: 'm7 12 3 3 7-7M21 12a9 9 0 1 1-4-7.5',
  terminal: 'm5 7 5 5-5 5m8 0h6',
} as const;

export type IconName = keyof typeof iconPaths;

const sectionIcons: Record<string, IconName> = {
  foundations: 'route', measurement: 'chart', interfaces: 'code',
  'relational-data': 'database', caching: 'cache', scaling: 'layers',
  'async-work': 'stream', coordination: 'network', 'storage-engines': 'database',
  streams: 'stream', search: 'search', realtime: 'activity', geo: 'globe',
  media: 'play', operations: 'activity', 'complete-systems': 'workflow',
  'engg-reading': 'book', os: 'cpu', networking: 'network', deployments: 'deploy', 'java-lld': 'code',
  orientation: 'route', 'java-semantics': 'code', collections: 'layers',
  'domain-modeling': 'workflow', 'design-principles-and-patterns': 'layers',
  'api-contracts-and-tests': 'check', 'time-money-and-units': 'chart',
  'memory-model-and-locks': 'lock', 'concurrent-execution': 'cpu', verification: 'check',
  'persistence-boundaries': 'database', 'case-studios-a': 'workflow', 'case-studios-b': 'workflow',
  'interview-readiness': 'terminal',
  terms: 'code', 'foundational-papers': 'book', 'engineering-cases': 'workflow',
  'technical-domains': 'layers', processes: 'cpu', memory: 'cpu',
  concurrency: 'lock', 'io-and-production': 'database', 'packet-path': 'route',
  transports: 'network', 'application-protocols': 'code', 'production-networking': 'activity',
  'testing-and-delivery': 'check', 'releases-and-experiments': 'deploy',
  'network-terms': 'network', 'data-and-service-terms': 'database', 'os-terms': 'cpu',
};

export const sectionIcon = (slug: string): IconName => sectionIcons[slug] ?? 'layers';
