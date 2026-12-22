import { Box, BoxProps } from "@mui/material";
import { fileExtension } from "../../../util";
import Artplayer, { type Option } from "artplayer";
import artplayerPluginChapter from "artplayer-plugin-chapter";
import artplayerPluginHlsControl from "artplayer-plugin-hls-control";
import { CrMaskedPrefix } from "./VideoViewer";
import Hls, { FragmentLoaderConstructor, FragmentLoaderContext, HlsConfig, PlaylistLoaderConstructor } from "hls.js";
import mpegts from "mpegts.js";
import i18next from "i18next";
import { useEffect, useRef } from "react";
import "./artplayer.css";

export interface PlayerProps extends BoxProps {
  option: Omit<Option, "container" | "url"> & Partial<Pick<Option, "container" | "url">> & { title?: string; [key: string]: unknown };
  getInstance?: (instance: Artplayer) => void;
  chapters?: { start: number; end: number; title: string }[];
  m3u8UrlTransform?: (url: string, isPlaylist?: boolean) => Promise<string>;
  getEntityUrl?: (url: string) => Promise<string>;
}

type DestroyablePlayer = { destroy: () => void };

const destroyMedia = (player: unknown) => {
  if (player && typeof player === "object" && "destroy" in player && typeof (player as DestroyablePlayer).destroy === "function") {
    (player as DestroyablePlayer).destroy();
  }
};

const playM3u8 =
  (
    urlTransform?: (url: string, isPlaylist?: boolean) => Promise<string>,
    getEntityUrl?: (url: string) => Promise<string>,
  ) =>
  (video: HTMLVideoElement, url: string, art: Artplayer) => {
    if (Hls.isSupported()) {
      destroyMedia(art.hls);
      const hls = new Hls({
        fLoader: class extends (Hls.DefaultConfig.loader as {
          new (config: HlsConfig): InstanceType<typeof Hls.DefaultConfig.loader>;
        }) {
          constructor(config: HlsConfig) {
            super(config);
            const load = this.load.bind(this);
            this.load = function (context, config, callbacks) {
              if (urlTransform) {
                urlTransform(context.url).then((url) => {
                  const complete = callbacks.onSuccess;
                  callbacks.onSuccess = (loaderResponse, stats, successContext, networkDetails) => {
                    // Do something with loaderResponse.data
                    loaderResponse.url = url;
                    complete(loaderResponse, stats, successContext, networkDetails);
                  };
                  const frag = (context as FragmentLoaderContext).frag;
                  load(
                    { ...context, frag: { ...frag, relurl: url, _url: url }, url } as unknown as FragmentLoaderContext,
                    config,
                    callbacks,
                  );
                });
              } else {
                load(context, config, callbacks);
              }
            };
          }
        } as unknown as FragmentLoaderConstructor,
        pLoader: class extends (Hls.DefaultConfig.loader as {
          new (config: HlsConfig): InstanceType<typeof Hls.DefaultConfig.loader>;
        }) {
          constructor(config: HlsConfig) {
            super(config);
            const load = this.load.bind(this);
            this.load = function (context, config, callbacks) {
              if (urlTransform) {
                urlTransform(context.url, true).then((url) => {
                  const complete = callbacks.onSuccess;
                  callbacks.onSuccess = (loaderResponse, stats, successContext, networkDetails) => {
                    // Do something with loaderResponse.data
                    loaderResponse.url = url;
                    complete(loaderResponse, stats, successContext, networkDetails);
                  };
                  load({ ...context, url }, config, callbacks);
                });
              } else {
                load(context, config, callbacks);
              }
            };
          }
        } as unknown as PlaylistLoaderConstructor,
        xhrSetup: async (xhr, url) => {
          // Always send cookies, even for cross-origin calls.
          if (url.startsWith(CrMaskedPrefix)) {
            if (getEntityUrl) {
              xhr.open("GET", await getEntityUrl(url), true);
              return;
            }
          }
        },
      });
      hls.loadSource(url);
      hls.attachMedia(video);
      art.hls = hls;
      hookMediaDestroy(art, "hls");
    } else if (video.canPlayType("application/vnd.apple.mpegurl")) {
      video.src = url;
    } else {
      art.notice.show = "Unsupported playback format: m3u8";
    }
  };

const playFlv = (video: HTMLVideoElement, url: string, art: Artplayer) => {
  if (mpegts.isSupported()) {
    destroyMedia(art.flv);
    const flv = mpegts.createPlayer(
      {
        type: "flv",
        url: url,
      },
      {
        lazyLoadMaxDuration: 5 * 60,
        accurateSeek: true,
      },
    );
    flv.attachMediaElement(video);
    flv.load();
    art.flv = flv;
    hookMediaDestroy(art, "flv");
  } else {
    art.notice.show = "Unsupported playback format: flv";
  }
};

// Registers a single destroy hook per media type. switchUrl() re-invokes the
// customType handler and would otherwise stack one handler per player —
// destroying a stale, already-destroyed instance (mpegts null-derefs, #3139).
const hookedPlayers = new WeakMap<Artplayer, Set<string>>();
const hookMediaDestroy = (art: Artplayer, key: "hls" | "flv") => {
  let flags = hookedPlayers.get(art);
  if (!flags) {
    flags = new Set();
    hookedPlayers.set(art, flags);
  }
  if (flags.has(key)) {
    return;
  }
  flags.add(key);
  art.on("destroy", () => {
    try {
      destroyMedia(art[key]);
    } catch (e) {
      console.warn(`Failed to destroy ${key} player:`, e);
    }
  });
};

export default function Player({
  option,
  chapters,
  getInstance,
  m3u8UrlTransform,
  getEntityUrl,
  ...rest
}: PlayerProps) {
  const artRef = useRef<HTMLDivElement>(null);
  const ext = fileExtension(option.title ?? "");

  useEffect(() => {
    const opts: Option = {
      ...option,
      plugins: [...(option.plugins ?? [])],
      container: artRef.current as HTMLDivElement,
      url: option.url ?? "",
      customType: {
        ...option.customType,
        m3u8: playM3u8(m3u8UrlTransform, getEntityUrl),
        flv: playFlv,
      },
      type: ext,
    };

    if (chapters) {
      opts.plugins?.push(artplayerPluginChapter({ chapters }));
    }

    if (ext === "m3u8") {
      opts.plugins?.push(
        artplayerPluginHlsControl({
          quality: {
            // Show qualitys in control
            control: true,
            // Show qualitys in setting
            setting: true,
            // Get the quality name from level
            getName: (level: { height?: number }) =>
              level.height ? level.height + "P" : i18next.t("application:fileManager.default"),
            // I18n
            title: i18next.t("application:fileManager.quality"),
            auto: i18next.t("application:fileManager.auto"),
          },
          audio: {
            // Show audios in control
            control: true,
            // Show audios in setting
            setting: true,
            // Get the audio name from track
            getName: (track: { name?: string }) => track.name ?? "",
            // I18n
            title: i18next.t("application:fileManager.audioTrack"),
            auto: i18next.t("application:fileManager.auto"),
          },
        }),
      );
    }

    const art = new Artplayer(opts);

    if (getInstance && typeof getInstance === "function") {
      getInstance(art);
    }

    return () => {
      if (art && art.destroy) {
        art.destroy(false);
      }
    };
  }, []);

  return <Box ref={artRef} {...rest}></Box>;
}
