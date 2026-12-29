export type RoutingMode = "auto" | "prefer_local" | "public_only";

export interface DriveConfig {
  id: string;
  name: string;
  instance_url: string;
  sync_path: string;
  icon_path?: string;
  alternate_urls?: string[];
  routing_mode?: RoutingMode;
  accent_color?: string | null;
  active_endpoint?: string | null;
  route_kind?: "lan" | "public" | string;
  active_rtt_ms?: number | null;
}

export interface TaskProgress {
  task_id: string;
  kind: "Upload" | "Download";
  local_path: string;
  progress: number;
  processed_bytes?: number;
  total_bytes?: number;
  speed_bytes_per_sec: number;
  eta_seconds?: number;
}

export interface TaskRecord {
  id: string;
  drive_id: string;
  task_type: string;
  local_path: string;
  status: "Pending" | "Running" | "Completed" | "Failed" | "Cancelled";
  progress: number;
  total_bytes: number;
  processed_bytes: number;
  error?: string;
  created_at: number;
  updated_at: number;
}

export interface TaskWithProgress extends TaskRecord {
  live_progress?: TaskProgress;
}

export interface PendingConflict {
  id: number;
  drive_id: string;
  local_path: string;
  is_folder: boolean;
  conflict_state: string;
  updated_at: number;
  size: number;
  local_exists: boolean;
  local_size?: number;
  local_updated_at?: number;
  conflict_copies: string[];
}

export interface StatusSummary {
  drives: DriveConfig[];
  active_tasks: TaskWithProgress[];
  finished_tasks: TaskRecord[];
  pending_conflicts: PendingConflict[];
}

export interface FileIconResponse {
  data: string; // Base64 encoded RGBA pixel data
  width: number;
  height: number;
}
