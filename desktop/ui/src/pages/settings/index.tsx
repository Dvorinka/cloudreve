import { alpha, Box, List, ListItemButton, ListItemIcon, ListItemText, Typography } from "@mui/material";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import CloudreveLogo from "../../common/CloudreveLogo";
import DrivesSection from "./DrivesSection";
import GeneralSection from "./GeneralSection";
import AboutSection from "./AboutSection";
import HardDrive from "../../common/icons/HardDrive";
import { default as SettingsIcon } from "../../common/icons/Settings";
import Info from "../../common/icons/Info";

type SettingsSection = "drives" | "general" | "about";

export default function Settings() {
  const { t } = useTranslation();
  const [activeSection, setActiveSection] = useState<SettingsSection>("drives");

  const sections = [
    {
      id: "drives" as const,
      icon: <HardDrive />,
      label: t("settings.drives"),
      subtitle: t("settings.drivesSubtitle", "Manage connected servers, sync modes, and OS file manager integration."),
    },
    {
      id: "general" as const,
      icon: <SettingsIcon />,
      label: t("settings.general"),
      subtitle: t("settings.generalSubtitle", "Launch behavior, notifications, language, and diagnostic logging."),
    },
    {
      id: "about" as const,
      icon: <Info />,
      label: t("settings.about"),
      subtitle: t("settings.aboutSubtitle", "Version information, updates, and project links."),
    },
  ];
  const current = sections.find((s) => s.id === activeSection) ?? sections[0];

  const renderContent = () => {
    switch (activeSection) {
      case "drives":
        return <DrivesSection />;
      case "general":
        return <GeneralSection />;
      case "about":
        return <AboutSection />;
      default:
        return <DrivesSection />;
    }
  };

  return (
    <Box
      sx={{
        height: "100vh",
        display: "flex",
        bgcolor: "background.paper",
        overflow: "hidden",
      }}
    >
      {/* Left Navigation */}
      <Box
        sx={{
          width: 200,
          borderRight: 1,
          borderColor: "divider",
          display: "flex",
          flexDirection: "column",
          bgcolor: (theme) =>
            theme.palette.mode === "light"
              ? theme.palette.grey[50]
              : theme.palette.grey[900],
        }}
      >
        {/* Title with drag region */}
        <Box
          data-tauri-drag-region
          sx={{
            px: 2,
            pt: 2,
            pb: 1,
            display: "flex",
            alignItems: "center",
            gap: 1.5,
          }}
        >
          <CloudreveLogo height={24} />
        </Box>

        {/* Navigation Items */}
        <List sx={{ px: 1 }} dense>
          {sections.map((section) => (
            <ListItemButton
              key={section.id}
              selected={activeSection === section.id}
              onClick={() => setActiveSection(section.id)}
              sx={{
                borderRadius: 1.5,
                mb: 0.5,
                "&.Mui-selected": {
                  bgcolor: (theme) => alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.16 : 0.1),
                  color: "primary.main",
                  "& .MuiListItemIcon-root": {
                    color: "primary.main",
                  },
                },
              }}
            >
              <ListItemIcon sx={{ minWidth: 36 }}>{section.icon}</ListItemIcon>
              <ListItemText primary={section.label} />
            </ListItemButton>
          ))}
        </List>
      </Box>

      {/* Main Content */}
      <Box
        sx={{
          flex: 1,
          overflow: "auto",
          display: "flex",
          flexDirection: "column",
        }}
      >
        {/* Drag region for window */}
        <Box data-tauri-drag-region sx={{ height: 24, flexShrink: 0 }} />
        {/* Content */}
        <Box sx={{ flex: 1, overflow: "auto", px: 3, pb: 3, pt: 0.5 }}>
          <Box sx={{ mb: 2.5 }}>
            <Typography variant="h6" fontWeight={600}>
              {current.label}
            </Typography>
            <Typography variant="caption" color="text.secondary">
              {current.subtitle}
            </Typography>
          </Box>
          {renderContent()}
        </Box>
      </Box>
    </Box>
  );
}
