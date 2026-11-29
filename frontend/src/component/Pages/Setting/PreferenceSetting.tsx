import {
  Box,
  Checkbox,
  Chip,
  Collapse,
  FormControl,
  FormHelperText,
  ListItemText,
  Stack,
  styled,
  ToggleButton,
  ToggleButtonGroup,
  Typography,
  useMediaQuery,
  useTheme,
  Button,
} from "@mui/material";
import i18next from "i18next";
import { useEffect, useMemo, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { sendUpdateUserSetting } from "../../../api/api.ts";
import { GroupPermission, UserSettings as UserSettingsType } from "../../../api/user.ts";
import Boolset from "../../../util/boolset.ts";
import { languages } from "../../../i18n.ts";
import { setPreferredTheme } from "../../../redux/globalStateSlice.ts";
import { useAppDispatch, useAppSelector } from "../../../redux/hooks.ts";
import { ViewersByID } from "../../../redux/siteConfigSlice.ts";
import { clearLocalCustomView } from "../../../redux/thunks/filemanager.ts";
import { selectLanguage } from "../../../redux/thunks/settings.ts";
import { MultipleDownloadOption } from "../../../redux/thunks/download.ts";
import SessionManager, { UserSettings } from "../../../session";
import { refreshTimeZone, timeZone } from "../../../util/datetime.ts";
import {
  DenseAutocomplete,
  DenseFilledTextField,
  DenseSelect,
  SmallFormControlLabel,
} from "../../Common/StyledComponents.tsx";
import { SquareMenuItem } from "../../FileManager/ContextMenu/ContextMenu.tsx";
import { ColorCircle, SelectorBox } from "../../FileManager/FileInfo/ColorCircle/CircleColorSelector.tsx";
import { SwitchPopover } from "../../Frame/NavBar/DarkThemeSwitcher.tsx";
import CheckboxChecked from "../../Icons/CheckboxChecked.tsx";
import FolderArrowRightOutlined from "../../Icons/FolderArrowRightOutlined.tsx";
import RectangleLandscapeSync from "../../Icons/RectangleLandscapeSync.tsx";
import RectangleLandscapeSyncOff from "../../Icons/RectangleLandscapeSyncOff.tsx";
import SettingForm from "./SettingForm.tsx";

export interface PreferenceSettingProps {
  setting: UserSettingsType;
  setSetting: (setting: UserSettingsType) => void;
}

// eslint-disable-next-line @typescript-eslint/no-namespace -- augmenting the global Intl namespace requires declare namespace
declare namespace Intl {
  type Key = "calendar" | "collation" | "currency" | "numberingSystem" | "timeZone" | "unit";

  function supportedValuesOf(input: Key): string[];
}

interface ThemeOption {
  [key: string]: any; // eslint-disable-line @typescript-eslint/no-explicit-any -- theme option passthrough
}

const OutlinedSettingBox = styled(Box)(({ theme }) => ({
  borderRadius: theme.shape.borderRadius,
  padding: theme.spacing(1),
  border: `1px solid ${theme.palette.mode === "light" ? "rgba(0, 0, 0, 0.23)" : "rgba(255, 255, 255, 0.23)"}`,
}));

const PreferenceSetting = ({ setting, setSetting }: PreferenceSettingProps) => {
  const { t } = useTranslation();
  const theme = useTheme();
  const dispatch = useAppDispatch();
  const isMobile = useMediaQuery(theme.breakpoints.down("md"));
  const { themes } = useAppSelector((s) => s.siteConfig.basic.config);

  const [timeZoneValue, setTimeZoneValue] = useState(timeZone);
  const versionMaxRef = useRef<HTMLInputElement>(null);
  const [loading, setLoading] = useState(false);
  const preferredTheme = useAppSelector((state) => state.globalState.preferredTheme);
  const defaultTheme = useAppSelector((state) => state.siteConfig.basic.config.default_theme);
  const [versionRetentionEnabled, setVersionRetentionEnabled] = useState(setting.version_retention_enabled);
  const [versionRetentionMax, setVersionRetentionMax] = useState(setting.version_retention_max);
  const [versionRetentionExts, setVersionRetentionExts] = useState<string[] | undefined>(setting.version_retention_ext);
  const [showSaveButton, setShowSaveButton] = useState(false);
  const [autoExpandTreeView, setAutoExpandTreeView] = useState(
    SessionManager.getWithFallback(UserSettings.TreeViewAutoExpand),
  );
  const [folderClickAction, setFolderClickAction] = useState(
    SessionManager.getWithFallback(UserSettings.FolderClickAction),
  );
  const [archiveMethod, setArchiveMethod] = useState<number | "">(
    SessionManager.get(UserSettings.ArchiveDownloadMethod) ?? "",
  );
  const [trashRetentionDays, setTrashRetentionDays] = useState(Math.round((setting.trash_retention ?? 0) / 86400));

  // Same availability rules as the download picker.
  const archiveMethodOptions = useMemo(() => {
    const opts = [MultipleDownloadOption.StreamSaver];
    if (window.isSecureContext && typeof window.showDirectoryPicker === "function") {
      opts.push(MultipleDownloadOption.Browser);
    }
    const permission = new Boolset(SessionManager.currentUser()?.group?.permission);
    if (permission.enabled(GroupPermission.archive_download)) {
      opts.push(MultipleDownloadOption.Backend);
    }
    return opts;
  }, []);

  const archiveMethodName = (o: MultipleDownloadOption) =>
    o === MultipleDownloadOption.Browser
      ? t("fileManager.browserDownload")
      : o === MultipleDownloadOption.Backend
        ? t("fileManager.serverBatchDownload")
        : t("fileManager.browserBatchDownload");

  const onArchiveMethodChange = (e: { target: { value: unknown } }) => {
    const v = e.target.value as number | "";
    setArchiveMethod(v);
    SessionManager.set(UserSettings.ArchiveDownloadMethod, v === "" ? undefined : v);
  };

  const onTrashRetentionChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const days = Math.max(0, parseInt(e.target.value) || 0);
    setTrashRetentionDays(days);
  };

  const saveTrashRetention = () => {
    const seconds = trashRetentionDays * 86400;
    if (seconds == (setting.trash_retention ?? 0)) {
      return;
    }
    setLoading(true);
    dispatch(sendUpdateUserSetting({ trash_retention: seconds }))
      .then(() => {
        setSetting({ ...setting, trash_retention: seconds });
      })
      .finally(() => {
        setLoading(false);
      });
  };

  const onRetentionCheckChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    setVersionRetentionEnabled(e.target.checked);
    setShowSaveButton(true);
  };

  const onVersionRetentionMaxChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    setVersionRetentionMax(parseInt(e.target.value) ?? 0);
    setShowSaveButton(true);
  };

  const newExtAdded = (_e: React.SyntheticEvent, newValue: string[]) => {
    // Remove start dots in each value if presented
    setVersionRetentionExts(newValue.map((v) => v.replace(/^\./, "")));
    setShowSaveButton(true);
  };

  useEffect(() => {
    setVersionRetentionEnabled(setting.version_retention_enabled);
    setVersionRetentionMax(setting.version_retention_max);
    setVersionRetentionExts(setting.version_retention_ext);
    setTrashRetentionDays(Math.round((setting.trash_retention ?? 0) / 86400));
  }, [setting]);

  const selectTimeZone = (value: string) => {
    setTimeZoneValue(value);
    SessionManager.set(UserSettings.TimeZone, value);
    refreshTimeZone();
  };

  const themeOptions: ThemeOption = useMemo(() => {
    if (themes) {
      return JSON.parse(themes);
    }

    return {};
  }, [themes]);

  const applyTheme = (color: string) => {
    dispatch(setPreferredTheme(color));
    dispatch(
      sendUpdateUserSetting({
        preferred_theme: color,
      }),
    );
  };

  const saveVersionRetention = () => {
    setLoading(true);
    dispatch(
      sendUpdateUserSetting({
        version_retention_enabled: versionRetentionEnabled,
        version_retention_max: versionRetentionMax,
        version_retention_ext: versionRetentionExts,
      }),
    )
      .then(() => {
        setShowSaveButton(false);
        setSetting({
          ...setting,
          version_retention_enabled: versionRetentionEnabled,
          version_retention_max: versionRetentionMax,
          version_retention_ext: versionRetentionExts,
        });
      })
      .finally(() => {
        setLoading(false);
      });
  };

  const onDisableViewSyncChange = (_: React.MouseEvent<HTMLElement>, enabled: boolean) => {
    setSetting({ ...setting, disable_view_sync: !enabled });
    setLoading(true);
    dispatch(
      sendUpdateUserSetting({
        disable_view_sync: !enabled,
      }),
    )
      .then(() => {
        const user = SessionManager.currentLoginOrNull();
        if (user?.user) {
          SessionManager.updateUserIfExist({
            ...user?.user,
            disable_view_sync: !enabled,
          });
        }
        clearLocalCustomView();
        setLoading(false);
      })
      .finally(() => {
        setLoading(false);
      });
  };

  const onAutoExpandTreeViewChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    setAutoExpandTreeView(e.target.checked);
    SessionManager.set(UserSettings.TreeViewAutoExpand, e.target.checked);
  };

  const onFolderClickActionChange = (_e: React.MouseEvent<HTMLElement>, value: string | null) => {
    if (value) {
      setFolderClickAction(value);
      SessionManager.set(UserSettings.FolderClickAction, value);
    }
  };

  const preferredViewerEntries = useMemo(
    () => Object.entries(setting.preferred_viewers ?? {}),
    [setting.preferred_viewers],
  );

  const removePreferredViewer = (ext: string) => {
    const next = { ...(setting.preferred_viewers ?? {}) };
    delete next[ext];
    setSetting({ ...setting, preferred_viewers: next });
    setLoading(true);
    dispatch(sendUpdateUserSetting({ preferred_viewers: next }))
      .then(() => {
        const session = SessionManager.currentLoginOrNull();
        if (session?.user) {
          SessionManager.updateUserIfExist({ ...session.user, preferred_viewers: next });
        }
        SessionManager.set(UserSettings.OpenWithPrefix + ext, undefined);
      })
      .finally(() => setLoading(false));
  };

  const preferredShareViewerEntries = useMemo(
    () => Object.entries(setting.preferred_share_viewers ?? {}),
    [setting.preferred_share_viewers],
  );

  const removePreferredShareViewer = (ext: string) => {
    const next = { ...(setting.preferred_share_viewers ?? {}) };
    delete next[ext];
    setSetting({ ...setting, preferred_share_viewers: next });
    setLoading(true);
    dispatch(sendUpdateUserSetting({ preferred_share_viewers: next }))
      .then(() => {
        const session = SessionManager.currentLoginOrNull();
        if (session?.user) {
          SessionManager.updateUserIfExist({ ...session.user, preferred_share_viewers: next });
        }
        SessionManager.set(UserSettings.ShareOpenWithPrefix + ext, undefined);
      })
      .finally(() => setLoading(false));
  };

  const saveExplorerDefaults = (patch: {
    explorer_order?: string;
    explorer_order_direction?: string;
    explorer_layout?: string;
    explorer_page_size?: number;
  }) => {
    setSetting({ ...setting, ...patch });
    setLoading(true);
    dispatch(sendUpdateUserSetting(patch)).finally(() => setLoading(false));
  };

  return (
    <Stack spacing={3}>
      <SettingForm title={t("setting.language")} lgWidth={3}>
        <FormControl fullWidth>
          <DenseSelect value={i18next.language} onChange={(e) => dispatch(selectLanguage(e.target.value as string))}>
            {languages.map((l) => (
              <SquareMenuItem key={l.code} value={l.code}>
                <ListItemText
                  slotProps={{
                    primary: { variant: "body2" },
                  }}
                >
                  {l.displayName}
                </ListItemText>
              </SquareMenuItem>
            ))}
          </DenseSelect>
          <FormHelperText>{t("setting.languageDes")}</FormHelperText>
        </FormControl>
      </SettingForm>
      <SettingForm title={t("setting.timeZone")} lgWidth={4}>
        <FormControl fullWidth>
          <DenseSelect value={timeZoneValue} onChange={(e) => selectTimeZone(e.target.value as string)}>
            {Intl.supportedValuesOf("timeZone").map((v) => (
              <SquareMenuItem key={v} value={v}>
                <ListItemText
                  slotProps={{
                    primary: { variant: "body2" },
                  }}
                >
                  {v}
                </ListItemText>
              </SquareMenuItem>
            ))}
          </DenseSelect>
          <FormHelperText>{t("setting.timezoneDes")}</FormHelperText>
        </FormControl>
      </SettingForm>
      <SettingForm title={t("setting.darkMode")} lgWidth={12}>
        <SwitchPopover />
      </SettingForm>
      <SettingForm title={t("setting.themeColor")} lgWidth={12}>
        <SelectorBox sx={{ gap: 1 }}>
          {Object.keys(themeOptions)
            .filter((color) => !themeOptions[color]?.hidden)
            .map((color) => (
              <ColorCircle
                key={color}
                size={30}
                color={color}
                onClick={() => applyTheme(color)}
                selected={(preferredTheme && preferredTheme == color) || (!preferredTheme && defaultTheme == color)}
              />
            ))}
        </SelectorBox>
      </SettingForm>
      <SettingForm title={t("setting.versionRetention")}>
        <OutlinedSettingBox sx={{ py: 0.5 }}>
          <Box
            sx={{
              pl: 1,
              display: "flex",
              flexDirection: isMobile ? "column" : "row",
              alignItems: isMobile ? "flex-start" : "center",
            }}
          >
            <SmallFormControlLabel
              control={<Checkbox size="small" checked={versionRetentionEnabled} onChange={onRetentionCheckChange} />}
              label={t("application:setting.enableVersionRetention")}
            />
            <Typography variant={"caption"} color={"text.secondary"}>
              {t("application:setting.enableVersionRetentionDes")}
            </Typography>
          </Box>
          <Stack spacing={1} sx={{ mb: versionRetentionEnabled || showSaveButton ? 0.5 : 0 }}>
            <Collapse in={versionRetentionEnabled} unmountOnExit>
              <Stack
                sx={{
                  mt: 1,
                }}
                spacing={1}
              >
                <DenseAutocomplete
                  multiple
                  options={[]}
                  value={versionRetentionExts ?? []}
                  autoSelect
                  freeSolo
                  onChange={newExtAdded}
                  renderTags={(value: readonly string[], getTagProps) =>
                    value.map((option: string, index: number) => {
                      const { key, ...tagProps } = getTagProps({ index });
                      return <Chip variant="outlined" label={option} key={key} size={"small"} {...tagProps} />;
                    })
                  }
                  renderInput={(params) => (
                    <DenseFilledTextField
                      label={t("setting.versionRetentionEnabledExt")}
                      {...params}
                      sx={{
                        "& .MuiInputBase-root": {},
                        "& .MuiInputBase-root.MuiOutlinedInput-root": {
                          paddingTop: theme.spacing(0.6),
                          paddingBottom: theme.spacing(0.6),
                        },
                        mt: 0,
                      }}
                      helperText={t("application:setting.versionRetentionEnabledExtDes")}
                      margin="dense"
                      type="text"
                      fullWidth
                    />
                  )}
                />
                <Box>
                  <DenseFilledTextField
                    onChange={onVersionRetentionMaxChange}
                    value={versionRetentionMax}
                    required
                    inputProps={{
                      type: "number",
                      step: 1,
                      min: 0,
                    }}
                    helperText={t("setting.versionRetentionMax")}
                    inputRef={versionMaxRef}
                  />
                </Box>
              </Stack>
            </Collapse>
            <Collapse in={showSaveButton} unmountOnExit>
              <Button variant={"contained"} loading={loading} onClick={saveVersionRetention}>
                <span>{t("fileManager.save")}</span>
              </Button>
            </Collapse>
          </Stack>
        </OutlinedSettingBox>
      </SettingForm>
      <SettingForm title={t("setting.trashRetention")} lgWidth={12}>
        <DenseFilledTextField
          type="number"
          value={trashRetentionDays}
          onChange={onTrashRetentionChange}
          onBlur={saveTrashRetention}
          inputProps={{ min: 0, step: 1 }}
          helperText={t("setting.trashRetentionDes")}
        />
      </SettingForm>
      <SettingForm title={t("setting.defaultExplorerOrder", { defaultValue: "Default sort" })} lgWidth={6}>
        <FormControl fullWidth>
          <DenseSelect
            value={setting.explorer_order ?? ""}
            disabled={loading}
            onChange={(e) => saveExplorerDefaults({ explorer_order: e.target.value as string })}
          >
            <SquareMenuItem value="">
              <ListItemText slotProps={{ primary: { variant: "body2" } }}>
                {t("setting.inheritSiteDefault", { defaultValue: "Inherit site default" })}
              </ListItemText>
            </SquareMenuItem>
            {[
              ["name", t("setting.orderName", { defaultValue: "Name" })],
              ["size", t("setting.orderSize", { defaultValue: "Size" })],
              ["updated_at", t("setting.orderUpdatedAt", { defaultValue: "Modified time" })],
              ["created_at", t("setting.orderCreatedAt", { defaultValue: "Created time" })],
            ].map(([value, label]) => (
              <SquareMenuItem key={value} value={value}>
                <ListItemText slotProps={{ primary: { variant: "body2" } }}>{label}</ListItemText>
              </SquareMenuItem>
            ))}
          </DenseSelect>
          <FormHelperText>
            {t("setting.defaultExplorerOrderDes", {
              defaultValue: "Used for file and share listings unless a folder has its own view.",
            })}
          </FormHelperText>
        </FormControl>
      </SettingForm>
      <SettingForm title={t("setting.defaultExplorerDirection", { defaultValue: "Sort direction" })} lgWidth={6}>
        <FormControl fullWidth>
          <DenseSelect
            value={setting.explorer_order_direction ?? ""}
            disabled={loading}
            onChange={(e) => saveExplorerDefaults({ explorer_order_direction: e.target.value as string })}
          >
            <SquareMenuItem value="">
              <ListItemText slotProps={{ primary: { variant: "body2" } }}>
                {t("setting.inheritSiteDefault", { defaultValue: "Inherit site default" })}
              </ListItemText>
            </SquareMenuItem>
            <SquareMenuItem value="asc">
              <ListItemText slotProps={{ primary: { variant: "body2" } }}>
                {t("setting.ascending", { defaultValue: "Ascending" })}
              </ListItemText>
            </SquareMenuItem>
            <SquareMenuItem value="desc">
              <ListItemText slotProps={{ primary: { variant: "body2" } }}>
                {t("setting.descending", { defaultValue: "Descending" })}
              </ListItemText>
            </SquareMenuItem>
          </DenseSelect>
        </FormControl>
      </SettingForm>
      <SettingForm title={t("setting.defaultExplorerLayout", { defaultValue: "Default layout" })} lgWidth={6}>
        <FormControl fullWidth>
          <DenseSelect
            value={setting.explorer_layout ?? ""}
            disabled={loading}
            onChange={(e) => saveExplorerDefaults({ explorer_layout: e.target.value as string })}
          >
            <SquareMenuItem value="">
              <ListItemText slotProps={{ primary: { variant: "body2" } }}>
                {t("setting.inheritSiteDefault", { defaultValue: "Inherit site default" })}
              </ListItemText>
            </SquareMenuItem>
            {[
              ["grid", t("setting.layoutGrid", { defaultValue: "Grid" })],
              ["list", t("setting.layoutList", { defaultValue: "List" })],
              ["gallery", t("setting.layoutGallery", { defaultValue: "Gallery" })],
            ].map(([value, label]) => (
              <SquareMenuItem key={value} value={value}>
                <ListItemText slotProps={{ primary: { variant: "body2" } }}>{label}</ListItemText>
              </SquareMenuItem>
            ))}
          </DenseSelect>
        </FormControl>
      </SettingForm>
      <SettingForm title={t("setting.defaultExplorerPageSize", { defaultValue: "Default page size" })} lgWidth={6}>
        <DenseFilledTextField
          type="number"
          value={setting.explorer_page_size ?? 0}
          disabled={loading}
          inputProps={{ min: 0, max: 1000, step: 1 }}
          helperText={t("setting.defaultExplorerPageSizeDes", {
            defaultValue: "0 inherits the site default. Accepted range: 50–1000.",
          })}
          onBlur={(e) => {
            const value = Math.max(0, Math.min(1000, parseInt(e.target.value) || 0));
            if (value !== (setting.explorer_page_size ?? 0)) {
              saveExplorerDefaults({ explorer_page_size: value });
            }
          }}
          onChange={(e) => setSetting({ ...setting, explorer_page_size: parseInt(e.target.value) || 0 })}
        />
      </SettingForm>
      <SettingForm title={t("setting.syncView")} lgWidth={12}>
        <ToggleButtonGroup
          color="primary"
          value={!setting.disable_view_sync}
          exclusive
          disabled={loading}
          onChange={onDisableViewSyncChange}
          size={"small"}
          aria-label="Platform"
        >
          <ToggleButton value={true}>
            <RectangleLandscapeSync fontSize="small" sx={{ mr: 1 }} />
            {t("setting.syncViewOn")}
          </ToggleButton>
          <ToggleButton value={false}>
            <RectangleLandscapeSyncOff fontSize="small" sx={{ mr: 1 }} />
            {t("setting.syncViewOff")}
          </ToggleButton>
        </ToggleButtonGroup>
        <FormHelperText>{t("setting.syncViewDes")}</FormHelperText>
      </SettingForm>
      <SettingForm title={t("setting.treeView")} lgWidth={12}>
        <SmallFormControlLabel
          control={<Checkbox size="small" checked={autoExpandTreeView} onChange={onAutoExpandTreeViewChange} />}
          label={t("application:setting.autoExpandTreeView")}
        />
        <FormHelperText>{t("setting.autoExpandTreeViewDes")}</FormHelperText>
      </SettingForm>
      <SettingForm title={t("setting.folderClickAction")} lgWidth={12}>
        <ToggleButtonGroup
          color="primary"
          value={folderClickAction}
          exclusive
          onChange={onFolderClickActionChange}
          size={"small"}
          aria-label="Folder click action"
        >
          <ToggleButton value={"open"}>
            <FolderArrowRightOutlined fontSize="small" sx={{ mr: 1 }} />
            {t("setting.folderClickOpen")}
          </ToggleButton>
          <ToggleButton value={"select"}>
            <CheckboxChecked fontSize="small" sx={{ mr: 1 }} />
            {t("setting.folderClickSelect")}
          </ToggleButton>
        </ToggleButtonGroup>
        <FormHelperText>{t("setting.folderClickActionDes")}</FormHelperText>
      </SettingForm>
      <SettingForm title={t("setting.archiveDownloadMethod")} lgWidth={6}>
        <FormControl fullWidth>
          <DenseSelect value={archiveMethod} onChange={onArchiveMethodChange}>
            <SquareMenuItem value="">
              <ListItemText slotProps={{ primary: { variant: "body2" } }}>
                {t("setting.archiveDownloadAsk")}
              </ListItemText>
            </SquareMenuItem>
            {archiveMethodOptions.map((o) => (
              <SquareMenuItem key={o} value={o}>
                <ListItemText slotProps={{ primary: { variant: "body2" } }}>{archiveMethodName(o)}</ListItemText>
              </SquareMenuItem>
            ))}
          </DenseSelect>
          <FormHelperText>{t("setting.archiveDownloadMethodDes")}</FormHelperText>
        </FormControl>
      </SettingForm>
      <SettingForm title={t("setting.preferredViewers")} lgWidth={12}>
        <Box>
          {preferredViewerEntries.length == 0 && <FormHelperText>{t("setting.preferredViewersEmpty")}</FormHelperText>}
          <Stack direction="row" spacing={1} sx={{ flexWrap: "wrap", gap: 1 }}>
            {preferredViewerEntries.map(([ext, viewerId]) => (
              <Chip
                key={ext}
                size="small"
                label={`.${ext} → ${ViewersByID[viewerId] ? t(ViewersByID[viewerId].display_name) : viewerId}`}
                onDelete={() => removePreferredViewer(ext)}
                disabled={loading}
              />
            ))}
          </Stack>
          <FormHelperText>{t("setting.preferredViewersDes")}</FormHelperText>
        </Box>
      </SettingForm>
      <SettingForm title={t("setting.preferredShareViewers", { defaultValue: "Share page apps" })} lgWidth={12}>
        <Box>
          {preferredShareViewerEntries.length == 0 && (
            <FormHelperText>
              {t("setting.preferredShareViewersEmpty", { defaultValue: "No share-specific default apps yet." })}
            </FormHelperText>
          )}
          <Stack direction="row" spacing={1} sx={{ flexWrap: "wrap", gap: 1 }}>
            {preferredShareViewerEntries.map(([ext, viewerId]) => (
              <Chip
                key={ext}
                size="small"
                label={`.${ext} → ${ViewersByID[viewerId] ? t(ViewersByID[viewerId].display_name) : viewerId}`}
                onDelete={() => removePreferredShareViewer(ext)}
                disabled={loading}
              />
            ))}
          </Stack>
          <FormHelperText>
            {t("setting.preferredShareViewersDes", {
              defaultValue:
                "Chosen with “Always” while opening a file from a share link. These override the general default apps on share pages.",
            })}
          </FormHelperText>
        </Box>
      </SettingForm>
    </Stack>
  );
};

export default PreferenceSetting;
