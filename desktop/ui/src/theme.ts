import { createTheme } from "@mui/material/styles";
import type { ThemeOptions } from "@mui/material/styles";

export const applyThemeWithOverrides = (themeConfig: ThemeOptions): ThemeOptions => {
  return {
    ...themeConfig,
    shape: {
      ...themeConfig.shape,
      borderRadius: 12,
    },
    components: {
      MuiCssBaseline: {
        styleOverrides: {
          body: {
            overscrollBehavior: "none",
            backgroundColor: themeConfig.palette?.mode === "dark" ? "#121212" : "#fafafa",
          },
          img: {
            userSelect: "none",
            pointerEvents: "none",
            "-webkit-user-drag": "none",
          },
        },
      },
      MuiTypography: {
        styleOverrides: {
          root: {
            userSelect: "none",
          },
        },
      },
      MuiTooltip: {
        defaultProps: {
          enterDelay: 500,
        },
      },
      MuiToggleButton: {
        styleOverrides: {
          root: {
            textTransform: "none",
          },
        },
      },
      MuiButton: {
        styleOverrides: {
          root: {
            textTransform: "none",
          },
        },
        defaultProps: {
          disableElevation: true,
        },
      },
      MuiListItemButton: {
        styleOverrides: {
          root: {
            borderRadius: 12,
          },
        },
      },
      MuiTab: {
        styleOverrides: {
          root: {
            textTransform: "none",
          },
        },
      },
      MuiSkeleton: {
        defaultProps: {
          animation: "wave",
        },
      },
      MuiMenu: {
        styleOverrides: {
          paper: {
            borderRadius: "8px",
          },
          list: {
            padding: "4px 0",
          },
        },
        defaultProps: {
          slotProps: {
            paper: {
              elevation: 3,
            },
          },
        },
      },
      MuiDialogContent: {
        styleOverrides: {
          root: {
            paddingTop: 0,
          },
        },
      },
      MuiMenuItem: {
        styleOverrides: {
          root: {
            borderRadius: "8px",
            margin: "0px 4px",
            paddingLeft: "8px",
            paddingRight: "8px",
          },
        },
      },
      MuiChip: {
        styleOverrides: {
          root: {
            fontWeight: 500,
          },
        },
      },
      MuiLinearProgress: {
        styleOverrides: {
          root: {
            borderRadius: 999,
          },
          bar: {
            borderRadius: 999,
          },
        },
      },
      MuiCard: {
        styleOverrides: {
          root: {
            borderRadius: 12,
          },
        },
      },
      MuiFilledInput: {
        styleOverrides: {
          root: {
            "&::before, &::after": {
              borderBottom: "none",
            },
            "&:hover:not(.Mui-disabled, .Mui-error):before": {
              borderBottom: "none",
            },
            borderRadius: 12,
          },
        },
      },
    },
  };
};

export const createAppTheme = (mode: "light" | "dark" = "light") => {
  const isDark = mode === "dark";
  const themeConfig: ThemeOptions = {
    palette: {
      mode,
      // Explicit surfaces keep text readable in both modes instead of
      // relying on MUI's mode-derived greys, which wash out on dark.
      background: {
        default: isDark ? "#0f1115" : "#f6f8fb",
        paper: isDark ? "#171a21" : "#ffffff",
      },
      divider: isDark ? "rgba(255, 255, 255, 0.09)" : "rgba(15, 23, 42, 0.09)",
      text: {
        primary: isDark ? "#eef1f6" : "#151922",
        secondary: isDark ? "#9aa3b2" : "#5a6475",
      },
      // Cloudreve brand: the icon's azure #056FEE with cyan #02C0FA accents.
      // Dark mode lifts the primary toward the cyan end so buttons keep
      // contrast on the near-black surfaces.
      primary: isDark
        ? { main: "#6fa8ff", light: "#9ecbff", dark: "#056fee", contrastText: "#0a1a33" }
        : { main: "#056fee", light: "#4d8dff", dark: "#0456c4" },
      secondary: isDark
        ? { main: "#38bdf8", contrastText: "#062a3a" }
        : { main: "#0284c7", contrastText: "#ffffff" },
    },
  };

  return createTheme(applyThemeWithOverrides(themeConfig));
};

export const theme = createAppTheme("light");
