import { describe, expect, it } from "vitest";
import { isChunkLoadError, shouldAutoReload } from "./ErrorBoundary.tsx";

const fakeStorage = (initial: Record<string, string> = {}) => {
  const map = new Map(Object.entries(initial));
  return {
    map,
    getItem: (key: string) => map.get(key) ?? null,
    setItem: (key: string, value: string) => {
      map.set(key, value);
    },
  };
};

describe("isChunkLoadError", () => {
  it("matches stale-precache module load failures", () => {
    expect(isChunkLoadError("TypeError: Failed to fetch dynamically imported module: /assets/index-abc.js")).toBe(true);
    expect(isChunkLoadError("Loading chunk 123 failed")).toBe(true);
  });

  it("does not match ordinary render errors", () => {
    expect(isChunkLoadError("Error: Minified React error #310;")).toBe(false);
    expect(isChunkLoadError("")).toBe(false);
  });
});

describe("shouldAutoReload", () => {
  const chunkError = "Failed to fetch dynamically imported module";
  const now = 1_700_000_000_000;

  it("reloads once for a chunk load error and records the attempt", () => {
    const storage = fakeStorage();
    expect(shouldAutoReload(chunkError, storage, now)).toBe(true);
    expect(storage.map.size).toBe(1);
  });

  it("does not reload again inside the cooldown window", () => {
    const storage = fakeStorage();
    shouldAutoReload(chunkError, storage, now);
    expect(shouldAutoReload(chunkError, storage, now + 5_000)).toBe(false);
  });

  it("reloads again after the cooldown window", () => {
    const storage = fakeStorage();
    shouldAutoReload(chunkError, storage, now);
    expect(shouldAutoReload(chunkError, storage, now + 31_000)).toBe(true);
  });

  it("never reloads for non-chunk errors", () => {
    const storage = fakeStorage();
    expect(shouldAutoReload("Error: Minified React error #310;", storage, now)).toBe(false);
    expect(storage.map.size).toBe(0);
  });

  it("falls back to reloading when storage is unavailable", () => {
    const broken = {
      getItem: () => {
        throw new Error("denied");
      },
      setItem: () => {},
    };
    expect(shouldAutoReload(chunkError, broken, now)).toBe(true);
  });
});
