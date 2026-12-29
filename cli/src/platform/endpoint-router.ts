import type { Transport } from "@cloudreve/sdk/protocol";
import type { RoutingMode } from "./state.js";

export const LOCAL_PROBE_TIMEOUT_MS = 900;

export const PUBLIC_PROBE_TIMEOUT_MS = 3000;

export const ROUTE_TTL_MS = 60_000;

const LOCAL_RTT_PREFERENCE = 0.85;

export interface EndpointProfile {
  endpoint: string;
  alternateEndpoints?: string[];
  routingMode?: RoutingMode;
  pinnedInstanceId?: string;
}

export interface EndpointProbeResult {
  endpoint: string;
  isLocal: boolean;
  reachable: boolean;
  rttMs?: number;
  instanceId?: string;
  title?: string;
  instanceMatched: boolean;
  error?: string;
}

export interface RouteResolution {
  activeEndpoint: string;
  primary: string;
  routingMode: RoutingMode;
  pinnedInstanceId?: string;
  expectedInstanceId: string;
  verifiedAlternates: string[];
  probes: EndpointProbeResult[];
}

export interface ProbeOptions {
  signal?: AbortSignal;
  transport?: Transport;
  now?: () => number;
}

/** True for loopback, private LAN, mesh VPN, link-local and mDNS hostnames. */
export function isLocalEndpoint(origin: string): boolean {
  let host: string;

  try {
    host = new URL(origin).hostname
      .toLowerCase()
      .replace(/^\[|\]$/g, "")
      .replace(/\.$/, "");
  } catch {
    return false;
  }

  if (!host) {
    return false;
  }

  if (
    host === "localhost" ||
    host === "::1" ||
    host.endsWith(".local") ||
    host.endsWith(".lan") ||
    host.endsWith(".home.arpa")
  ) {
    return true;
  }

  const octets = host.split(".");

  if (
    octets.length !== 4 ||
    octets.some((octet) => !/^\d{1,3}$/.test(octet) || Number(octet) > 255)
  ) {
    return false;
  }

  const a = Number(octets[0]);
  const b = Number(octets[1]);

  return (
    a === 10 ||
    a === 127 ||
    (a === 172 && b >= 16 && b <= 31) ||
    (a === 192 && b === 168) ||
    (a === 100 && b >= 64 && b <= 127) ||
    (a === 169 && b === 254)
  );
}

export async function probeEndpoint(
  origin: string,
  options: ProbeOptions = {},
): Promise<EndpointProbeResult> {
  const isLocal = isLocalEndpoint(origin);
  const started = performance.now();
  const controller = new AbortController();

  const signal = options.signal
    ? AbortSignal.any([options.signal, controller.signal])
    : controller.signal;

  const base = { endpoint: origin, isLocal, instanceMatched: false };
  const request = options.transport ?? ((url: string, init?: RequestInit) => fetch(url, init));
  let timer: ReturnType<typeof setTimeout> | undefined;

  const deadline = new Promise<never>((_, reject) => {
    timer = setTimeout(
      () => {
        const error = new Error("timeout");

        controller.abort(error);
        reject(error);
      },
      isLocal ? LOCAL_PROBE_TIMEOUT_MS : PUBLIC_PROBE_TIMEOUT_MS,
    );
  });

  try {
    const response = await Promise.race([
      request(`${origin.replace(/\/+$/, "")}/api/v4/site/config/basic`, {
        method: "GET",
        redirect: "error",
        credentials: "omit",
        headers: { Accept: "application/json" },
        signal,
      }),
      deadline,
    ]);

    const rttMs = Math.max(1, Math.round(performance.now() - started));

    if (!response.ok) {
      return { ...base, reachable: false, rttMs, error: `HTTP ${response.status}` };
    }

    const payload = (await response.json()) as unknown;

    const record =
      payload && typeof payload === "object" && !Array.isArray(payload)
        ? (payload as Record<string, unknown>)
        : undefined;

    const data =
      record?.code === 0 &&
      record.data &&
      typeof record.data === "object" &&
      !Array.isArray(record.data)
        ? (record.data as Record<string, unknown>)
        : undefined;

    if (!data) {
      return { ...base, reachable: false, rttMs, error: "Not a Cloudreve API" };
    }

    return {
      ...base,
      reachable: true,
      rttMs,
      instanceId: typeof data.instance_id === "string" ? data.instance_id : "",
      title: typeof data.title === "string" ? data.title : undefined,
    };
  } catch (error) {
    return {
      ...base,
      reachable: false,
      rttMs: Math.max(1, Math.round(performance.now() - started)),
      error: options.signal?.aborted
        ? "cancelled"
        : error instanceof Error
          ? error.message
          : "unreachable",
    };
  } finally {
    clearTimeout(timer);
  }
}

function alternatesOf(profile: EndpointProfile): string[] {
  return [...new Set(profile.alternateEndpoints ?? [])].filter(
    (origin) => origin !== profile.endpoint,
  );
}

function expectedInstanceId(
  profile: EndpointProfile,
  probes: readonly EndpointProbeResult[],
): string {
  const pinned = profile.pinnedInstanceId?.trim();

  if (pinned) {
    return pinned;
  }

  const primary = probes.find((probe) => probe.endpoint === profile.endpoint);

  return primary?.reachable ? (primary.instanceId?.trim() ?? "") : "";
}

function applyInstancePinning(
  profile: EndpointProfile,
  raw: readonly EndpointProbeResult[],
): EndpointProbeResult[] {
  const expected = expectedInstanceId(profile, raw);

  return raw.map((probe) => {
    if (!probe.reachable) {
      return { ...probe, instanceMatched: false };
    }

    if (expected === "") {
      if (probe.endpoint === profile.endpoint) {
        return { ...probe, instanceMatched: true };
      }

      return {
        ...probe,
        instanceMatched: false,
        error: "Instance ID unavailable for verification",
      };
    }

    if (probe.instanceId === expected) {
      return { ...probe, instanceMatched: true };
    }

    return { ...probe, instanceMatched: false, error: "Instance ID mismatch" };
  });
}

function rankOf(probe: EndpointProbeResult, primary: string): [number, number, number, string] {
  const rtt = probe.rttMs ?? Number.MAX_SAFE_INTEGER;
  const score = probe.isLocal ? rtt * LOCAL_RTT_PREFERENCE : rtt;

  return [score, probe.isLocal ? 0 : 1, probe.endpoint === primary ? 0 : 1, probe.endpoint];
}

function bestEndpoint(
  candidates: readonly EndpointProbeResult[],
  primary: string,
): string | undefined {
  const sorted = [...candidates].sort((left, right) => {
    const a = rankOf(left, primary);
    const b = rankOf(right, primary);

    return a[0] - b[0] || a[1] - b[1] || a[2] - b[2] || a[3].localeCompare(b[3]);
  });

  return sorted[0]?.endpoint;
}

export function selectBestEndpoint(
  profile: EndpointProfile,
  probes: readonly EndpointProbeResult[],
): string {
  const primary = profile.endpoint;
  const alternates = alternatesOf(profile);
  const mode = profile.routingMode ?? "auto";

  if (mode === "public-only" || !alternates.length) {
    return primary;
  }

  const expected = expectedInstanceId(profile, probes);

  const verified = probes.filter(
    (probe) =>
      probe.endpoint !== primary &&
      alternates.includes(probe.endpoint) &&
      probe.reachable &&
      probe.instanceMatched &&
      expected !== "" &&
      probe.instanceId === expected,
  );

  if (mode === "prefer-local") {
    return bestEndpoint(verified, primary) ?? primary;
  }

  const primaryProbe = probes.find((probe) => probe.endpoint === primary);
  const candidates = primaryProbe?.reachable ? [...verified, primaryProbe] : verified;

  return bestEndpoint(candidates, primary) ?? primary;
}

export async function probeEndpoints(
  profile: EndpointProfile,
  options: ProbeOptions = {},
): Promise<RouteResolution> {
  const primary = profile.endpoint;
  const alternates = alternatesOf(profile);

  const raw = await Promise.all(
    [primary, ...alternates].map((origin) => probeEndpoint(origin, options)),
  );

  const expected = expectedInstanceId(profile, raw);
  const probes = applyInstancePinning(profile, raw);
  const activeEndpoint = selectBestEndpoint(profile, probes);

  return {
    activeEndpoint,
    primary,
    routingMode: profile.routingMode ?? "auto",
    ...(profile.pinnedInstanceId ? { pinnedInstanceId: profile.pinnedInstanceId } : {}),
    expectedInstanceId: expected,
    verifiedAlternates: probes
      .filter((probe) => probe.endpoint !== primary && probe.reachable && probe.instanceMatched)
      .map((probe) => probe.endpoint),
    probes,
  };
}

export class EndpointRouter {
  private cached?: { resolution: RouteResolution; at: number };
  private pending?: Promise<RouteResolution>;

  constructor(
    private readonly profile: EndpointProfile,
    private readonly options: ProbeOptions = {},
  ) {}

  private staticResolution(): RouteResolution {
    return {
      activeEndpoint: this.profile.endpoint,
      primary: this.profile.endpoint,
      routingMode: this.profile.routingMode ?? "auto",
      ...(this.profile.pinnedInstanceId ? { pinnedInstanceId: this.profile.pinnedInstanceId } : {}),
      expectedInstanceId: "",
      verifiedAlternates: [],
      probes: [],
    };
  }

  private isStatic(): boolean {
    return (
      (this.profile.routingMode ?? "auto") === "public-only" ||
      alternatesOf(this.profile).length === 0
    );
  }

  private clock(): number {
    return (this.options.now ?? Date.now)();
  }

  async resolve(force = false): Promise<RouteResolution> {
    if (this.isStatic()) {
      return this.staticResolution();
    }

    const now = this.clock();

    if (!force && this.cached && now - this.cached.at < ROUTE_TTL_MS) {
      return this.cached.resolution;
    }

    if (!force && this.pending) {
      return this.pending;
    }

    this.pending = probeEndpoints(this.profile, {
      signal: this.options.signal,
      transport: this.options.transport,
    })
      .then((resolution) => {
        this.cached = { resolution, at: this.clock() };

        return resolution;
      })
      .finally(() => {
        this.pending = undefined;
      });

    return this.pending;
  }

  async active(): Promise<string> {
    return (await this.resolve()).activeEndpoint;
  }

  reportFailure(endpoint: string): string {
    const primary = this.profile.endpoint;

    if (endpoint === primary) {
      return primary;
    }

    const resolution = this.cached?.resolution ?? this.staticResolution();

    const probes = resolution.probes.map((probe) =>
      probe.endpoint === endpoint
        ? { ...probe, reachable: false, error: "Connection failed" }
        : probe,
    );

    this.cached = {
      at: this.clock(),
      resolution: {
        ...resolution,
        activeEndpoint: primary,
        verifiedAlternates: resolution.verifiedAlternates.filter((origin) => origin !== endpoint),
        probes,
      },
    };

    return primary;
  }
}
