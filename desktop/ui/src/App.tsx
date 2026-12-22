import { lazy, Suspense, useMemo } from "react";
import {
  ThemeProvider,
  CssBaseline,
  Box,
  CircularProgress,
  useMediaQuery,
} from "@mui/material";
import { Routes, Route, HashRouter } from "react-router-dom";
import "@fontsource/roboto/300.css";
import "@fontsource/roboto/400.css";
import "@fontsource/roboto/500.css";
import "@fontsource/roboto/700.css";
import "./i18n";
import { createAppTheme } from "./theme";
import Popup from "./pages/popup";

const AddDrive = lazy(() => import("./pages/AddDrive"));
const Preview = lazy(() => import("./pages/Preview"));
const Settings = lazy(() => import("./pages/settings"));
const Share = lazy(() => import("./pages/Share"));
const Transfers = lazy(() => import("./pages/Transfers"));
const Trash = lazy(() => import("./pages/Trash"));
const Update = lazy(() => import("./pages/Update"));

function LoadingFallback() {
  return (
    <Box
      sx={{
        display: "flex",
        justifyContent: "center",
        alignItems: "center",
        height:"80vh"
      }}
    >
      <CircularProgress size={32} />
    </Box>
  );
}

function App() {
  const prefersDarkMode = useMediaQuery("(prefers-color-scheme: dark)");
  const theme = useMemo(
    () => createAppTheme(prefersDarkMode ? "dark" : "light"),
    [prefersDarkMode]
  );

  return (
    <Suspense fallback={<LoadingFallback />}>
      <ThemeProvider theme={theme}>
        <CssBaseline enableColorScheme />
        <HashRouter>
          <Routes>
            <Route path="/add-drive" element={<AddDrive />} />
            <Route path="/reauthorize/:driveId/:siteUrl/:driveName" element={<AddDrive mode="reauthorize" />} />
            <Route path="/popup" element={<Popup />} />
            <Route path="/settings" element={<Settings />} />
            <Route path="/share" element={<Share />} />
            <Route path="/update" element={<Update />} />
            <Route path="/trash" element={<Trash />} />
            <Route path="/transfers" element={<Transfers />} />
            <Route path="/preview" element={<Preview />} />
          </Routes>
        </HashRouter>
      </ThemeProvider>
    </Suspense>
  );
}

export default App;
