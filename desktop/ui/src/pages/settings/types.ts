export type RoutingMode = "auto" | "prefer_local" | "public_only";

export interface DriveInfo {
  id: string;
  name: string;
  instance_url: string;
  sync_path: string;
  icon_path?: string;
  raw_icon_path?: string;
  enabled: boolean;
  user_id: string;
  remote_path: string;
  sync_mode?: "full" | "on_demand";
  status: DriveStatus;
  error?: string | null;
  capacity?: CapacitySummary;
  alternate_urls?: string[];
  routing_mode?: RoutingMode;
  accent_color?: string | null;
  active_endpoint?: string | null;
  route_kind?: "lan" | "public" | string;
  active_rtt_ms?: number | null;
}

export interface EndpointProbeResult {
  url: string;
  is_local: boolean;
  reachable: boolean;
  rtt_ms?: number | null;
  instance_id: string;
  instance_matched: boolean;
  site_title?: string;
  throughput_bps?: number | null;
  error?: string | null;
}

export interface RouteState {
  primary_url: string;
  active_url: string;
  is_local_active: boolean;
  active_rtt_ms?: number | null;
  active_throughput_bps?: number | null;
  probes: EndpointProbeResult[];
  last_probed_at: number;
  last_switched_at: number;
  probing: boolean;
  pinned_instance_id?: string | null;
}

export interface PlatformHelperStatus {
  name: string;
  installed: boolean;
  detail: string;
}

export interface PlatformIntegrationStatus {
  os: string;
  on_demand_backend: string;
  on_demand_available: boolean;
  on_demand_detail: string;
  helpers: PlatformHelperStatus[];
}

export type DriveStatus = "active" | "event_push_lost" | "shell_integration_degraded" | "credential_expired" | "failed";

export interface CapacitySummary {
  total: number;
  used: number;
  label: string;
}
