import { afterEach, expect, it, vi } from "vitest";
import type { Transport } from "@cloudreve/sdk/protocol";
import {
  EndpointRouter,
  ROUTE_TTL_MS,
  isLocalEndpoint,
  probeEndpoint,
  probeEndpoints,
  selectBestEndpoint,
  type EndpointProbeResult,
  type EndpointProfile,
} from "../../src/platform/endpoint-router.js";
import { createEndpointTransport } from "../../src/platform/transport.js";

const primary = "https://cloud.example.test";
const lan = "http://10.0.0.10:5212";
const mesh = "http://100.77.51.73:5212";
const pinned = "inst-abc";

function probe(
  endpoint: string,
  overrides: Partial<EndpointProbeResult> = {},
): EndpointProbeResult {
  return {
    endpoint,
    isLocal: endpoint !== primary,
    reachable: true,
    rttMs: 20,
    instanceId: pinned,
    instanceMatched: true,
    ...overrides,
  };
}

function profile(overrides: Partial<EndpointProfile> = {}): EndpointProfile {
  return {
    endpoint: primary,
    alternateEndpoints: [lan],
    routingMode: "auto",
    pinnedInstanceId: pinned,
    ...overrides,
  };
}

function basic(instanceId: string, title = "Cloudreve") {
  return new Response(JSON.stringify({ code: 0, data: { instance_id: instanceId, title } }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

it("classifies loopback, private, mesh and mDNS hosts as local", () => {
  for (const origin of [
    "http://localhost:5212",
    "http://localhost.:5212",
    "http://LOCALHOST:5212",
    "http://127.0.0.1",
    "http://127.255.255.254:5212",
    "http://[::1]:5212",
    "http://10.0.0.10:5212",
    "http://172.16.0.1:5212",
    "http://172.31.255.255:5212",
    "http://192.168.1.5:5212",
    "http://100.64.0.1:5212",
    "http://100.127.255.254:5212",
    "http://169.254.1.2:5212",
    "http://nas.local:5212",
    "http://printer.lan:5212",
    "http://box.home.arpa:5212",
  ]) {
    expect(isLocalEndpoint(origin)).toBe(true);
  }

  for (const origin of [
    "https://cloud.example.test",
    "https://172.15.0.1",
    "https://172.32.0.1",
    "https://100.63.0.1",
    "https://100.128.0.1",
    "https://192.169.0.1",
    "https://169.253.0.1",
    "https://localhost.example.test",
    "https://256.0.0.1",
    "https://1.2.3",
    "https://[2001:db8::1]",
    "not a url",
    "file:///",
  ]) {
    expect(isLocalEndpoint(origin)).toBe(false);
  }
});

it("probes the unauthenticated basic site endpoint and reports failures", async () => {
  const calls: Array<{ url: string; init?: RequestInit }> = [];

  const online: Transport = async (url, init) => {
    calls.push({ url, init });

    return basic("inst-abc", "Home");
  };

  const ok = await probeEndpoint("http://10.0.0.10:5212/", { transport: online });

  expect(ok).toMatchObject({
    endpoint: "http://10.0.0.10:5212/",
    isLocal: true,
    reachable: true,
    instanceId: "inst-abc",
    title: "Home",
    instanceMatched: false,
  });

  expect(ok.rttMs).toBeGreaterThanOrEqual(1);
  expect(calls).toHaveLength(1);
  expect(calls[0]?.url).toBe("http://10.0.0.10:5212/api/v4/site/config/basic");

  expect(calls[0]?.init).toMatchObject({
    method: "GET",
    redirect: "error",
    credentials: "omit",
  });

  expect(new Headers(calls[0]?.init?.headers).has("Authorization")).toBe(false);

  const minimal = await probeEndpoint(primary, {
    transport: async () => new Response(JSON.stringify({ code: 0, data: {} }), { status: 200 }),
  });

  expect(minimal).toMatchObject({ reachable: true, instanceId: "", title: undefined });

  for (const response of [
    new Response("nope", { status: 503 }),
    new Response(JSON.stringify([1, 2]), { status: 200 }),
    new Response(JSON.stringify({ code: 1, data: {} }), { status: 200 }),
    new Response(JSON.stringify({ code: 0, data: [] }), { status: 200 }),
    new Response(JSON.stringify({ code: 0, data: null }), { status: 200 }),
  ]) {
    const rejected = await probeEndpoint(primary, { transport: async () => response });

    expect(rejected.reachable).toBe(false);
    expect(rejected.error).toMatch(/HTTP 503|Not a Cloudreve API/);
  }

  const failure = await probeEndpoint(primary, {
    transport: async () => {
      throw new Error("network down");
    },
  });

  expect(failure).toMatchObject({ reachable: false, error: "network down" });

  const unknown = await probeEndpoint(primary, {
    transport: (async () => {
      throw "offline";
    }) as unknown as Transport,
  });

  expect(unknown).toMatchObject({ reachable: false, error: "unreachable" });

  const controller = new AbortController();

  controller.abort();

  const cancelled = await probeEndpoint(primary, {
    signal: controller.signal,
    transport: async () => {
      throw new Error("aborted");
    },
  });

  expect(cancelled).toMatchObject({ reachable: false, error: "cancelled" });
});

it("applies local and public probe timeouts even if a transport ignores abort", async () => {
  vi.useFakeTimers();

  try {
    const local = probeEndpoint(lan, { transport: () => new Promise(() => {}) });

    await vi.advanceTimersByTimeAsync(899);
    expect(vi.getTimerCount()).toBe(1);
    await vi.advanceTimersByTimeAsync(1);

    expect(await local).toMatchObject({ reachable: false, error: "timeout" });

    const remote = probeEndpoint(primary, { transport: () => new Promise(() => {}) });

    await vi.advanceTimersByTimeAsync(2999);
    expect(vi.getTimerCount()).toBe(1);
    await vi.advanceTimersByTimeAsync(1);

    expect(await remote).toMatchObject({ reachable: false, error: "timeout" });
  } finally {
    vi.useRealTimers();
  }
});

it("falls back to the platform fetch implementation when no transport is provided", async () => {
  const fetchMock = vi.fn(async () => basic("inst-fetch"));

  vi.stubGlobal("fetch", fetchMock);

  const result = await probeEndpoint(primary);

  expect(result).toMatchObject({ reachable: true, instanceId: "inst-fetch" });
  expect(fetchMock).toHaveBeenCalledOnce();
});

it("rejects unverified alternate endpoints even when a probe claims a match", () => {
  const probes = [
    probe(primary, {
      isLocal: false,
      rttMs: 45,
      instanceId: pinned,
    }),
    probe(lan, {
      isLocal: true,
      rttMs: 2,
      instanceId: "inst-evil",
      instanceMatched: true,
    }),
  ];

  expect(selectBestEndpoint(profile(), probes)).toBe(primary);
  expect(selectBestEndpoint(profile({ routingMode: "prefer-local" }), probes)).toBe(primary);

  const forgedWithoutPin = [
    probe(primary, { reachable: false, instanceId: pinned }),
    probe(lan, { instanceMatched: true, instanceId: pinned }),
  ];

  expect(selectBestEndpoint(profile({ pinnedInstanceId: undefined }), forgedWithoutPin)).toBe(
    primary,
  );

  const blankInstance = [
    probe(primary, { isLocal: false, instanceId: "" }),
    probe(lan, { instanceMatched: true, instanceId: "" }),
  ];

  expect(selectBestEndpoint(profile({ pinnedInstanceId: undefined }), blankInstance)).toBe(primary);

  const missingInstance = [
    probe(primary, { isLocal: false, instanceId: undefined }),
    probe(lan, { instanceMatched: true, instanceId: "" }),
  ];

  expect(selectBestEndpoint(profile({ pinnedInstanceId: undefined }), missingInstance)).toBe(
    primary,
  );

  const unrelated = [
    probe(primary, { isLocal: false }),
    probe(lan, { instanceId: pinned }),
    probe("https://unlisted.example.test", { rttMs: 1 }),
  ];

  expect(selectBestEndpoint(profile(), unrelated)).toBe(lan);
});

it("selects endpoints according to auto, prefer-local and public-only modes", () => {
  const close = [
    probe(primary, { isLocal: false, rttMs: 100 }),
    probe(lan, { isLocal: true, rttMs: 110 }),
  ];

  expect(selectBestEndpoint(profile(), close)).toBe(lan);

  expect(
    selectBestEndpoint(profile(), [
      probe(primary, { isLocal: false, rttMs: 10 }),
      probe(lan, { isLocal: true, rttMs: 20 }),
    ]),
  ).toBe(primary);

  const preferLocal = [
    probe(primary, { isLocal: false, rttMs: 1 }),
    probe(lan, { isLocal: true, rttMs: 15 }),
    probe(mesh, { isLocal: true, rttMs: 6 }),
  ];

  expect(
    selectBestEndpoint(
      profile({ routingMode: "prefer-local", alternateEndpoints: [lan, mesh] }),
      preferLocal,
    ),
  ).toBe(mesh);

  expect(selectBestEndpoint(profile({ routingMode: "public-only" }), preferLocal)).toBe(primary);

  expect(
    selectBestEndpoint(profile({ routingMode: "prefer-local" }), [
      probe(primary, { isLocal: false, rttMs: 1 }),
    ]),
  ).toBe(primary);

  expect(selectBestEndpoint(profile({ alternateEndpoints: undefined }), preferLocal)).toBe(primary);

  expect(
    selectBestEndpoint(profile({ alternateEndpoints: [lan], routingMode: undefined }), close),
  ).toBe(lan);

  const ties = [
    probe(primary, { isLocal: true, rttMs: 10 }),
    probe(lan, { isLocal: true, rttMs: 10 }),
  ];

  expect(selectBestEndpoint(profile(), ties)).toBe(primary);

  expect(
    selectBestEndpoint(
      profile({ endpoint: lan, alternateEndpoints: [mesh, "http://10.0.0.11:5212"] }),
      [
        probe(mesh, { isLocal: true, rttMs: 10 }),
        probe("http://10.0.0.11:5212", { isLocal: true, rttMs: 10 }),
      ],
    ),
  ).toBe("http://10.0.0.11:5212");

  const missingRtt = [
    probe(primary, { isLocal: false, rttMs: undefined }),
    probe(lan, { isLocal: true, rttMs: undefined }),
  ];

  expect(selectBestEndpoint(profile(), missingRtt)).toBe(lan);

  expect(
    selectBestEndpoint(profile(), [
      probe(primary, { isLocal: false, rttMs: 1 }),
      probe(lan, { reachable: false }),
    ]),
  ).toBe(primary);
});

it("falls back to primary when an alternate is unreachable", () => {
  const probes = [
    probe(primary, { isLocal: false, rttMs: 50 }),
    probe(lan, { isLocal: true, reachable: false }),
  ];

  expect(selectBestEndpoint(profile(), probes)).toBe(primary);
  expect(selectBestEndpoint(profile({ routingMode: "prefer-local" }), probes)).toBe(primary);
});

it("pins alternates to the primary or configured instance_id", async () => {
  const transport: Transport = async (url) => {
    if (url.startsWith(primary)) {
      return basic(pinned);
    }

    if (url.startsWith(lan)) {
      return basic("inst-evil");
    }

    return basic(pinned);
  };

  const mismatch = await probeEndpoints(profile({ alternateEndpoints: [lan] }), { transport });

  expect(mismatch.expectedInstanceId).toBe(pinned);
  expect(mismatch.activeEndpoint).toBe(primary);
  expect(mismatch.verifiedAlternates).toEqual([]);

  expect(mismatch.probes.find((item) => item.endpoint === lan)).toMatchObject({
    reachable: true,
    instanceMatched: false,
    error: "Instance ID mismatch",
  });

  const matched = await probeEndpoints(
    profile({ alternateEndpoints: [lan, mesh], routingMode: "prefer-local" }),
    {
      transport: async (url) => (url.startsWith(lan) ? basic(pinned) : basic("inst-other")),
    },
  );

  expect(matched.verifiedAlternates).toEqual([lan]);
  expect(matched.activeEndpoint).toBe(lan);
  expect(matched.pinnedInstanceId).toBe(pinned);

  expect(matched.probes.find((item) => item.endpoint === mesh)).toMatchObject({
    instanceMatched: false,
    error: "Instance ID mismatch",
  });

  const derived = await probeEndpoints(
    profile({ pinnedInstanceId: undefined, alternateEndpoints: [lan] }),
    {
      transport: async (url) =>
        url.startsWith(primary) ? basic("inst-derived") : basic("inst-derived"),
    },
  );

  expect(derived.expectedInstanceId).toBe("inst-derived");
  expect(derived.activeEndpoint).toBe(lan);
  expect(derived.pinnedInstanceId).toBeUndefined();

  const unreachablePrimary = await probeEndpoints(profile({ alternateEndpoints: [lan] }), {
    transport: async (url) => {
      if (url.startsWith(primary)) {
        throw new Error("offline");
      }

      return basic(pinned);
    },
  });

  expect(unreachablePrimary.activeEndpoint).toBe(lan);
  expect(unreachablePrimary.verifiedAlternates).toEqual([lan]);

  expect(unreachablePrimary.probes.find((item) => item.endpoint === primary)).toMatchObject({
    reachable: false,
  });

  const unpinnedUnreachable = await probeEndpoints(
    profile({ pinnedInstanceId: undefined, alternateEndpoints: [lan] }),
    {
      transport: async (url) => {
        if (url.startsWith(primary)) {
          throw new Error("offline");
        }

        return basic("inst-some");
      },
    },
  );

  expect(unpinnedUnreachable.expectedInstanceId).toBe("");
  expect(unpinnedUnreachable.activeEndpoint).toBe(primary);
  expect(unpinnedUnreachable.verifiedAlternates).toEqual([]);

  expect(unpinnedUnreachable.probes.find((item) => item.endpoint === lan)).toMatchObject({
    instanceMatched: false,
    error: "Instance ID unavailable for verification",
  });

  const blankPrimary = await probeEndpoints(
    profile({
      pinnedInstanceId: undefined,
      alternateEndpoints: [lan],
      routingMode: undefined,
    }),
    {
      transport: async (url) => (url.startsWith(primary) ? basic("") : basic("inst-other")),
    },
  );

  expect(blankPrimary.activeEndpoint).toBe(primary);
  expect(blankPrimary.routingMode).toBe("auto");

  expect(blankPrimary.probes.find((item) => item.endpoint === primary)).toMatchObject({
    instanceMatched: true,
  });
});

it("caches probes, deduplicates concurrent resolves and refreshes on demand", async () => {
  let now = 1000;
  let probeCalls = 0;

  const transport: Transport = async () => {
    probeCalls++;

    return basic(pinned);
  };

  const router = new EndpointRouter(
    profile({ routingMode: "prefer-local", alternateEndpoints: [lan] }),
    { transport, now: () => now },
  );

  expect(probeCalls).toBe(0);

  const [first, second] = await Promise.all([router.resolve(), router.resolve()]);

  expect(probeCalls).toBe(2);
  expect(first.activeEndpoint).toBe(lan);
  expect(second).toBe(first);
  expect(await router.active()).toBe(lan);
  expect(probeCalls).toBe(2);

  now += ROUTE_TTL_MS + 1;

  await router.resolve();
  expect(probeCalls).toBe(4);

  await router.resolve(true);
  expect(probeCalls).toBe(6);

  expect(
    await new EndpointRouter(profile({ routingMode: "prefer-local" }), { transport }).active(),
  ).toBe(lan);
});

it("keeps static routes offline and handles failures without a cached route", async () => {
  const offline: Transport = async () => {
    throw new Error("must not probe");
  };

  const none = new EndpointRouter(profile({ alternateEndpoints: [] }), { transport: offline });

  expect(await none.resolve()).toEqual({
    activeEndpoint: primary,
    primary,
    routingMode: "auto",
    pinnedInstanceId: pinned,
    expectedInstanceId: "",
    verifiedAlternates: [],
    probes: [],
  });

  const publicOnly = new EndpointRouter(
    profile({ routingMode: "public-only", pinnedInstanceId: undefined }),
    { transport: offline },
  );

  expect(await publicOnly.resolve()).toMatchObject({
    activeEndpoint: primary,
    routingMode: "public-only",
    probes: [],
  });

  expect(publicOnly.reportFailure(primary)).toBe(primary);
  expect(publicOnly.reportFailure(lan)).toBe(primary);
  expect(await publicOnly.active()).toBe(primary);

  let now = 0;

  const router = new EndpointRouter(profile({ routingMode: "prefer-local" }), {
    transport: async () => basic(pinned),
    now: () => now,
  });

  await router.resolve();
  expect(await router.active()).toBe(lan);
  expect(router.reportFailure(primary)).toBe(primary);
  expect(router.reportFailure(lan)).toBe(primary);
  expect(await router.active()).toBe(primary);

  now += ROUTE_TTL_MS + 1;
  expect(await router.active()).toBe(lan);
});

it("rewrites requests to a verified alternate and fails back to primary", async () => {
  const baseCalls: Array<{ url: string; init?: RequestInit }> = [];
  const probeCalls: Array<{ url: string; init?: RequestInit }> = [];

  const probeTransport: Transport = async (url, init) => {
    probeCalls.push({ url, init });

    return basic(probeCalls.length === 2 ? "inst-evil" : pinned);
  };

  const base: Transport = async (url, init) => {
    baseCalls.push({ url, init });

    if (url.startsWith(lan)) {
      throw new Error("alternate offline");
    }

    return new Response("ok", { status: 200 });
  };

  const rejected = createEndpointTransport(
    profile({ alternateEndpoints: [lan], routingMode: "prefer-local" }),
    { base, probe: probeTransport },
  );

  expect(
    (
      await rejected.transport("https://other.example.test/api/v4/file/info", {
        method: "POST",
      })
    ).status,
  ).toBe(200);

  expect(baseCalls[0]?.url).toBe("https://other.example.test/api/v4/file/info");
  expect(probeCalls).toHaveLength(0);

  const { transport, router } = createEndpointTransport(
    profile({ alternateEndpoints: [lan], routingMode: "prefer-local" }),
    { base, probe: async () => basic(pinned) },
  );

  const response = await transport(`${primary}/api/v4/file/info?uri=a#item`, {
    method: "GET",
    headers: { Authorization: "Bearer secret" },
  });

  expect(response.status).toBe(200);

  expect(baseCalls[1]).toMatchObject({
    url: `${lan}/api/v4/file/info?uri=a#item`,
    init: { method: "GET", headers: { Authorization: "Bearer secret" } },
  });

  expect(baseCalls[2]?.url).toBe(`${primary}/api/v4/file/info?uri=a#item`);
  expect((await router.resolve()).activeEndpoint).toBe(primary);

  await transport(`${primary}/api/v4/file/info`);

  expect(baseCalls[3]?.url).toBe(`${primary}/api/v4/file/info`);
});

it("fails back only for safe methods and does not fail over aborted or rejected alternates", async () => {
  let baseCalls = 0;

  const base: Transport = async (url) => {
    baseCalls++;

    if (url.startsWith(lan)) {
      throw new Error("network");
    }

    return new Response("ok", { status: 200 });
  };

  const head = createEndpointTransport(
    profile({ alternateEndpoints: [lan], routingMode: "prefer-local" }),
    { base, probe: async () => basic(pinned) },
  );

  expect((await head.transport(`${primary}/api/v4/file/info`, { method: "HEAD" })).status).toBe(
    200,
  );

  expect(baseCalls).toBe(2);

  let postCalls = 0;

  const post = createEndpointTransport(
    profile({ alternateEndpoints: [lan], routingMode: "prefer-local" }),
    {
      base: async (url) => {
        postCalls++;

        if (url.startsWith(lan)) {
          throw new Error("network");
        }

        return new Response("ok", { status: 200 });
      },
      probe: async () => basic(pinned),
    },
  );

  await expect(post.transport(`${primary}/api/v4/file/info`, { method: "POST" })).rejects.toThrow(
    "network",
  );

  expect(postCalls).toBe(1);

  const controller = new AbortController();

  controller.abort();

  let abortedCalls = 0;

  const aborted = createEndpointTransport(
    profile({ alternateEndpoints: [lan], routingMode: "prefer-local" }),
    {
      base: async () => {
        abortedCalls++;

        throw new Error("aborted");
      },
      probe: async () => basic(pinned),
    },
  );

  await expect(
    aborted.transport(`${primary}/api/v4/file/info`, {
      method: "GET",
      signal: controller.signal,
    }),
  ).rejects.toThrow("aborted");

  expect(abortedCalls).toBe(1);
});

it("never routes authenticated requests to an alternate with a mismatched instance", async () => {
  const baseCalls: Array<{ url: string; init?: RequestInit }> = [];
  const probeCalls: string[] = [];

  const probeTransport: Transport = async (url, init) => {
    probeCalls.push(url);
    expect(init?.headers).toMatchObject({ Accept: "application/json" });

    return url.startsWith(lan) ? basic("inst-evil") : basic(pinned);
  };

  const { transport } = createEndpointTransport(profile({ alternateEndpoints: [lan] }), {
    base: async (url, init) => {
      baseCalls.push({ url, init });

      return new Response("ok", { status: 200 });
    },
    probe: probeTransport,
  });

  await transport(`${primary}/api/v4/file/info`, {
    method: "GET",
    headers: { Authorization: "Bearer secret" },
  });

  expect(probeCalls).toHaveLength(2);

  expect(baseCalls).toMatchObject([
    {
      url: `${primary}/api/v4/file/info`,
      init: { headers: { Authorization: "Bearer secret" } },
    },
  ]);
});
