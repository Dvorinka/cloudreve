export interface TypeToFilterKeyEvent {
  key: string;
  ctrlKey: boolean;
  metaKey: boolean;
  altKey: boolean;
  isComposing?: boolean;
  defaultPrevented?: boolean;
}

export const ACTIVE_OVERLAY_SELECTOR = ".MuiModal-root:not(.MuiModal-hidden), .PhotoView-Portal, .yarl__root";

const EDITABLE_SELECTOR =
  "input, textarea, select, [contenteditable='true'], [contenteditable=''], [role='textbox'], [role='searchbox'], [role='combobox'], .monaco-editor, .cm-editor";

/// Normalizes combining diacritical marks so plain ASCII typing (e.g. `s`)
/// matches accented names (e.g. `Šablona.pdf`).
export const stripDiacritics = (value: string): string => value.normalize("NFD").replace(/[\u0300-\u036f]/g, "");

/// Narrows `files` to names containing `filter` (case-insensitive, and
/// diacritic-insensitive when `filter` itself contains no diacritics).
/// Returns the raw list when no filter is set.
export const filterFilesByName = <T extends { name: string }>(
  files: T[] | undefined,
  filter: string | undefined,
): T[] | undefined => {
  if (!filter || !files) {
    return files;
  }
  const query = filter.toLowerCase();
  const hasDiacritics = stripDiacritics(query) !== query;
  if (hasDiacritics) {
    return files.filter((f) => f.name.toLowerCase().includes(query));
  }
  return files.filter((f) => {
    const lowerName = f.name.toLowerCase();
    return lowerName.includes(query) || stripDiacritics(lowerName).includes(query);
  });
};

/// Returns true when the keyboard event originated inside an input, editor,
/// or other editable surface where keystrokes belong to text entry.
export const isEditableTarget = (target: EventTarget | null): boolean => {
  if (!target || typeof target !== "object") {
    return false;
  }
  const el = target as {
    isContentEditable?: boolean;
    closest?: (selector: string) => Element | null;
  };
  if (el.isContentEditable) {
    return true;
  }
  return typeof el.closest === "function" && el.closest(EDITABLE_SELECTOR) !== null;
};

/// Classifies whether a `keydown` event should start type-to-filter.
/// Allows printable characters and `"Dead"` keys (for accented dead-key
/// composition) as well as AltGr (`ctrlKey && altKey`), while ignoring
/// shortcut chords, Space, `/`, IME composition, and already-handled events.
export const isTypeToFilterKey = (e: TypeToFilterKeyEvent): "char" | "dead" | false => {
  if (e.defaultPrevented) {
    return false;
  }
  const hasShortcutModifier = e.metaKey || (e.ctrlKey && !e.altKey) || (e.altKey && !e.ctrlKey);
  if (hasShortcutModifier) {
    return false;
  }
  if (e.key === "Dead") {
    return "dead";
  }
  if (e.isComposing) {
    return false;
  }
  if (e.key.length !== 1 || e.key === " " || e.key === "/") {
    return false;
  }
  return "char";
};

/// Determines whether this `ListFilter` instance owns keyboard capture given
/// the currently mounted topmost overlays (MUI modals/menus/popovers or image viewer).
export const isInputInActiveOverlayScope = (
  inputEl: Element | null,
  isMainFm: boolean,
  overlays: ArrayLike<Pick<Element, "contains">>,
): boolean => {
  if (!inputEl) {
    return false;
  }
  if (overlays.length === 0) {
    return isMainFm;
  }
  const topmost = overlays[overlays.length - 1];
  return topmost.contains(inputEl);
};

/// Returns true when global FileManager shortcuts (Ctrl/Cmd+A, Delete, Esc)
/// should target the main explorer rather than an editable control or overlay.
export const isFileManagerShortcutActive = (
  target: EventTarget | null,
  overlays: ArrayLike<Pick<Element, "contains">>,
): boolean => {
  if (isEditableTarget(target)) {
    return false;
  }
  return overlays.length === 0;
};
