import { Box, Checkbox, Stack, Typography } from "@mui/material";
import { useSnackbar } from "notistack";
import { useCallback, useContext, useState } from "react";
import { useTranslation } from "react-i18next";
import { useAppDispatch } from "../../../../redux/hooks";
import SettingForm from "../../../Pages/Setting/SettingForm";
import { SmallFormControlLabel } from "../../../Common/StyledComponents";
import { SettingSection, SettingSectionContent } from "../../Settings/Settings";
import { SettingContext } from "../../Settings/SettingWrapper";
import DefaultViewerApps from "./DefaultViewerApps";
import FileViewerList from "./FileViewerList";

const ViewerSetting = () => {
  const { t } = useTranslation("dashboard");
  const { formRef, setSettings, values } = useContext(SettingContext);
  const [_loading, _setLoading] = useState(false);
  const _dispatch = useAppDispatch();
  const { enqueueSnackbar: _enqueueSnackbar } = useSnackbar();

  const viewerOnChange = useCallback(
    (s: string) =>
      setSettings({
        file_viewers: s,
      }),
    [],
  );

  const defaultAppsOnChange = useCallback(
    (s: string) =>
      setSettings({
        viewer_default_apps: s,
      }),
    [],
  );

  return (
    <Box component={"form"} ref={formRef} onSubmit={(e) => e.preventDefault()}>
      <Stack spacing={5}>
        <SettingSection>
          <Typography variant="h6" gutterBottom>
            {t("settings.viewerList")}
          </Typography>
          <SettingSectionContent>
            <FileViewerList config={values.file_viewers} onChange={viewerOnChange} />
          </SettingSectionContent>
        </SettingSection>
        <SettingSection>
          <Typography variant="h6" gutterBottom>
            {t("settings.defaultViewerApps")}
          </Typography>
          <Typography variant="body2" color="text.secondary" gutterBottom>
            {t("settings.defaultViewerAppsDes")}
          </Typography>
          <SettingSectionContent>
            <SettingForm lgWidth={5}>
              <DefaultViewerApps
                config={values.viewer_default_apps}
                fileViewers={values.file_viewers}
                onChange={defaultAppsOnChange}
              />
            </SettingForm>
            <SettingForm
              title={t("settings.applyDefaultAppsToShares", { defaultValue: "Use default apps on share pages" })}
              lgWidth={12}
            >
              <SmallFormControlLabel
                control={
                  <Checkbox
                    size="small"
                    checked={
                      values.share_use_default_viewer_mapping === "1" ||
                      values.share_use_default_viewer_mapping === "true"
                    }
                    onChange={(e) => setSettings({ share_use_default_viewer_mapping: e.target.checked ? "1" : "0" })}
                  />
                }
                label={t("settings.applyDefaultAppsToSharesLabel", {
                  defaultValue: "Apply site default apps when visitors open files in shares",
                })}
              />
              <Typography variant="body2" color="text.secondary">
                {t("settings.applyDefaultAppsToSharesDes", {
                  defaultValue: "A signed-in visitor's own share-specific app preference still takes precedence.",
                })}
              </Typography>
            </SettingForm>
          </SettingSectionContent>
        </SettingSection>
      </Stack>
    </Box>
  );
};

export default ViewerSetting;
