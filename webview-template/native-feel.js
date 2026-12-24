(() => {
  const doc = document;
  const head = doc.head || doc.documentElement;
  if (!head || doc.documentElement.namespaceURI !== 'http://www.w3.org/1999/xhtml') return;
  if (![...doc.querySelectorAll('meta[name]')].some(m => m.name.toLowerCase() === 'viewport')) {
    const meta = doc.createElement('meta');
    meta.name = 'viewport';
    meta.content = 'width=device-width, initial-scale=1';
    head.appendChild(meta);
  }
  if (doc.documentElement.hasAttribute('data-apkforge-native-feel')) return;
  doc.documentElement.setAttribute('data-apkforge-native-feel', '');
  const field = 'input, textarea, select, [contenteditable]:not([contenteditable="false"])';
  const css = `
    html, body, body * {
      -webkit-tap-highlight-color: transparent !important;
      touch-action: manipulation;
      -webkit-user-select: none;
      user-select: none;
    }
    :is(${field}), :is(${field}) * {
      -webkit-user-select: text;
      user-select: text;
    }
  `;
  try {
    const sheet = new CSSStyleSheet();
    sheet.replaceSync(css);
    doc.adoptedStyleSheets = [...doc.adoptedStyleSheets, sheet];
  } catch (_) {
    const style = doc.createElement('style');
    style.textContent = css;
    head.appendChild(style);
  }
  doc.addEventListener('contextmenu', event => {
    if (!(event.target instanceof Element) || !event.target.closest(field)) event.preventDefault();
  }, true);
})();
