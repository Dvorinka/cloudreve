import PageHeader, { PageTabQuery } from "../PageHeader.tsx";
import { alpha, Box, Button, Chip, Container, InputAdornment, Paper, Stack, TextField, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { useSearchParams } from "react-router";
import ResponsiveTabs from "../../Common/ResponsiveTabs.tsx";
import DavAccountList from "./DavAccountList.tsx";
import Add from "../../Icons/Add.tsx";
import { useAppDispatch, useAppSelector } from "../../../redux/hooks.ts";
import { loadSiteConfig } from "../../../redux/thunks/site.ts";
import SessionManager from "../../../session";
import Boolset from "../../../util/boolset.ts";
import { GroupPermission } from "../../../api/user.ts";
import AppPromotion from "./AppPromotion.tsx";
import DesktopAppPromotion from "./DesktopAppPromotion.tsx";
import PageContainer from "../PageContainer.tsx";
import McpConnect from "./McpConnect.tsx";
import CopyOutlined from "../../Icons/CopyOutlined.tsx";
import Checkmark from "../../Icons/Checkmark.tsx";
import { copyToClipboard } from "../../../util";

export enum DevicePageTab {
  Dav = "dav",
  Mcp = "mcp",
  App = "app",
  DesktopApp = "desktop",
}

interface ServerStatus {
  online: boolean;
  version?: string;
}

const Devices = () => {
  const { t } = useTranslation();
  const dispatch = useAppDispatch();
  const [searchParams, setSearchParams] = useSearchParams();
  const [createAccountDialog, setCreateAccountDialog] = useState(false);
  const [copied, setCopied] = useState(false);
  const [serverStatus, setServerStatus] = useState<ServerStatus | null>(null);
  const appPromotion = useAppSelector((state) => state.siteConfig.app.config?.app_promotion);
  const desktopAppPromotion = useAppSelector((state) => state.siteConfig.app.config?.desktop_app_promotion);

  const permission = SessionManager.currentLoginOrNull()?.user.group?.permission;
  const webDavEnabled = !!permission && new Boolset(permission).enabled(GroupPermission.webdav);
  const tabs = [{ label: t("setting.mcp"), value: DevicePageTab.Mcp }];
  if (webDavEnabled) tabs.unshift({ label: t("setting.webdavAccounts"), value: DevicePageTab.Dav });
  if (appPromotion) tabs.push({ label: t("setting.clients.mobile"), value: DevicePageTab.App });
  if (desktopAppPromotion) tabs.push({ label: t("setting.desktopApp"), value: DevicePageTab.DesktopApp });
  const tab = tabs.find(({ value }) => value === searchParams.get(PageTabQuery))?.value ?? tabs[0].value;
  const serverAddress = window.location.origin;

  useEffect(() => {
    dispatch(loadSiteConfig("app"));
  }, [dispatch]);

  useEffect(() => {
    if (tab !== DevicePageTab.App && tab !== DevicePageTab.DesktopApp) {
      return;
    }
    let active = true;
    fetch("/api/v4/site/ping")
      .then((res) => (res.ok ? res.json() : null))
      .then((payload: { code?: number; data?: string } | null) => {
        if (!active) return;
        if (payload && payload.code === 0 && typeof payload.data === "string") {
          setServerStatus({ online: true, version: payload.data });
        } else {
          setServerStatus({ online: false });
        }
      })
      .catch(() => {
        if (active) setServerStatus({ online: false });
      });
    return () => {
      active = false;
    };
  }, [tab]);

  useEffect(() => {
    if (!copied) return;
    const timer = setTimeout(() => setCopied(false), 2000);
    return () => clearTimeout(timer);
  }, [copied]);

  const handleCopyAddress = () => {
    copyToClipboard(serverAddress);
    setCopied(true);
  };

  return (
    <PageContainer>
      <Container maxWidth="lg">
        <PageHeader
          secondaryAction={
            tab === DevicePageTab.Dav && (
              <Button variant={"contained"} startIcon={<Add />} onClick={() => setCreateAccountDialog(true)}>
                {t("setting.createNewAccount")}
              </Button>
            )
          }
          title={t("application:navbar.connect")}
        />
        <ResponsiveTabs
          value={tab}
          tabs={tabs}
          onChange={(_event, value) =>
            setSearchParams((current) => {
              const next = new URLSearchParams(current);
              next.set(PageTabQuery, value);
              return next;
            })
          }
        />
        {tab === DevicePageTab.Dav && (
          <DavAccountList creatAccountDialog={createAccountDialog} setCreateAccountDialog={setCreateAccountDialog} />
        )}
        {tab === DevicePageTab.Mcp && <McpConnect />}
        {(tab === DevicePageTab.App || tab === DevicePageTab.DesktopApp) && (
          <Stack spacing={3} sx={{ pt: 3 }}>
            <Paper
              variant="outlined"
              sx={{
                p: 2.5,
                borderRadius: 2,
                bgcolor: (theme) => alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.06 : 0.03),
                borderColor: (theme) => alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.24 : 0.16),
              }}
            >
              <Stack spacing={1.5}>
                <Stack
                  direction="row"
                  spacing={1.5}
                  alignItems="center"
                  justifyContent="space-between"
                  flexWrap="wrap"
                  useFlexGap
                >
                  <Box>
                    <Typography variant="subtitle2" fontWeight={600}>
                      {t("setting.clients.serverAddress")}
                    </Typography>
                    <Typography variant="caption" color="text.secondary">
                      {t("setting.clients.serverAddressHint")}
                    </Typography>
                  </Box>
                  <Chip
                    size="small"
                    variant="outlined"
                    icon={
                      <Box
                        component="span"
                        sx={{
                          width: 7,
                          height: 7,
                          borderRadius: "50%",
                          ml: 1,
                          bgcolor: serverStatus?.online ? "success.main" : "text.disabled",
                        }}
                      />
                    }
                    label={
                      serverStatus?.online
                        ? serverStatus.version
                          ? `${t("setting.clients.serverOnline", "Online")} · v${serverStatus.version}`
                          : t("setting.clients.serverOnline", "Online")
                        : t("setting.clients.serverReady", "Ready")
                    }
                    sx={{
                      fontVariantNumeric: "tabular-nums",
                      borderColor: serverStatus?.online ? "success.main" : "divider",
                      color: serverStatus?.online ? "success.main" : "text.secondary",
                    }}
                  />
                </Stack>
                <TextField
                  id="client-server-address"
                  size="small"
                  fullWidth
                  value={serverAddress}
                  aria-label={t("setting.clients.serverAddress")}
                  slotProps={{
                    input: {
                      readOnly: true,
                      sx: {
                        fontFamily: "monospace",
                        bgcolor: "background.paper",
                      },
                      endAdornment: (
                        <InputAdornment position="end">
                          <Button
                            size="small"
                            variant={copied ? "contained" : "text"}
                            color={copied ? "success" : "primary"}
                            startIcon={copied ? <Checkmark /> : <CopyOutlined />}
                            onClick={handleCopyAddress}
                          >
                            {copied ? t("setting.clients.copiedAddress", "Copied") : t("setting.clients.copyAddress")}
                          </Button>
                        </InputAdornment>
                      ),
                    },
                  }}
                />
              </Stack>
            </Paper>
            {tab === DevicePageTab.App ? <AppPromotion /> : <DesktopAppPromotion />}
          </Stack>
        )}
      </Container>
    </PageContainer>
  );
};

export default Devices;
