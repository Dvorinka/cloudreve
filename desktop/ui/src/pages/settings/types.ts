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
  capacity?: CapacitySummary;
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

export type DriveStatus = "active" | "event_push_lost" | "shell_integration_degraded" | "credential_expired";

export interface CapacitySummary {
  total: number;
  used: number;
  label: string;
}
