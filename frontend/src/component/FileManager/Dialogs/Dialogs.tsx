import { lazy, Suspense } from "react";
import DeleteConfirmation from "./DeleteConfirmation.tsx";
import DesktopMountSetup from "./DesktopMountSetup.tsx";
import AggregatedErrorDetail from "../../Dialogs/AggregatedErrorDetail.tsx";
import LockConflictDetails from "./LockConflictDetails.tsx";
import Rename from "./Rename.tsx";
import PathSelection from "./PathSelection.tsx";
import Tags from "./Tags.tsx";
import ChangeIcon from "./ChangeIcon.tsx";
import ShareDialog from "./Share/ShareDialog.tsx";
import VersionControl from "./VersionControl.tsx";
import ManageShares from "./Share/ManageShares.tsx";
import StoragePolicy from "./StoragePolicy.tsx";
import AclDialog from "./Acl/AclDialog.tsx";
import ReportAbuseDialog from "./ReportAbuse/ReportAbuseDialog.tsx";
import AnnouncementDialog from "./AnnouncementDialog.tsx";
import StaleVersionConfirm from "./StaleVersionConfirm.tsx";
import SaveAs from "./SaveAs.tsx";
import OpenWith from "./OpenWith.tsx";
import CreateNew from "./CreateNew.tsx";
import { useAppSelector } from "../../../redux/hooks.ts";
import CreateArchive from "./CreateArchive.tsx";
import ExtractArchive from "./ExtractArchive.tsx";
import CreateRemoteDownload from "./CreateRemoteDownload.tsx";
import AdvanceSearch from "../Search/AdvanceSearch/AdvanceSearch.tsx";
import ColumnSetting from "../Explorer/ListView/ColumnSetting.tsx";
import DirectLinks from "./DirectLinks/DirectLinks.tsx";
import DirectLinksControl from "./DirectLinksControl.tsx";

const Photopea = lazy(() => import("../../Viewers/Photopea/Photopea.tsx"));
const Wopi = lazy(() => import("../../Viewers/Wopi.tsx"));
const ArchivePreview = lazy(() => import("../../Viewers/ArchivePreview/ArchivePreview.tsx"));
const CodeViewer = lazy(() => import("../../Viewers/CodeViewer/CodeViewer.tsx"));
const DrawIOViewer = lazy(() => import("../../Viewers/DrawIO/DrawIOViewer.tsx"));
const MarkdownViewer = lazy(() => import("../../Viewers/MarkdownEditor/MarkdownViewer.tsx"));
const VideoViewer = lazy(() => import("../../Viewers/Video/VideoViewer.tsx"));
const PdfViewer = lazy(() => import("../../Viewers/PdfViewer.tsx"));
const CustomViewer = lazy(() => import("../../Viewers/CustomViewer.tsx"));
const EpubViewer = lazy(() => import("../../Viewers/EpubViewer/EpubViewer.tsx"));
const ModelViewer = lazy(() => import("../../Viewers/ModelViewer/ModelViewer.tsx"));
const ExcalidrawViewer = lazy(() => import("../../Viewers/Excalidraw/ExcalidrawViewer.tsx"));

const Dialogs = () => {
  const showCreateArchive = useAppSelector((state) => state.globalState.createArchiveDialogOpen);
  const showExtractArchive = useAppSelector((state) => state.globalState.extractArchiveDialogOpen);
  const showRemoteDownload = useAppSelector((state) => state.globalState.remoteDownloadDialogOpen);
  const showAdvancedSearch = useAppSelector((state) => state.globalState.advanceSearchOpen);
  const showListViewColumnSetting = useAppSelector((state) => state.globalState.listViewColumnSettingDialogOpen);
  const directLink = useAppSelector((state) => state.globalState.directLinkDialogOpen);
  const directLinkManagement = useAppSelector((state) => state.globalState.directLinkManagementDialogOpen);
  const desktopMountSetup = useAppSelector((state) => state.globalState.desktopMountSetupDialogOpen);
  const photopeaViewer = useAppSelector((state) => state.globalState.photopeaViewer);
  const wopiViewer = useAppSelector((state) => state.globalState.wopiViewer);
  const archivePreview = useAppSelector((state) => state.globalState.archiveViewer);
  const codeViewer = useAppSelector((state) => state.globalState.codeViewer);
  const drawIOViewer = useAppSelector((state) => state.globalState.drawIOViewer);
  const markdownViewer = useAppSelector((state) => state.globalState.markdownViewer);
  const videoViewer = useAppSelector((state) => state.globalState.videoViewer);
  const pdfViewer = useAppSelector((state) => state.globalState.pdfViewer);
  const customViewer = useAppSelector((state) => state.globalState.customViewer);
  const epubViewer = useAppSelector((state) => state.globalState.epubViewer);
  const modelViewer = useAppSelector((state) => state.globalState.modelViewer);
  const excalidrawViewer = useAppSelector((state) => state.globalState.excalidrawViewer);

  return (
    <>
      <CreateNew />
      <DeleteConfirmation />
      <AggregatedErrorDetail />
      <LockConflictDetails />
      <Rename />
      <PathSelection />
      <Tags />
      <ChangeIcon />
      <ShareDialog />
      <VersionControl />
      <ManageShares />
      <AclDialog />
      <ReportAbuseDialog />
      <StaleVersionConfirm />
      <SaveAs />
      <OpenWith />
      <Suspense fallback={null}>
        {photopeaViewer != undefined && <Photopea />}
        {wopiViewer != undefined && <Wopi />}
        {codeViewer != undefined && <CodeViewer />}
        {drawIOViewer != undefined && <DrawIOViewer />}
        {markdownViewer != undefined && <MarkdownViewer />}
        {videoViewer != undefined && <VideoViewer />}
        {pdfViewer != undefined && <PdfViewer />}
        {customViewer != undefined && <CustomViewer />}
        {epubViewer != undefined && <EpubViewer />}
        {excalidrawViewer != undefined && <ExcalidrawViewer />}
        {archivePreview != undefined && <ArchivePreview />}
        {modelViewer != undefined && <ModelViewer />}
      </Suspense>
      {showCreateArchive != undefined && <CreateArchive />}
      {showExtractArchive != undefined && <ExtractArchive />}
      {showRemoteDownload != undefined && <CreateRemoteDownload />}
      {showAdvancedSearch != undefined && <AdvanceSearch />}
      {showListViewColumnSetting != undefined && <ColumnSetting />}
      {directLink != undefined && <DirectLinks />}
      {directLinkManagement != undefined && <DirectLinksControl />}
      <StoragePolicy />
      {desktopMountSetup != undefined && <DesktopMountSetup />}
      <AnnouncementDialog />
    </>
  );
};

export default Dialogs;
