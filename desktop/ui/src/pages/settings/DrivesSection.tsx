import {
  alpha,
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Typography,
  LinearProgress,
  CircularProgress,
  Stack,
  TextField,
  Tooltip,
  Link,
  Divider,
  ToggleButton,
  ToggleButtonGroup,
} from "@mui/material";
import {
  FolderOpen as FolderOpenIcon,
  LanguageRounded,
  FolderOpenRounded,
  Add as AddIcon,
  CheckCircleRounded,
  CloudSyncRounded,
  DeleteOutlineRounded,
  RefreshRounded,
  SyncRounded,
  FilterListRounded,
  ExtensionRounded,
} from "@mui/icons-material";
import { useCallback, useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { invoke } from "@tauri-apps/api/core";
import { convertFileSrc } from "@tauri-apps/api/core";
import { openUrl } from "@tauri-apps/plugin-opener";
import type { DriveInfo, PlatformIntegrationStatus, RouteState, RoutingMode } from "./types";
import {  SecondaryButton, SecondaryErrorButton } from "../../common/StyledComponent";
import { ask } from '@tauri-apps/plugin-dialog';

interface DriveInfoResponse {
  id: string;
  name: string;
  instance_url: string;
  sync_path: string;
  icon_path?: string;
  raw_icon_path?: string;
  remote_path: string;
  enabled: boolean;
  user_id: string;
  sync_mode?: string;
  status: string;
  error?: string | null;
  capacity?: {
    total: number;
    used: number;
    label: string;
  };
  alternate_urls?: string[];
  routing_mode?: RoutingMode;
  accent_color?: string | null;
  active_endpoint?: string | null;
  route_kind?: "lan" | "public" | string;
  active_rtt_ms?: number | null;
}

const DRIVE_ACCENTS = [
  "#3b82f6",
  "#10b981",
  "#f59e0b",
  "#ef4444",
  "#8b5cf6",
  "#ec4899",
  "#14b8a6",
  "#64748b",
];

export default function DrivesSection() {
  const { t } = useTranslation();
  const [drives, setDrives] = useState<DriveInfo[]>([]);
  const [platformStatus, setPlatformStatus] = useState<PlatformIntegrationStatus | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const isFetchingRef = useRef(false);
  const [editingDriveId, setEditingDriveId] = useState<string | null>(null);
  const [patternsText, setPatternsText] = useState("");
  const [saving, setSaving] = useState(false);
  const [patternsError, setPatternsError] = useState<string | null>(null);
  const [endpointDriveId, setEndpointDriveId] = useState<string | null>(null);
  const [endpointAlternates, setEndpointAlternates] = useState<string[]>([]);
  const [newAlternateUrl, setNewAlternateUrl] = useState("");
  const [endpointMode, setEndpointMode] = useState<RoutingMode>("auto");
  const [accentColor, setAccentColor] = useState<string | null>(null);
  const [endpointProbe, setEndpointProbe] = useState<RouteState | null>(null);
  const [endpointTesting, setEndpointTesting] = useState(false);
  const [endpointSaving, setEndpointSaving] = useState(false);
  const [endpointError, setEndpointError] = useState<string | null>(null);
  const [reconnectingId, setReconnectingId] = useState<string | null>(null);

  const fetchDrives = useCallback(async () => {
    if (isFetchingRef.current) return;

    isFetchingRef.current = true;
    try {
      const [result, osStatus] = await Promise.all([
        invoke<DriveInfoResponse[]>("get_drives_info"),
        invoke<PlatformIntegrationStatus>("get_platform_integration_status").catch(() => null),
      ]);
      setDrives(
        result.map((drive) => ({
          ...drive,
          sync_mode: drive.sync_mode === "on_demand" ? "on_demand" : "full",
          status: drive.status as DriveInfo["status"],
        }))
      );
      setPlatformStatus(osStatus);
      setError(null);
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    } finally {
      isFetchingRef.current = false;
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    const timer = window.setTimeout(() => {
      void fetchDrives();
    }, 0);
    return () => window.clearTimeout(timer);
  }, [fetchDrives]);

  const handleDelete = async (driveId: string, driveName: string) => {
    const confirmed = await ask(t("settings.deleteDriveConfirm", { name: driveName }), {
      title: t("settings.deleteDrive"),
      kind: "warning",
    });

    if (!confirmed) return;

    try {
      await invoke("remove_drive", { driveId });
      await fetchDrives();
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    }
  };

  const handleReauthorize = async (drive: DriveInfo) => {
    try {
      await invoke("show_reauthorize_window", {
        driveId: drive.id,
        siteUrl: drive.instance_url,
        driveName: drive.name,
      });
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    }
  };

  const handleReconnect = async (drive: DriveInfo) => {
    setReconnectingId(drive.id);
    try {
      await invoke("reconnect_drive", { driveId: drive.id });
      await fetchDrives();
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    } finally {
      setReconnectingId(null);
    }
  };

  const handleOpenFolder = async (path: string) => {
    try {
      await invoke("show_file_in_explorer", { path });
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    }
  };

  const handleOpenSite = async (url: string) => {
    try {
      await openUrl(url);
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    }
  };

  const handleAddDrive = async () => {
    try {
      await invoke("show_add_drive_window");
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    }
  };

  const handleEditIgnorePatterns = async (driveId: string) => {
    try {
      const patterns = await invoke<string[]>("get_ignore_patterns", { driveId });
      setPatternsText(patterns.join("\n"));
      setPatternsError(null);
      setEditingDriveId(driveId);
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    }
  };

  const handleSavePatterns = async () => {
    if (!editingDriveId) return;
    setSaving(true);
    setPatternsError(null);
    try {
      const patterns = patternsText
        .split("\n")
        .map((line) => line.trimEnd())
        .filter((line) => line.length > 0);
      await invoke("set_ignore_patterns", {
        driveId: editingDriveId,
        patterns,
      });
      setEditingDriveId(null);
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      setPatternsError(message);
    } finally {
      setSaving(false);
    }
  };

  const handleCloseDialog = () => {
    setEditingDriveId(null);
    setPatternsText("");
    setPatternsError(null);
    setSaving(false);
  };

  const handleEditEndpoints = (drive: DriveInfo) => {
    setEndpointDriveId(drive.id);
    setEndpointAlternates(drive.alternate_urls ?? []);
    setNewAlternateUrl("");
    setEndpointMode(drive.routing_mode ?? "auto");
    setAccentColor(drive.accent_color ?? null);
    setEndpointProbe(null);
    setEndpointError(null);
  };

  const handleAddAlternate = () => {
    const value = newAlternateUrl.trim();
    if (!value) return;
    if (value !== endpointDrive?.instance_url && !endpointAlternates.includes(value)) {
      setEndpointAlternates([...endpointAlternates, value]);
    }
    setNewAlternateUrl("");
  };

  const handleRemoveAlternate = (url: string) => {
    setEndpointAlternates(endpointAlternates.filter((item) => item !== url));
  };

  const handleTestEndpoints = async () => {
    if (!endpointDrive) return;
    setEndpointTesting(true);
    setEndpointError(null);
    try {
      const result = await invoke<RouteState>("test_drive_endpoints", {
        driveId: endpointDrive.id,
        alternateUrls: endpointAlternates,
        routingMode: endpointMode,
      });
      setEndpointProbe(result);
    } catch (error) {
      setEndpointError(error instanceof Error ? error.message : String(error));
    } finally {
      setEndpointTesting(false);
    }
  };

  const handleSaveEndpoints = async () => {
    if (!endpointDrive) return;
    setEndpointSaving(true);
    setEndpointError(null);
    try {
      await invoke("update_drive_endpoints", {
        driveId: endpointDrive.id,
        primaryUrl: endpointDrive.instance_url,
        alternateUrls: endpointAlternates,
        routingMode: endpointMode,
      });
      await invoke("set_drive_accent", {
        driveId: endpointDrive.id,
        accentColor,
      });
      await fetchDrives();
      setEndpointDriveId(null);
    } catch (error) {
      setEndpointError(error instanceof Error ? error.message : String(error));
    } finally {
      setEndpointSaving(false);
    }
  };

  const handleCloseEndpoints = () => {
    setEndpointDriveId(null);
    setEndpointAlternates([]);
    setNewAlternateUrl("");
    setEndpointProbe(null);
    setEndpointError(null);
    setEndpointTesting(false);
    setEndpointSaving(false);
  };

  const endpointDrive = drives.find((drive) => drive.id === endpointDriveId) ?? null;

  const getRouteLabel = (drive: DriveInfo) => {
    if (drive.route_kind === "lan") {
      return drive.active_rtt_ms != null ? `LAN ${drive.active_rtt_ms}ms` : "LAN";
    }
    return "Public";
  };

  const getStatusColor = (status: DriveInfo["status"]) => {
    switch (status) {
      case "active":
        return "#4caf50"; // green
      case "event_push_lost":
      case "shell_integration_degraded":
        return "#ff9800"; // orange
      case "credential_expired":
      case "failed":
        return "#f44336"; // red
      default:
        return "#9e9e9e"; // grey
    }
  };

  const getFolderName = (path: string) => {
    const parts = path.replace(/\\/g, "/").split("/");
    return parts[parts.length - 1] || path;
  };

  const getStatusLabel = (status: DriveInfo["status"]) => {
    switch (status) {
      case "active":
        return t("settings.driveStatus.active");
      case "event_push_lost":
        return t("settings.driveStatus.eventPushLost");
      case "shell_integration_degraded":
        return t("settings.driveStatus.shellIntegrationDegraded");
      case "credential_expired":
        return t("settings.driveStatus.credentialExpired");
      case "failed":
        return t("settings.driveStatus.failed");
      default:
        return status;
    }
  };

  if (loading) {
    return (
      <Box sx={{ display: "flex", justifyContent: "center", py: 3 }}>
        <CircularProgress size={24} />
      </Box>
    );
  }

  const handleSyncNow = async () => {
    try {
      await invoke("sync_now");
    } catch (error) {
      setError(error instanceof Error ? error.message : String(error));
    }
  };

  return (
    <Box>
      {error && (
        <Alert severity="error" sx={{ mb: 2 }} onClose={() => setError(null)}>
          {error}
        </Alert>
      )}
      {platformStatus && (
        <Card
          variant="outlined"
          sx={{
            mb: 2,
            bgcolor: (theme) => alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.06 : 0.03),
            borderColor: (theme) => alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.24 : 0.16),
          }}
        >
          <CardContent sx={{ py: 1.75, px: 2, "&:last-child": { pb: 1.75 } }}>
            <Stack direction="row" spacing={1} alignItems="center" justifyContent="space-between" flexWrap="wrap" useFlexGap>
              <Stack direction="row" spacing={1} alignItems="center">
                <ExtensionRounded sx={{ fontSize: 18, color: "primary.main" }} />
                <Typography variant="body2" fontWeight={600}>
                  {t("settings.osIntegration", "{{os}} integration", { os: platformStatus.os })}
                </Typography>
              </Stack>
              <Chip
                size="small"
                color={platformStatus.on_demand_available ? "success" : "default"}
                variant="outlined"
                label={
                  platformStatus.on_demand_available
                    ? `${platformStatus.on_demand_backend} ${t("settings.backendReady", "ready")}`
                    : platformStatus.on_demand_backend
                }
                sx={{ height: 22 }}
              />
            </Stack>
            <Typography variant="caption" color="text.secondary" sx={{ display: "block", mt: 0.5, mb: 1.25 }}>
              {platformStatus.on_demand_detail}
            </Typography>
            <Stack direction="row" spacing={0.75} flexWrap="wrap" useFlexGap>
              {platformStatus.helpers.map((helper) => (
                <Tooltip key={helper.name} title={helper.detail}>
                  <Chip
                    size="small"
                    icon={helper.installed ? <CheckCircleRounded sx={{ fontSize: 15 }} /> : undefined}
                    label={`${helper.name}: ${helper.installed ? t("settings.helperInstalled", "Installed") : t("settings.helperOptional", "Optional")}`}
                    color={helper.installed ? "primary" : "default"}
                    variant={helper.installed ? "filled" : "outlined"}
                    sx={{ height: 22, fontSize: "0.72rem" }}
                  />
                </Tooltip>
              ))}
            </Stack>
          </CardContent>
        </Card>
      )}
      {drives.length === 0 ? (
        <Typography variant="body2" color="text.secondary">
          {t("settings.noDrives")}
        </Typography>
      ) : (
        <Stack spacing={2}>
          {drives.map((drive) => {
            const pct =
              drive.capacity && drive.capacity.total > 0
                ? Math.min(100, Math.round((drive.capacity.used / drive.capacity.total) * 100))
                : 0;
            const barColor = pct >= 92 ? "error" : pct >= 80 ? "warning" : "primary";
            const statusColor = getStatusColor(drive.status);
            return (
              <Card key={drive.id} variant="outlined">
                <CardContent sx={{ pb: "16px!important" }}>
                  <Box
                    sx={{
                      display: "flex",
                      alignItems: "flex-start",
                      gap: 2,
                    }}
                  >
                    {/* Drive Icon */}
                    <Box
                      sx={{
                        width: 48,
                        height: 48,
                        borderRadius: 1.5,
                        overflow: "hidden",
                        flexShrink: 0,
                        bgcolor: "action.hover",
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "center",
                      }}
                    >
                      {drive.raw_icon_path ? (
                        <img
                          src={convertFileSrc(drive.raw_icon_path)}
                          alt=""
                          style={{ width: 40, height: 40, objectFit: "contain" }}
                        />
                      ) : (
                        <FolderOpenIcon sx={{ fontSize: 30, color: "text.secondary" }} />
                      )}
                    </Box>

                    {/* Drive Info */}
                    <Box sx={{ flex: 1, minWidth: 0 }}>
                      {/* Name, Sync mode, and Status */}
                      <Box
                        sx={{
                          display: "flex",
                          alignItems: "center",
                          justifyContent: "space-between",
                          flexWrap: "wrap",
                          gap: 1,
                          mb: 0.75,
                        }}
                      >
                        <Stack direction="row" spacing={1} alignItems="center" sx={{ minWidth: 0 }}>
                          {drive.accent_color && (
                            <Box
                              sx={{
                                width: 8,
                                height: 8,
                                borderRadius: "50%",
                                bgcolor: drive.accent_color,
                                flexShrink: 0,
                              }}
                            />
                          )}
                          <Typography variant="body1" fontWeight={600} noWrap>
                            {drive.name}
                          </Typography>
                          <Chip
                            size="small"
                            variant="outlined"
                            label={
                              drive.sync_mode === "on_demand"
                                ? t("settings.modeOnDemand", "On-Demand")
                                : t("settings.modeFull", "Full Sync")
                            }
                            sx={{ height: 20, fontSize: "0.68rem" }}
                          />
                          <Tooltip title={drive.active_endpoint ?? drive.instance_url}>
                            <Chip
                              size="small"
                              variant="outlined"
                              color={drive.route_kind === "lan" ? "primary" : "default"}
                              label={getRouteLabel(drive)}
                              sx={{ height: 20, fontSize: "0.68rem" }}
                            />
                          </Tooltip>
                        </Stack>
                        <Box
                          sx={{
                            display: "inline-flex",
                            alignItems: "center",
                            gap: 0.75,
                            px: 1,
                            py: 0.25,
                            borderRadius: 999,
                            bgcolor: alpha(statusColor, 0.14),
                          }}
                        >
                          <Box
                            sx={{
                              width: 7,
                              height: 7,
                              borderRadius: "50%",
                              bgcolor: statusColor,
                            }}
                          />
                          <Typography variant="caption" fontWeight={600} sx={{ color: statusColor }}>
                            {getStatusLabel(drive.status)}
                          </Typography>
                        </Box>
                      </Box>

                      {/* Site URL */}
                      <Tooltip title={drive.remote_path} placement="bottom-start">
                        <Box
                          sx={{
                            display: "flex",
                            alignItems: "center",
                            gap: 0.75,
                            mb: 0.5,
                          }}
                        >
                          <LanguageRounded
                            sx={{ fontSize: 16, color: "text.secondary" }}
                          />
                          <Link
                            component="button"
                            variant="caption"
                            color="text.secondary"
                            underline="hover"
                            onClick={() => handleOpenSite(drive.instance_url)}
                            sx={{
                              textAlign: "left",
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                              whiteSpace: "nowrap",
                            }}
                          >
                            {drive.instance_url}
                          </Link>
                        </Box>
                      </Tooltip>

                      {/* Folder Path */}
                      <Tooltip title={drive.sync_path} placement="bottom-start">
                        <Box
                          sx={{
                            display: "flex",
                            alignItems: "center",
                            gap: 0.75,
                            mb: 1.25,
                          }}
                        >
                          <FolderOpenRounded
                            sx={{ fontSize: 16, color: "text.secondary" }}
                          />
                          <Link
                            component="button"
                            variant="caption"
                            color="text.secondary"
                            underline="hover"
                            onClick={() => handleOpenFolder(drive.sync_path)}
                            sx={{
                              textAlign: "left",
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                              whiteSpace: "nowrap",
                              fontFamily: "monospace",
                            }}
                          >
                            {getFolderName(drive.sync_path)}
                          </Link>
                        </Box>
                      </Tooltip>

                      {/* Startup Failure */}
                      {drive.error && (
                        <Typography
                          variant="caption"
                          color="error.main"
                          sx={{ display: "block", mb: 1, wordBreak: "break-word" }}
                        >
                          {drive.error}
                        </Typography>
                      )}

                      {/* Storage Usage */}
                      {drive.capacity && (
                        <Box sx={{ mb: 0.5 }}>
                          <Box
                            sx={{
                              display: "flex",
                              justifyContent: "space-between",
                              mb: 0.5,
                            }}
                          >
                            <Typography variant="caption" color="text.secondary">
                              {t("settings.storage")} ({pct}%)
                            </Typography>
                            <Typography variant="caption" color="text.secondary" sx={{ fontVariantNumeric: "tabular-nums" }}>
                              {drive.capacity.label}
                            </Typography>
                          </Box>
                          <LinearProgress
                            variant="determinate"
                            color={barColor}
                            value={pct}
                            sx={{ height: 6 }}
                          />
                        </Box>
                      )}
                    </Box>
                  </Box>

                  {/* Action Footer */}
                  <Divider sx={{ my: 1.75, mx: -2 }} />
                  <Box
                    sx={{
                      display: "flex",
                      alignItems: "center",
                      flexWrap: "wrap",
                      gap: 1,
                    }}
                  >
                    {drive.status === "credential_expired" && (
                      <SecondaryButton
                        size="small"
                        startIcon={<RefreshRounded />}
                        onClick={() => handleReauthorize(drive)}
                      >
                        {t("settings.reauthorize")}
                      </SecondaryButton>
                    )}

                    {drive.status === "event_push_lost" && (
                      <SecondaryButton
                        size="small"
                        startIcon={<SyncRounded />}
                        onClick={() => handleReconnect(drive)}
                        disabled={reconnectingId === drive.id}
                      >
                        {t("settings.reconnect")}
                      </SecondaryButton>
                    )}

                    {drive.status === "failed" && (
                      <SecondaryButton
                        size="small"
                        startIcon={<RefreshRounded />}
                        onClick={() => handleReconnect(drive)}
                        disabled={reconnectingId === drive.id}
                      >
                        {t("settings.retry", "Retry")}
                      </SecondaryButton>
                    )}

                    <SecondaryButton
                      size="small"
                      startIcon={<FolderOpenRounded />}
                      onClick={() => handleOpenFolder(drive.sync_path)}
                    >
                      {t("settings.openFolder", "Open folder")}
                    </SecondaryButton>

                    <SecondaryButton
                      size="small"
                      startIcon={<CloudSyncRounded />}
                      onClick={handleSyncNow}
                    >
                      {t("popup.syncNow", "Sync now")}
                    </SecondaryButton>

                    <SecondaryButton
                      size="small"
                      startIcon={<FilterListRounded />}
                      onClick={() => handleEditIgnorePatterns(drive.id)}
                    >
                      {t("settings.ignorePatterns")}
                    </SecondaryButton>

                    <SecondaryButton
                      size="small"
                      startIcon={<LanguageRounded />}
                      onClick={() => handleEditEndpoints(drive)}
                    >
                      {t("settings.endpointsColor", "Endpoints & color")}
                    </SecondaryButton>

                    <Box sx={{ flex: 1 }} />

                    <SecondaryErrorButton
                      size="small"
                      color="error"
                      startIcon={<DeleteOutlineRounded />}
                      onClick={() => handleDelete(drive.id, drive.name)}
                    >
                      {t("settings.deleteDrive")}
                    </SecondaryErrorButton>
                  </Box>
                </CardContent>
              </Card>
            );
          })}
        </Stack>
      )}

      <SecondaryButton
        startIcon={<AddIcon />}
        onClick={handleAddDrive}
        sx={{ mt: 2 }}
      >
        {t("popup.newDrive")}
      </SecondaryButton>

      <Dialog
        open={editingDriveId !== null}
        onClose={handleCloseDialog}
        maxWidth="sm"
        fullWidth
      >
        <DialogTitle>{t("settings.ignorePatternsTitle")}</DialogTitle>
        <DialogContent>
          <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
            {t("settings.ignorePatternsDescription")}
          </Typography>
          {patternsError && (
            <Alert severity="error" sx={{ mb: 2 }}>
              {t("settings.ignorePatternsError", { message: patternsError })}
            </Alert>
          )}
          <TextField
            multiline
            fullWidth
            rows={8}
            value={patternsText}
            onChange={(e) => setPatternsText(e.target.value)}
            placeholder={t("settings.ignorePatternsPlaceholder")}
            variant="outlined"
            slotProps={{
              input: {
                sx: { fontFamily: "monospace", fontSize: 13 },
              },
            }}
          />
        </DialogContent>
        <DialogActions>
          <Button onClick={handleCloseDialog}>
            {t("settings.cancel")}
          </Button>
          <Button
            onClick={handleSavePatterns}
            disabled={saving}
            variant="contained"
          >
            {t("settings.save")}
          </Button>
        </DialogActions>
      </Dialog>

      <Dialog
        open={endpointDriveId !== null}
        onClose={handleCloseEndpoints}
        maxWidth="sm"
        fullWidth
      >
        <DialogTitle>{t("settings.endpointsColorTitle", "Endpoints & color")}</DialogTitle>
        <DialogContent>
          {endpointError && (
            <Alert severity="error" sx={{ mb: 2 }}>
              {endpointError}
            </Alert>
          )}
          <Typography variant="body2" color="text.secondary" sx={{ mb: 1.5 }}>
            {t(
              "settings.endpointsDescription",
              "Alternate reachable addresses for the same server instance. Alternate hosts are only used after instance_id verification."
            )}
          </Typography>

          <Stack spacing={1} sx={{ mb: 2 }}>
            {endpointAlternates.map((url) => (
              <Stack key={url} direction="row" spacing={1} alignItems="center">
                <TextField
                  size="small"
                  fullWidth
                  value={url}
                  slotProps={{
                    input: {
                      readOnly: true,
                      sx: { fontFamily: "monospace", fontSize: 12 },
                    },
                  }}
                />
                <Button size="small" color="error" onClick={() => handleRemoveAlternate(url)}>
                  {t("settings.remove", "Remove")}
                </Button>
              </Stack>
            ))}
            <Stack direction="row" spacing={1}>
              <TextField
                size="small"
                fullWidth
                placeholder="http://192.168.1.10:5212"
                value={newAlternateUrl}
                onChange={(e) => setNewAlternateUrl(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") {
                    e.preventDefault();
                    handleAddAlternate();
                  }
                }}
                slotProps={{
                  input: {
                    sx: { fontFamily: "monospace", fontSize: 12 },
                  },
                }}
              />
              <Button
                size="small"
                variant="outlined"
                onClick={handleAddAlternate}
                disabled={!newAlternateUrl.trim()}
              >
                {t("settings.add", "Add")}
              </Button>
            </Stack>
          </Stack>

          <Typography
            variant="caption"
            color="text.secondary"
            sx={{ display: "block", mb: 0.75, fontWeight: 600 }}
          >
            {t("settings.routingMode", "Routing mode")}
          </Typography>
          <ToggleButtonGroup
            size="small"
            exclusive
            fullWidth
            value={endpointMode}
            onChange={(_, value: RoutingMode | null) => {
              if (value) setEndpointMode(value);
            }}
            sx={{ mb: 2 }}
          >
            <ToggleButton value="auto">{t("settings.routingAuto", "Auto")}</ToggleButton>
            <ToggleButton value="prefer_local">
              {t("settings.routingPreferLocal", "Prefer local")}
            </ToggleButton>
            <ToggleButton value="public_only">
              {t("settings.routingPublicOnly", "Public only")}
            </ToggleButton>
          </ToggleButtonGroup>

          <Typography
            variant="caption"
            color="text.secondary"
            sx={{ display: "block", mb: 0.75, fontWeight: 600 }}
          >
            {t("settings.accentColor", "Accent color")}
          </Typography>
          <Stack
            direction="row"
            spacing={1}
            alignItems="center"
            flexWrap="wrap"
            useFlexGap
            sx={{ mb: 2 }}
          >
            <Box
              role="button"
              tabIndex={0}
              aria-label="No accent color"
              onClick={() => setAccentColor(null)}
              onKeyDown={(e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  setAccentColor(null);
                }
              }}
              sx={{
                width: 24,
                height: 24,
                borderRadius: "50%",
                border: "1px solid",
                borderColor: accentColor === null ? "primary.main" : "divider",
                display: "flex",
                alignItems: "center",
                justifyContent: "center",
                cursor: "pointer",
                fontSize: 12,
                color: "text.secondary",
              }}
            >
              x
            </Box>
            {DRIVE_ACCENTS.map((color) => (
              <Box
                key={color}
                role="button"
                tabIndex={0}
                aria-label={color}
                onClick={() => setAccentColor(color)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" || e.key === " ") {
                    e.preventDefault();
                    setAccentColor(color);
                  }
                }}
                sx={{
                  width: 24,
                  height: 24,
                  borderRadius: "50%",
                  bgcolor: color,
                  cursor: "pointer",
                  outline: accentColor === color ? "2px solid" : "none",
                  outlineColor: "primary.main",
                  outlineOffset: 1,
                }}
              />
            ))}
          </Stack>

          <Stack direction="row" spacing={1} alignItems="center" sx={{ mb: 1 }}>
            <Button
              size="small"
              variant="outlined"
              onClick={handleTestEndpoints}
              disabled={endpointTesting || endpointDriveId === null}
            >
              {endpointTesting
                ? t("settings.testingRoutes", "Testing...")
                : t("settings.testRoutes", "Test routes")}
            </Button>
            {endpointProbe && (
              <Typography
                variant="caption"
                color="text.secondary"
                sx={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}
              >
                {t("settings.activeRoute", "Active")}: {endpointProbe.active_url}
              </Typography>
            )}
          </Stack>

          {endpointProbe && (
            <Stack spacing={0.75} sx={{ mt: 1 }}>
              {endpointProbe.probes.map((probe) => (
                <Box
                  key={probe.url}
                  sx={{
                    p: 1,
                    borderRadius: 1,
                    border: "1px solid",
                    borderColor: "divider",
                  }}
                >
                  <Stack
                    direction="row"
                    spacing={1}
                    justifyContent="space-between"
                    alignItems="center"
                  >
                    <Typography
                      variant="body2"
                      sx={{
                        fontFamily: "monospace",
                        fontSize: 12,
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                        whiteSpace: "nowrap",
                      }}
                    >
                      {probe.url}
                    </Typography>
                    <Stack direction="row" spacing={0.5} flexShrink={0}>
                      <Chip
                        size="small"
                        variant="outlined"
                        label={probe.is_local ? "LAN" : "Public"}
                        sx={{ height: 18, fontSize: "0.62rem" }}
                      />
                      <Chip
                        size="small"
                        color={probe.reachable ? "success" : "error"}
                        label={
                          probe.reachable
                            ? `${probe.rtt_ms ?? "-"} ms`
                            : t("settings.unreachable", "Unreachable")
                        }
                        sx={{ height: 18, fontSize: "0.62rem" }}
                      />
                      <Chip
                        size="small"
                        color={
                          probe.instance_matched
                            ? "success"
                            : probe.reachable
                              ? "warning"
                              : "default"
                        }
                        label={
                          probe.instance_matched
                            ? t("settings.instanceVerified", "instance_id verified")
                            : probe.reachable
                              ? t("settings.instanceMismatch", "instance_id mismatch")
                              : t("settings.instanceUnverified", "instance_id unverified")
                        }
                        sx={{ height: 18, fontSize: "0.62rem" }}
                      />
                    </Stack>
                  </Stack>
                  {probe.error && (
                    <Typography
                      variant="caption"
                      color="error.main"
                      sx={{ display: "block", mt: 0.25 }}
                    >
                      {probe.error}
                    </Typography>
                  )}
                  {probe.reachable && probe.instance_id && (
                    <Typography
                      variant="caption"
                      color="text.secondary"
                      sx={{ display: "block", mt: 0.25 }}
                    >
                      {probe.site_title ? `${probe.site_title} - ` : ""}
                      instance_id: {probe.instance_id}
                    </Typography>
                  )}
                </Box>
              ))}
            </Stack>
          )}
        </DialogContent>
        <DialogActions>
          <Button onClick={handleCloseEndpoints}>{t("settings.cancel")}</Button>
          <Button
            onClick={handleSaveEndpoints}
            disabled={endpointSaving || endpointDriveId === null}
            variant="contained"
          >
            {t("settings.save")}
          </Button>
        </DialogActions>
      </Dialog>
    </Box>
  );
}
