import type { Transport } from "@cloudreve/sdk/protocol";
import { EndpointRouter, type EndpointProfile } from "./endpoint-router.js";

export const transport: Transport = (url, init) => fetch(url, init);

export interface EndpointTransportOptions {
  base: Transport;
  probe: Transport;
  signal?: AbortSignal;
  now?: () => number;
}

export interface EndpointTransport {
  transport: Transport;
  router: EndpointRouter;
}

export function createEndpointTransport(
  profile: EndpointProfile,
  options: EndpointTransportOptions,
): EndpointTransport {
  const router = new EndpointRouter(profile, {
    signal: options.signal,
    transport: options.probe,
    now: options.now,
  });

  const primary = profile.endpoint;

  return {
    router,
    transport: async (url, init) => {
      const request = new URL(url);

      if (request.origin !== primary) {
        return options.base(url, init);
      }

      const active = await router.active();

      if (active === primary) {
        return options.base(url, init);
      }

      const target = new URL(active);

      target.pathname = request.pathname;
      target.search = request.search;
      target.hash = request.hash;

      try {
        return await options.base(target.toString(), init);
      } catch (error) {
        const method = (init?.method ?? "GET").toUpperCase();

        if ((method !== "GET" && method !== "HEAD") || init?.signal?.aborted) {
          throw error;
        }

        router.reportFailure(active);

        return options.base(url, init);
      }
    },
  };
}
