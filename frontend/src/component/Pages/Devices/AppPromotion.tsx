import { alpha, Box, Button, Chip, Paper, Stack, Typography } from "@mui/material";
import { QRCodeSVG } from "qrcode.react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import SessionManager from "../../../session";
import ArrowDown from "../../Icons/ArrowDown.tsx";
import Checkmark from "../../Icons/Checkmark.tsx";

const androidFeatures = [
  { key: "setting.clients.androidFeat1", fallback: "System Files app integration via DocumentsProvider" },
  { key: "setting.clients.androidFeat2", fallback: "Background photo backup and SAF folder sync" },
  { key: "setting.clients.androidFeat3", fallback: "Offline copies with native Android Sharesheet" },
] as const;

const iosFeatures = [
  { key: "setting.clients.iosFeat1", fallback: "Native file browser with inline media preview" },
  { key: "setting.clients.iosFeat2", fallback: "Automatic photo and video backup" },
  { key: "setting.clients.iosFeat3", fallback: "Instant pairing via sign-in QR code" },
] as const;

const AppPromotion = () => {
  const { t } = useTranslation();
  const [showQr, setShowQr] = useState(false);
  const refreshToken = SessionManager.currentLoginOrNull()?.token?.refresh_token;

  return (
    <Box
      sx={{
        display: "grid",
        gridTemplateColumns: { xs: "1fr", md: "repeat(2, minmax(0, 1fr))" },
        gap: 2,
      }}
    >
      <Paper
        variant="outlined"
        sx={{
          p: 2.5,
          borderRadius: 2,
          borderColor: (theme) => alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.35 : 0.25),
          bgcolor: (theme) => alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.05 : 0.025),
        }}
      >
        <Stack spacing={2} alignItems="flex-start">
          <Stack direction="row" spacing={1} alignItems="center" justifyContent="space-between" sx={{ width: "100%" }}>
            <Typography component="h2" variant="h6" fontWeight={600}>
              Android
            </Typography>
            <Chip
              size="small"
              color="primary"
              variant="outlined"
              label={t("setting.clients.forkNative", "Fork-native Android")}
              sx={{ height: 22 }}
            />
          </Stack>
          <Typography color="text.secondary">{t("setting.clients.androidDescription")}</Typography>
          <Stack spacing={0.75}>
            {androidFeatures.map((feat) => (
              <Stack key={feat.key} direction="row" spacing={1} alignItems="flex-start">
                <Checkmark sx={{ fontSize: 16, color: "primary.main", mt: "2px", flexShrink: 0 }} />
                <Typography variant="body2" color="text.secondary">
                  {t(feat.key, feat.fallback)}
                </Typography>
              </Stack>
            ))}
          </Stack>
          <Typography variant="body2">{t("setting.clients.androidSetup")}</Typography>
          <Button
            variant="contained"
            href="https://github.com/Dvorinka/cloudreve/releases/latest"
            target="_blank"
            rel="noopener noreferrer"
            startIcon={<ArrowDown />}
          >
            {t("setting.clients.androidDownload")}
          </Button>
        </Stack>
      </Paper>
      <Paper variant="outlined" sx={{ p: 2.5, borderRadius: 2 }}>
        <Stack spacing={2} alignItems="flex-start">
          <Stack direction="row" spacing={1} alignItems="center" justifyContent="space-between" sx={{ width: "100%" }}>
            <Typography component="h2" variant="h6" fontWeight={600}>
              {t("setting.iOSApp")}
            </Typography>
            <Chip
              size="small"
              variant="outlined"
              label={t("setting.clients.appStoreBadge", "App Store")}
              sx={{ height: 22 }}
            />
          </Stack>
          <Typography color="text.secondary">{t("setting.clients.iosSetup")}</Typography>
          <Stack spacing={0.75}>
            {iosFeatures.map((feat) => (
              <Stack key={feat.key} direction="row" spacing={1} alignItems="flex-start">
                <Checkmark sx={{ fontSize: 16, color: "text.secondary", mt: "2px", flexShrink: 0 }} />
                <Typography variant="body2" color="text.secondary">
                  {t(feat.key, feat.fallback)}
                </Typography>
              </Stack>
            ))}
          </Stack>
          <Stack direction="row" spacing={1} flexWrap="wrap" useFlexGap>
            <Button
              variant="outlined"
              href="https://apps.apple.com/us/app/cloudreve/id1619480823"
              target="_blank"
              rel="noopener noreferrer"
              startIcon={<ArrowDown />}
            >
              {t("setting.clients.appStore")}
            </Button>
            {refreshToken && (
              <Button
                variant="outlined"
                aria-expanded={showQr}
                aria-controls="ios-sign-in-qr"
                onClick={() => setShowQr(!showQr)}
              >
                {t(showQr ? "setting.clients.hideQr" : "setting.clients.showQr")}
              </Button>
            )}
          </Stack>
          {refreshToken && (
            <Stack
              id="ios-sign-in-qr"
              spacing={1}
              alignItems="flex-start"
              hidden={!showQr}
              sx={{ display: showQr ? "flex" : "none" }}
            >
              {showQr && (
                <>
                  <Typography variant="body2" color="text.secondary">
                    {t("setting.clients.qrHint")}
                  </Typography>
                  <Box sx={{ p: 1.5, bgcolor: "#fff", borderRadius: 2, border: 1, borderColor: "divider" }}>
                    <QRCodeSVG
                      title={t("setting.clients.showQr")}
                      marginSize={4}
                      size={180}
                      value={`${window.location.origin}/login?refresh_token=${encodeURIComponent(refreshToken)}`}
                    />
                  </Box>
                </>
              )}
            </Stack>
          )}
        </Stack>
      </Paper>
    </Box>
  );
};

export default AppPromotion;
