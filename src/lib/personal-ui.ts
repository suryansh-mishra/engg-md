export function required<T extends Element>(root: ParentNode, selector: string): T {
  const element = root.querySelector<T>(selector);
  if (!element) throw new Error(`Missing personal-notebook control: ${selector}`);
  return element;
}

export function showError(element: HTMLElement, error: unknown) {
  console.error(error);
  element.textContent = error instanceof Error ? error.message : 'The operation failed. Your last saved data has not been replaced.';
  element.dataset.state = 'error';
  element.setAttribute('role', 'alert');
}

export function showStatus(element: HTMLElement, message: string) {
  element.textContent = message;
  element.dataset.state = 'ok';
  element.setAttribute('role', 'status');
}

export function downloadFile(filename: string, content: string, type: string) {
  const url = URL.createObjectURL(new Blob([content], { type }));
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
