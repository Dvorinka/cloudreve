import assert from "node:assert/strict";
import test from "node:test";
import {
  filterFilesByName,
  isEditableTarget,
  isFileManagerShortcutActive,
  isInputInActiveOverlayScope,
  isTypeToFilterKey,
  stripDiacritics,
} from "../src/util/listFilter.ts";

test("stripDiacritics folds accented characters", () => {
  assert.equal(stripDiacritics("Šablona_ČR_Řešení"), "Sablona_CR_Reseni");
});

test("filterFilesByName matches case-insensitively and handles diacritics", () => {
  const files = [
    { name: "Šablona.pdf" },
    { name: "smlouva.pdf" },
    { name: "Invoice.pdf" },
  ];

  assert.equal(filterFilesByName(files, undefined), files);
  assert.equal(filterFilesByName(files, ""), files);

  assert.deepEqual(
    filterFilesByName(files, "s")?.map((f) => f.name),
    ["Šablona.pdf", "smlouva.pdf"],
  );
  assert.deepEqual(
    filterFilesByName(files, "SABL")?.map((f) => f.name),
    ["Šablona.pdf"],
  );
  assert.deepEqual(
    filterFilesByName(files, "š")?.map((f) => f.name),
    ["Šablona.pdf"],
  );
  assert.deepEqual(
    filterFilesByName(files, "inv")?.map((f) => f.name),
    ["Invoice.pdf"],
  );
});

test("isTypeToFilterKey classifies printable keys, dead keys, AltGr, and rejects shortcuts", () => {
  assert.equal(
    isTypeToFilterKey({ key: "s", ctrlKey: false, metaKey: false, altKey: false }),
    "char",
  );
  assert.equal(
    isTypeToFilterKey({ key: "7", ctrlKey: false, metaKey: false, altKey: false }),
    "char",
  );
  assert.equal(
    isTypeToFilterKey({ key: ".", ctrlKey: false, metaKey: false, altKey: false }),
    "char",
  );
  // AltGr on Windows/Linux sets both ctrlKey and altKey
  assert.equal(
    isTypeToFilterKey({ key: "@", ctrlKey: true, metaKey: false, altKey: true }),
    "char",
  );
  assert.equal(
    isTypeToFilterKey({ key: "Dead", ctrlKey: false, metaKey: false, altKey: false }),
    "dead",
  );

  // Rejected keys and modifiers
  assert.equal(
    isTypeToFilterKey({ key: " ", ctrlKey: false, metaKey: false, altKey: false }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "/", ctrlKey: false, metaKey: false, altKey: false }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "a", ctrlKey: true, metaKey: false, altKey: false }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "k", ctrlKey: false, metaKey: true, altKey: false }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "s", ctrlKey: false, metaKey: false, altKey: true }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "Escape", ctrlKey: false, metaKey: false, altKey: false }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "Enter", ctrlKey: false, metaKey: false, altKey: false }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "ArrowDown", ctrlKey: false, metaKey: false, altKey: false }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "s", ctrlKey: false, metaKey: false, altKey: false, isComposing: true }),
    false,
  );
  assert.equal(
    isTypeToFilterKey({ key: "s", ctrlKey: false, metaKey: false, altKey: false, defaultPrevented: true }),
    false,
  );
});

test("isEditableTarget distinguishes editable controls from explorer items", () => {
  assert.equal(isEditableTarget(null), false);
  assert.equal(isEditableTarget({ isContentEditable: true }), true);
  assert.equal(
    isEditableTarget({
      isContentEditable: false,
      closest: (sel) => (sel.includes("input") ? {} : null),
    }),
    true,
  );
  assert.equal(
    isEditableTarget({
      isContentEditable: false,
      closest: () => null,
    }),
    false,
  );
});

test("isInputInActiveOverlayScope respects modal/viewer overlays and selector FileManager", () => {
  const mainInput = {};
  const selectorInput = {};
  const modalOverlay = {
    contains: (node) => node === selectorInput,
  };
  const menuOverlay = {
    contains: () => false,
  };

  assert.equal(isInputInActiveOverlayScope(null, true, []), false);
  assert.equal(isInputInActiveOverlayScope(mainInput, true, []), true);
  assert.equal(isInputInActiveOverlayScope(selectorInput, false, []), false);

  // When FolderPicker modal is topmost, only selector input owns keystrokes.
  assert.equal(isInputInActiveOverlayScope(mainInput, true, [modalOverlay]), false);
  assert.equal(isInputInActiveOverlayScope(selectorInput, false, [modalOverlay]), true);

  // When a context menu or PhotoView portal sits on top of the modal, neither input captures.
  assert.equal(isInputInActiveOverlayScope(selectorInput, false, [modalOverlay, menuOverlay]), false);
  assert.equal(isInputInActiveOverlayScope(mainInput, true, [menuOverlay]), false);
});

test("isFileManagerShortcutActive guards editable targets and open overlays", () => {
  const nonEditable = {
    isContentEditable: false,
    closest: () => null,
  };
  const inputTarget = {
    isContentEditable: false,
    closest: (sel) => (sel.includes("input") ? {} : null),
  };
  const monacoTarget = {
    isContentEditable: false,
    closest: (sel) => (sel.includes(".monaco-editor") ? {} : null),
  };
  const cmTarget = {
    isContentEditable: false,
    closest: (sel) => (sel.includes(".cm-editor") ? {} : null),
  };
  const overlay = { contains: () => false };

  assert.equal(isFileManagerShortcutActive(nonEditable, []), true);
  assert.equal(isFileManagerShortcutActive(null, []), true);
  assert.equal(isFileManagerShortcutActive(inputTarget, []), false);
  assert.equal(isFileManagerShortcutActive({ isContentEditable: true }, []), false);
  assert.equal(isFileManagerShortcutActive(monacoTarget, []), false);
  assert.equal(isFileManagerShortcutActive(cmTarget, []), false);
  assert.equal(isFileManagerShortcutActive(nonEditable, [overlay]), false);
});
