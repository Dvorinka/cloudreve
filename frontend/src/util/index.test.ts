import { beforeEach, describe, expect, it, vi } from "vitest";

const { enqueueSnackbar } = vi.hoisted(() => ({ enqueueSnackbar: vi.fn() }));

vi.mock("notistack", () => ({ enqueueSnackbar }));

// Cut the snackbar.tsx / api chains (redux, session, localStorage) — the
// helper under test only needs the close-action placeholder.
vi.mock("../component/Common/Snackbar/snackbar.tsx", () => ({ DefaultCloseAction: () => null }));
vi.mock("../api/explorer.ts", () => ({ Metadata: {}, FileType: {} }));

import { copyToClipboard } from "./index.ts";

describe("copyToClipboard", () => {
  beforeEach(() => {
    enqueueSnackbar.mockClear();
    Object.defineProperty(navigator, "clipboard", {
      value: { writeText: vi.fn().mockResolvedValue(undefined) },
      configurable: true,
    });
  });

  it("writes the text and anchors feedback top-center, clear of dialog buttons", async () => {
    await copyToClipboard("https://example.com/s/abc");
    expect(navigator.clipboard.writeText).toHaveBeenCalledWith("https://example.com/s/abc");
    expect(enqueueSnackbar).toHaveBeenCalledTimes(1);
    expect(enqueueSnackbar.mock.calls[0][1].anchorOrigin).toEqual({ vertical: "top", horizontal: "center" });
  });

  it("anchors the manual-copy warning top-center when the Clipboard API is unavailable", async () => {
    Object.defineProperty(navigator, "clipboard", { value: undefined, configurable: true });
    await copyToClipboard("text");
    expect(enqueueSnackbar).toHaveBeenCalledTimes(1);
    const options = enqueueSnackbar.mock.calls[0][1];
    expect(options.variant).toBe("warning");
    expect(options.anchorOrigin).toEqual({ vertical: "top", horizontal: "center" });
  });
});
