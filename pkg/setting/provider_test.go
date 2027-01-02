package setting

import (
	"context"
	"strings"
	"testing"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/auth/requestinfo"
	"github.com/stretchr/testify/require"
)

type stubAdapter map[string]any

func (s stubAdapter) Get(_ context.Context, name string, defaultVal any) any {
	if v, ok := s[name]; ok {
		return v
	}
	return defaultVal
}

func TestDownloadCDNRoutes(t *testing.T) {
	ctx := context.Background()

	p := NewProvider(stubAdapter{})
	require.Empty(t, p.DownloadCDNRoutes(ctx))

	p = NewProvider(stubAdapter{
		"download_cdn_routes": "Line 1=https://cdn1.example.com/\n\n" +
			"not-a-route\n" +
			"cdn2 = https://cdn2.example.com/base/\n" +
			"bad=ftp://example.com\n" +
			"also-bad=notaurl",
	})
	routes := p.DownloadCDNRoutes(ctx)
	require.Equal(t, []CDNRoute{
		{Name: "Line 1", URL: "https://cdn1.example.com"},
		{Name: "cdn2", URL: "https://cdn2.example.com/base"},
	}, routes)
}

func TestDownloadURLBase(t *testing.T) {
	ctx := context.Background()

	// Shuffle disabled: always the resolved site URL.
	p := NewProvider(stubAdapter{
		"siteURL":             "https://a.example.com,https://b.example.com",
		"download_cdn_routes": "cdn1=https://cdn1.example.com",
	})
	require.Equal(t, "https://a.example.com", p.DownloadURLBase(ctx).String())

	// Shuffle enabled without routes: still the site URL.
	p = NewProvider(stubAdapter{
		"siteURL":              "https://a.example.com",
		"download_cdn_shuffle": "1",
	})
	require.Equal(t, "https://a.example.com", p.DownloadURLBase(ctx).String())

	// Shuffle enabled: every draw lands on site URL or a configured route,
	// and all endpoints are reached over enough draws.
	p = NewProvider(stubAdapter{
		"siteURL":              "https://a.example.com",
		"download_cdn_shuffle": "1",
		"download_cdn_routes":  "cdn1=https://cdn1.example.com\ncdn2=https://cdn2.example.com",
	})
	seen := map[string]bool{}
	for i := 0; i < 300; i++ {
		seen[p.DownloadURLBase(ctx).String()] = true
	}
	require.Equal(t, map[string]bool{
		"https://a.example.com":    true,
		"https://cdn1.example.com": true,
		"https://cdn2.example.com": true,
	}, seen)

	// UseFirstSiteUrl pins the primary site URL even with shuffle on.
	pinned := context.WithValue(ctx, UseFirstSiteUrlCtxKey{}, true)
	require.Equal(t, "https://a.example.com", p.DownloadURLBase(pinned).String())

	// Invalid route entries never leak into the pool.
	p = NewProvider(stubAdapter{
		"siteURL":              "https://a.example.com",
		"download_cdn_shuffle": "1",
		"download_cdn_routes":  "bad=ftp://x.example.com",
	})
	for i := 0; i < 50; i++ {
		require.Equal(t, "https://a.example.com", p.DownloadURLBase(ctx).String())
	}
}

func userCtx(settings *types.GroupSetting) context.Context {
	u := &ent.User{}
	u.Edges.Group = &ent.Group{ID: 1, Settings: settings}
	return context.WithValue(context.Background(), inventory.UserCtx{}, u)
}

func TestCDNRoutesGroupExtend(t *testing.T) {
	p := NewProvider(stubAdapter{
		"preview_cdn_routes":  "site-pv=https://pv1.example.com",
		"media_cdn_routes":    "site-md=https://md1.example.com",
		"download_cdn_routes": "site-dl=https://dl1.example.com",
	})

	// No user in context: site-level pool only.
	ctx := context.Background()
	require.Equal(t, []CDNRoute{{Name: "site-pv", URL: "https://pv1.example.com"}},
		p.PreviewCDNRoutes(ctx))
	require.Equal(t, []CDNRoute{{Name: "site-md", URL: "https://md1.example.com"}},
		p.MediaCDNRoutes(ctx))
	require.Equal(t, []CDNRoute{{Name: "site-dl", URL: "https://dl1.example.com"}},
		p.DownloadCDNRoutes(ctx))

	// Group routes extend the site pool; identical lines collapse.
	gctx := userCtx(&types.GroupSetting{
		PreviewCDNRoutes:  []string{"grp-pv=https://pv2.example.com", "site-pv=https://pv1.example.com"},
		MediaCDNRoutes:    []string{"grp-md=https://md2.example.com"},
		DownloadCDNRoutes: []string{"grp-dl=https://dl2.example.com"},
	})
	require.Equal(t, []CDNRoute{
		{Name: "site-pv", URL: "https://pv1.example.com"},
		{Name: "grp-pv", URL: "https://pv2.example.com"},
	}, p.PreviewCDNRoutes(gctx))
	require.Equal(t, []CDNRoute{
		{Name: "site-md", URL: "https://md1.example.com"},
		{Name: "grp-md", URL: "https://md2.example.com"},
	}, p.MediaCDNRoutes(gctx))
	require.Equal(t, []CDNRoute{
		{Name: "site-dl", URL: "https://dl1.example.com"},
		{Name: "grp-dl", URL: "https://dl2.example.com"},
	}, p.DownloadCDNRoutes(gctx))
}

func TestPreviewMediaURLBase(t *testing.T) {
	ctx := context.Background()

	// No routes: site URL.
	p := NewProvider(stubAdapter{"siteURL": "https://a.example.com"})
	require.Equal(t, "https://a.example.com", p.PreviewURLBase(ctx).String())
	require.Equal(t, "https://a.example.com", p.MediaURLBase(ctx).String())

	// Preview pool only: previews draw from it, media falls back to it.
	p = NewProvider(stubAdapter{
		"siteURL":            "https://a.example.com",
		"preview_cdn_routes": "pv=https://pv1.example.com",
	})
	for i := 0; i < 50; i++ {
		require.Equal(t, "https://pv1.example.com", p.PreviewURLBase(ctx).String())
		require.Equal(t, "https://pv1.example.com", p.MediaURLBase(ctx).String())
	}

	// Media pool wins over the preview pool for media URLs.
	p = NewProvider(stubAdapter{
		"siteURL":            "https://a.example.com",
		"preview_cdn_routes": "pv=https://pv1.example.com",
		"media_cdn_routes":   "md=https://md1.example.com",
	})
	for i := 0; i < 50; i++ {
		require.Equal(t, "https://md1.example.com", p.MediaURLBase(ctx).String())
	}

	// UseFirstSiteUrl pins both resolvers.
	pinned := context.WithValue(ctx, UseFirstSiteUrlCtxKey{}, true)
	require.Equal(t, "https://a.example.com", p.PreviewURLBase(pinned).String())
	require.Equal(t, "https://a.example.com", p.MediaURLBase(pinned).String())

	// Group-level routes feed the resolvers too.
	gctx := userCtx(&types.GroupSetting{
		PreviewCDNRoutes: []string{"grp-pv=https://grp-pv.example.com"},
	})
	p = NewProvider(stubAdapter{"siteURL": "https://a.example.com"})
	for i := 0; i < 50; i++ {
		require.Equal(t, "https://grp-pv.example.com", p.PreviewURLBase(gctx).String())
	}
}

func TestLocalizedSetting(t *testing.T) {
	ctx := context.Background()

	p := NewProvider(stubAdapter{
		"siteName":      "Cloudreve",
		"siteName_i18n": `{"zh-CN":"云盘","zh":"简中","*":"Intl"}`,
	})

	// Exact tag wins over the bare-subtag and wildcard entries.
	require.Equal(t, "云盘", p.Localized(ctx, "siteName", "zh-CN"))
	// Regional request falls back to the bare primary-subtag entry.
	require.Equal(t, "简中", p.Localized(ctx, "siteName", "zh-TW"))
	// Bare request may match a regional entry.
	require.Equal(t, "简中", p.Localized(ctx, "siteName", "zh"))
	// Wildcard entry covers unmatched languages.
	require.Equal(t, "Intl", p.Localized(ctx, "siteName", "fr-FR"))
	// Empty lang or missing map falls back to the base value.
	require.Equal(t, "Cloudreve", p.Localized(ctx, "siteName", ""))
	require.Equal(t, "", p.Localized(ctx, "other", "zh-CN"))

	// Without a wildcard, unmatched languages get the base value.
	p = NewProvider(stubAdapter{"siteName": "Cloudreve", "siteName_i18n": `{"zh-CN":"云盘"}`})
	require.Equal(t, "Cloudreve", p.Localized(ctx, "siteName", "fr-FR"))

	// Malformed i18n JSON is ignored.
	p = NewProvider(stubAdapter{"siteName": "Cloudreve", "siteName_i18n": "{bad"})
	require.Equal(t, "Cloudreve", p.Localized(ctx, "siteName", "zh-CN"))
}

func TestSiteBasicLocalized(t *testing.T) {
	p := NewProvider(stubAdapter{
		"siteName":      "Cloudreve",
		"siteName_i18n": `{"zh-CN":"云盘"}`,
		"siteDes":       "desc",
		"siteDes_i18n":  `{"zh-CN":"描述"}`,
	})
	b := p.SiteBasicLocalized(context.Background(), "zh-CN")
	require.Equal(t, "云盘", b.Name)
	require.Equal(t, "描述", b.Description)
	b = p.SiteBasicLocalized(context.Background(), "")
	require.Equal(t, "Cloudreve", b.Name)
	require.Equal(t, "desc", b.Description)
}

func TestParseAcceptLanguage(t *testing.T) {
	require.Equal(t, "zh-CN", ParseAcceptLanguage("zh-CN,zh;q=0.9,en;q=0.8"))
	require.Equal(t, "en-US", ParseAcceptLanguage("en-US;q=0.7"))
	require.Equal(t, "", ParseAcceptLanguage(""))
}

func TestExplorerDefaultsValidation(t *testing.T) {
	ctx := context.Background()
	p := NewProvider(stubAdapter{
		"default_explorer_order":           "size",
		"default_explorer_order_direction": "desc",
		"default_explorer_layout":          "list",
		"default_explorer_page_size":       "200",
		"default_share_order":              "created_at",
		"default_share_order_direction":    "asc",
		"share_use_default_viewer_mapping": "1",
	})
	require.Equal(t, &ExplorerDefaults{
		Order:                        "size",
		OrderDirection:               "desc",
		Layout:                       "list",
		PageSize:                     200,
		ShareOrder:                   "created_at",
		ShareOrderDirection:          "asc",
		ShareUseDefaultViewerMapping: true,
	}, p.ExplorerDefaults(ctx))

	p = NewProvider(stubAdapter{
		"default_explorer_order":           "bogus",
		"default_explorer_order_direction": "sideways",
		"default_explorer_layout":          "mosaic",
		"default_share_order":              "bogus",
		"default_share_order_direction":    "sideways",
	})
	require.Equal(t, &ExplorerDefaults{}, p.ExplorerDefaults(ctx))
}

func TestSSOScopes(t *testing.T) {
	cases := []struct {
		name   string
		extras string
		want   string
	}{
		{"blank extras keep base scopes only", "", "email openid profile"},
		{"whitespace-only extras keep base scopes only", " \t\n ", "email openid profile"},
		{"comma list ignores empty entries", "groups, ,roles,,", "email groups openid profile roles"},
		{"mixed separators split extras", "groups\nroles\tcustom;extra", "custom email extra groups openid profile roles"},
		{"duplicates and base scopes are collapsed", "openid, groups, groups, profile", "email groups openid profile"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			p := NewProvider(stubAdapter{"sso_scopes": tc.extras})
			got := p.SSO(context.Background()).Scopes
			require.Equal(t, tc.want, got)
			require.False(t, strings.HasSuffix(got, " "))
		})
	}
}

func hostContext(host string) context.Context {
	return context.WithValue(context.Background(), requestinfo.RequestInfoCtx{}, &requestinfo.RequestInfo{Host: host})
}

func TestIsPrivateOrLocalHost(t *testing.T) {
	cases := []struct {
		host string
		want bool
	}{
		{"localhost", true},
		{"127.0.0.1", true},
		{"127.255.1.2", true},
		{"10.0.0.1", true},
		{"10.255.255.254", true},
		{"172.16.0.1", true},
		{"172.31.255.1", true},
		{"172.32.0.1", false},
		{"192.168.0.1", true},
		{"192.169.0.1", false},
		{"100.64.0.1", true},
		{"100.127.255.1", true},
		{"100.128.0.1", false},
		{"169.254.1.1", true},
		{"::1", true},
		{"[::1]", true},
		{"fe80::1", true},
		{"nas.local", true},
		{"printer.lan", true},
		{"box.home.arpa", true},
		{"cloud.example.com", false},
		{"not-a-host", false},
		{"", false},
	}
	for _, tc := range cases {
		t.Run(tc.host, func(t *testing.T) {
			require.Equal(t, tc.want, isPrivateOrLocalHost(tc.host))
		})
	}
}

func TestCDNBypassForPrivateNonPrimarySiteURL(t *testing.T) {
	p := NewProvider(stubAdapter{
		"siteURL": "https://public.example.com," +
			"http://192.168.1.10:5212," +
			"http://127.0.0.1:5212," +
			"http://100.64.0.5:5212," +
			"http://nas.local:5212," +
			"https://mirror.example.com," +
			"http://10.0.0.5:5212",
		"download_cdn_shuffle": "1",
		"download_cdn_routes":  "cdn=https://cdn.example.com",
		"preview_cdn_routes":   "cdn=https://cdn.example.com",
		"media_cdn_routes":     "cdn=https://cdn.example.com",
	})

	cases := []struct {
		name        string
		host        string
		wantBypass  bool
		wantSiteURL string
	}{
		{"primary public host still uses CDN", "public.example.com", false, "https://public.example.com"},
		{"secondary private LAN bypasses CDN", "192.168.1.10:5212", true, "http://192.168.1.10:5212"},
		{"loopback bypasses CDN", "127.0.0.1:5212", true, "http://127.0.0.1:5212"},
		{"CGNAT mesh bypasses CDN", "100.64.0.5:5212", true, "http://100.64.0.5:5212"},
		{"mDNS suffix bypasses CDN", "nas.local:5212", true, "http://nas.local:5212"},
		{"secondary public host does not bypass", "mirror.example.com", false, "https://mirror.example.com"},
		{"non-matching host does not bypass", "unrelated.example.com", false, "https://public.example.com"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			ctx := hostContext(tc.host)
			if tc.wantBypass {
				require.Equal(t, tc.wantSiteURL, p.DownloadURLBase(ctx).String())
				require.Equal(t, tc.wantSiteURL, p.PreviewURLBase(ctx).String())
				require.Equal(t, tc.wantSiteURL, p.MediaURLBase(ctx).String())
				return
			}
			// Preview/media always pick the only configured CDN route when CDN
			// routing is not bypassed.
			require.Equal(t, "https://cdn.example.com", p.PreviewURLBase(ctx).String())
			require.Equal(t, "https://cdn.example.com", p.MediaURLBase(ctx).String())
			// Download shuffle stays in the site+CDN pool and can select CDN.
			seenCDN := false
			for i := 0; i < 300; i++ {
				got := p.DownloadURLBase(ctx).String()
				require.Contains(t, []string{tc.wantSiteURL, "https://cdn.example.com"}, got)
				if got == "https://cdn.example.com" {
					seenCDN = true
				}
			}
			require.True(t, seenCDN)
		})
	}
}
