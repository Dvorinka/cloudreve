import { it, expect } from "vitest";
import { context } from "./context.js";
import { diagnostics } from "../../src/commands/diagnostics.js";

it("reports local connection metadata without network or retired cache state", async () => {
  const x = context();

  expect(await diagnostics(x.c)).toMatchObject({
    configuredProfiles: 1,
    online: false,
    profile: {
      routingMode: "auto",
      alternateEndpoints: [],
      pinnedInstanceId: null,
    },
    route: {
      activeEndpoint: "https://example.test",
      primary: "https://example.test",
      routingMode: "auto",
      pinnedInstanceId: null,
      verifiedAlternates: [],
      probes: [],
    },
  });

  expect(await diagnostics(x.c)).not.toHaveProperty("offline");
  expect(x.raw.backend).not.toHaveBeenCalled();
  expect(x.raw.endpointRoute).toHaveBeenLastCalledWith("test", false);
  x.c.inv.flags.online = true;

  expect(await diagnostics(x.c)).toMatchObject({ online: true });
  expect(x.b.account.me).toHaveBeenCalled();
  x.c.config.profiles = {};
  x.c.inv.flags = {};

  expect(await diagnostics(x.c)).toMatchObject({
    configuredProfiles: 0,
    profile: null,
    route: null,
  });
});

it("reports probed endpoint routes and probe results", async () => {
  const x = context(["diagnostics", "--probe-endpoints"]);

  x.c.config.profiles.test = {
    ...x.c.config.profiles.test!,
    alternateEndpoints: ["http://10.0.0.10:5212"],
    routingMode: "prefer-local",
    pinnedInstanceId: "inst-1",
  } as never;

  x.raw.endpointRoute.mockResolvedValue({
    activeEndpoint: "http://10.0.0.10:5212",
    primary: "https://example.test",
    routingMode: "prefer-local",
    pinnedInstanceId: "inst-1",
    expectedInstanceId: "inst-1",
    verifiedAlternates: ["http://10.0.0.10:5212"],
    probes: [
      {
        endpoint: "https://example.test",
        isLocal: false,
        reachable: true,
        rttMs: 30,
        instanceId: "inst-1",
        instanceMatched: true,
      },
      {
        endpoint: "http://10.0.0.10:5212",
        isLocal: true,
        reachable: true,
        rttMs: 2,
        instanceId: "inst-1",
        instanceMatched: true,
      },
    ],
  });

  const result = await diagnostics(x.c);

  expect(x.raw.endpointRoute).toHaveBeenCalledWith("test", true);

  expect(result).toMatchObject({
    profile: {
      alternateEndpoints: ["http://10.0.0.10:5212"],
      routingMode: "prefer-local",
      pinnedInstanceId: "inst-1",
    },
    route: {
      activeEndpoint: "http://10.0.0.10:5212",
      expectedInstanceId: "inst-1",
      verifiedAlternates: ["http://10.0.0.10:5212"],
      probes: [
        { endpoint: "https://example.test", instanceMatched: true },
        { endpoint: "http://10.0.0.10:5212", isLocal: true },
      ],
    },
  });
});
