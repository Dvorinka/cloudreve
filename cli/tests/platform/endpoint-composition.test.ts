import { afterEach, beforeEach, expect, it } from "vitest";
import { mkdtemp, rm } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { http, HttpResponse } from "msw";
import { setupServer } from "msw/node";
import { compose } from "../../src/composition.js";
import { parse } from "../../src/program.js";
import { State } from "../../src/platform/state.js";
import { context } from "../commands/context.js";

const primary = "https://cloudreve.test";
const lan = "http://10.0.0.10:5212";

let server: ReturnType<typeof setupServer>;

beforeEach(() => {
  server = setupServer();
  server.listen({ onUnhandledRequest: "error" });
});

afterEach(() => {
  server.close();
});

async function open(dir: string, argv: string[] = ["auth", "status"]) {
  return compose(
    parse([...argv, "--config-dir", dir]),
    context().c.io,
    new AbortController().signal,
    {},
  );
}

function basic(instanceId: string, title: string) {
  return HttpResponse.json({ code: 0, data: { instance_id: instanceId, title } });
}

it("routes verified alternates, fails back to primary and exposes probe results", async () => {
  const dir = await mkdtemp(join(tmpdir(), "cr-route-"));
  const state = new State(dir);
  const seen: string[] = [];
  const credentials: Array<string | null> = [];

  await state.write("config.json", {
    version: 1,
    selected: "p",
    profiles: {
      p: {
        id: "stable",
        endpoint: primary,
        alternateEndpoints: [lan],
        routingMode: "prefer-local",
        pinnedInstanceId: "inst-1",
        accountId: "a",
        credentialStore: "file",
      },
    },
  });

  server.use(
    http.get(`${primary}/api/v4/site/ping`, () => {
      seen.push("primary ping");

      return HttpResponse.json({ code: 0, data: "4.18.0" });
    }),
    http.get(`${lan}/api/v4/site/ping`, () => {
      seen.push("lan ping");

      return HttpResponse.json({ code: 0, data: "4.18.0" });
    }),
    http.get(`${primary}/api/v4/site/config/basic`, ({ request }) => {
      credentials.push(request.headers.get("authorization"));

      return basic("inst-1", "Primary");
    }),
    http.get(`${lan}/api/v4/site/config/basic`, ({ request }) => {
      credentials.push(request.headers.get("authorization"));

      return basic("inst-1", "LAN");
    }),
    http.get(`${primary}/api/v4/user/me`, ({ request }) => {
      seen.push("primary me");
      credentials.push(request.headers.get("authorization"));

      return HttpResponse.json({ code: 0, data: { id: "a", nickname: "Name" } });
    }),
    http.get(`${lan}/api/v4/user/me`, () => {
      seen.push("lan me");

      return HttpResponse.error();
    }),
  );

  const c = await open(dir);

  try {
    await c.signIn({
      user: { id: "a", nickname: "Name" },
      token: {
        access_token: "access",
        refresh_token: "refresh",
        access_expires: "2030-01-01",
        refresh_expires: "2031-01-01",
      },
    });

    const probed = await c.endpointRoute("p", true);

    expect(probed).toMatchObject({
      activeEndpoint: lan,
      primary,
      routingMode: "prefer-local",
      pinnedInstanceId: "inst-1",
      expectedInstanceId: "inst-1",
      verifiedAlternates: [lan],
    });

    expect(probed.probes.every((probe) => probe.instanceMatched)).toBe(true);
    expect(credentials).toEqual([null, null]);

    const cached = await c.endpointRoute("p");

    expect(cached.activeEndpoint).toBe(lan);

    const backend = await c.backend();

    expect(await backend.account.me()).toMatchObject({ id: "a", nickname: "Name" });
    expect(seen).toEqual(["lan ping", "lan me", "primary me"]);
    expect(credentials).toContain("Bearer access");

    await expect(c.endpointRoute("missing")).rejects.toThrow("Unknown profile");
    expect(c.auth({ endpoint: "https://other.test" }).endpoint).toBe("https://other.test");
    expect(c.auth({ endpoint: primary }).endpoint).toBe(primary);
  } finally {
    await c.dispose();
    await rm(dir, { recursive: true, force: true });
  }
});

it("never sends authenticated requests to an alternate with a mismatched instance_id", async () => {
  const dir = await mkdtemp(join(tmpdir(), "cr-route-mismatch-"));
  const state = new State(dir);
  const requests: Array<{ url: string; authorization: string | null }> = [];

  await state.write("config.json", {
    version: 1,
    selected: "p",
    profiles: {
      p: {
        id: "stable",
        endpoint: primary,
        alternateEndpoints: [lan],
        routingMode: "auto",
        pinnedInstanceId: "inst-1",
        accountId: "a",
        credentialStore: "file",
      },
    },
  });

  server.use(
    http.get(`${primary}/api/v4/site/ping`, () => HttpResponse.json({ code: 0, data: "4.18.0" })),
    http.get(`${lan}/api/v4/site/ping`, () => HttpResponse.json({ code: 0, data: "4.18.0" })),
    http.get(`${primary}/api/v4/site/config/basic`, () => basic("inst-1", "Primary")),
    http.get(`${lan}/api/v4/site/config/basic`, () => basic("inst-evil", "Evil")),
    http.get(`${primary}/api/v4/user/me`, ({ request }) => {
      requests.push({
        url: request.url,
        authorization: request.headers.get("authorization"),
      });

      return HttpResponse.json({ code: 0, data: { id: "a", nickname: "Name" } });
    }),
    http.get(`${lan}/api/v4/user/me`, ({ request }) => {
      requests.push({
        url: request.url,
        authorization: request.headers.get("authorization"),
      });

      return HttpResponse.json({ code: 0, data: { id: "evil", nickname: "Evil" } });
    }),
  );

  const c = await open(dir);

  try {
    await c.signIn({
      user: { id: "a", nickname: "Name" },
      token: {
        access_token: "access",
        refresh_token: "refresh",
        access_expires: "2030-01-01",
        refresh_expires: "2031-01-01",
      },
    });

    const route = await c.endpointRoute("p", true);

    expect(route.activeEndpoint).toBe(primary);
    expect(route.verifiedAlternates).toEqual([]);

    expect(route.probes.find((probe) => probe.endpoint === lan)).toMatchObject({
      instanceMatched: false,
      error: "Instance ID mismatch",
    });

    const backend = await c.backend();

    expect(await backend.account.me()).toMatchObject({ id: "a" });

    expect(requests).toEqual([
      { url: `${primary}/api/v4/user/me`, authorization: "Bearer access" },
    ]);
  } finally {
    await c.dispose();
    await rm(dir, { recursive: true, force: true });
  }
});

it("uses the raw transport when no profile exists for an explicit request", async () => {
  const dir = await mkdtemp(join(tmpdir(), "cr-route-empty-"));
  const bodies: string[] = [];

  server.use(
    http.get(`${primary}/api/v4/site/config/basic`, () => {
      bodies.push("probed");

      return basic("inst-1", "Primary");
    }),
  );

  const c = await open(dir, ["profile", "list"]);

  try {
    const response = await c.transport(`${primary}/api/v4/site/config/basic`);

    expect(response.ok).toBe(true);
    expect(bodies).toEqual(["probed"]);
    expect(c.auth({ endpoint: primary }).endpoint).toBe(primary);
  } finally {
    await c.dispose();
    await rm(dir, { recursive: true, force: true });
  }
});
