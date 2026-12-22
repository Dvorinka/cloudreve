import { alpha, Box, Button, Chip, Paper, Stack, Typography } from "@mui/material";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import ArrowDown from "../../Icons/ArrowDown.tsx";
import Checkmark from "../../Icons/Checkmark.tsx";

type ClientOs = "Windows" | "macOS" | "Linux";

function detectClientOs(): ClientOs | null {
  const nav = navigator as Navigator & { userAgentData?: { platform?: string } };
  const raw = `${nav.userAgentData?.platform ?? ""} ${navigator.userAgent ?? ""}`.toLowerCase();
  if (raw.includes("android") || raw.includes("iphone") || raw.includes("ipad") || raw.includes("ipod")) {
    return null;
  }
  if (raw.includes("win")) return "Windows";
  if (raw.includes("mac")) return "macOS";
  if (raw.includes("linux") || raw.includes("x11")) return "Linux";
  return null;
}

const platforms: {
  name: ClientOs;
  detail: string;
  mode: string;
  modeFallback: string;
  features: { key: string; fallback: string }[];
}[] = [
  {
    name: "Windows",
    detail: "setting.clients.windows",
    mode: "setting.clients.windowsMode",
    modeFallback: "CFAPI On-Demand",
    features: [
      { key: "setting.clients.winFeat1", fallback: "Online-only placeholders in File Explorer" },
      { key: "setting.clients.winFeat2", fallback: "Share, preview, and resolve conflicts from context menu" },
      { key: "setting.clients.winFeat3", fallback: "Real-time sync with progress and status badges" },
    ],
  },
  {
    name: "macOS",
    detail: "setting.clients.macos",
    mode: "setting.clients.macosMode",
    modeFallback: "Full Sync + Finder",
    features: [
      { key: "setting.clients.macFeat1", fallback: "Mirror selected folders for full offline access" },
      { key: "setting.clients.macFeat2", fallback: "Finder Quick Actions for share links and previews" },
      { key: "setting.clients.macFeat3", fallback: "Background updates with native notifications" },
    ],
  },
  {
    name: "Linux",
    detail: "setting.clients.linux",
    mode: "setting.clients.linuxMode",
    modeFallback: "FUSE On-Demand + Full Sync",
    features: [
      { key: "setting.clients.linuxFeat1", fallback: "Choose FUSE on-demand mount or full local mirror" },
      { key: "setting.clients.linuxFeat2", fallback: "Optional Nautilus and Dolphin share/preview actions" },
      { key: "setting.clients.linuxFeat3", fallback: "AppImage and deb packages with URL handler" },
    ],
  },
];

const setupSteps = [
  { step: "1", key: "setting.clients.stepDownload", fallback: "Download & install the package for your OS" },
  { step: "2", key: "setting.clients.stepCopy", fallback: "Copy the server address shown above" },
  { step: "3", key: "setting.clients.stepSignIn", fallback: "Sign in via browser or email and pick a local folder" },
] as const;

const DesktopAppPromotion = () => {
  const { t } = useTranslation();
  const detectedOs = useMemo(() => detectClientOs(), []);

  return (
    <Stack spacing={3} alignItems="flex-start">
      <Box>
        <Typography component="h2" variant="h5" fontWeight={600} gutterBottom>
          {t("setting.desktopApp")}
        </Typography>
        <Typography color="text.secondary">{t("setting.desktopAppDescription")}</Typography>
      </Box>
      <Box
        sx={{
          display: "grid",
          gridTemplateColumns: { xs: "1fr", md: "repeat(3, minmax(0, 1fr))" },
          gap: 2,
          width: "100%",
        }}
      >
        {platforms.map(({ name, detail, mode, modeFallback, features }) => {
          const isCurrent = detectedOs === name;
          return (
            <Paper
              key={name}
              variant="outlined"
              sx={{
                p: 2.5,
                borderRadius: 2,
                display: "flex",
                flexDirection: "column",
                gap: 1.5,
                borderColor: isCurrent ? "primary.main" : "divider",
                bgcolor: (theme) =>
                  isCurrent
                    ? alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.08 : 0.04)
                    : "background.paper",
              }}
            >
              <Stack direction="row" spacing={1} alignItems="center" justifyContent="space-between">
                <Typography component="h3" variant="subtitle1" fontWeight={600}>
                  {name}
                </Typography>
                {isCurrent && (
                  <Chip
                    size="small"
                    color="primary"
                    label={t("setting.clients.thisDevice", "This device")}
                    sx={{ height: 22, fontWeight: 500 }}
                  />
                )}
              </Stack>
              <Chip
                size="small"
                variant="outlined"
                label={t(mode, modeFallback)}
                sx={{ width: "fit-content", height: 22, fontSize: "0.75rem" }}
              />
              <Typography variant="body2" color="text.secondary">
                {t(detail)}
              </Typography>
              <Stack spacing={0.75} sx={{ mt: 0.5 }}>
                {features.map((feat) => (
                  <Stack key={feat.key} direction="row" spacing={1} alignItems="flex-start">
                    <Checkmark sx={{ fontSize: 16, color: "primary.main", mt: "2px", flexShrink: 0 }} />
                    <Typography variant="caption" color="text.secondary" sx={{ lineHeight: 1.45 }}>
                      {t(feat.key, feat.fallback)}
                    </Typography>
                  </Stack>
                ))}
              </Stack>
            </Paper>
          );
        })}
      </Box>
      <Paper
        variant="outlined"
        sx={{
          p: 2,
          width: "100%",
          borderRadius: 2,
          bgcolor: (theme) => (theme.palette.mode === "dark" ? alpha("#fff", 0.02) : alpha("#000", 0.015)),
        }}
      >
        <Typography variant="caption" fontWeight={600} color="text.secondary" sx={{ display: "block", mb: 1.25 }}>
          {t("setting.clients.quickSetup", "QUICK SETUP")}
        </Typography>
        <Box
          sx={{
            display: "grid",
            gridTemplateColumns: { xs: "1fr", md: "repeat(3, minmax(0, 1fr))" },
            gap: 2,
          }}
        >
          {setupSteps.map(({ step, key, fallback }) => (
            <Stack key={step} direction="row" spacing={1.25} alignItems="center">
              <Box
                sx={{
                  width: 24,
                  height: 24,
                  borderRadius: "50%",
                  flexShrink: 0,
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  fontSize: "0.75rem",
                  fontWeight: 700,
                  bgcolor: (theme) => alpha(theme.palette.primary.main, 0.14),
                  color: "primary.main",
                }}
              >
                {step}
              </Box>
              <Typography variant="body2" color="text.secondary">
                {t(key, fallback)}
              </Typography>
            </Stack>
          ))}
        </Box>
      </Paper>
      <Button
        variant="contained"
        href="https://github.com/Dvorinka/cloudreve/releases/latest"
        target="_blank"
        rel="noopener noreferrer"
        startIcon={<ArrowDown />}
      >
        {t("setting.clients.desktopDownloads")}
      </Button>
    </Stack>
  );
};

export default DesktopAppPromotion;
