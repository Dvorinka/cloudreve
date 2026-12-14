package basic

import (
	"testing"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/stretchr/testify/require"
)

func TestVisibleCustomNavItemsLegacyScope(t *testing.T) {
	items := []setting.CustomNavItem{
		{Name: "docs", URL: "https://example.com/docs"},
		{Name: "public", URL: "https://example.com/p", Scope: "public"},
		{Name: "members", URL: "https://example.com/members", Scope: "user"},
	}

	anon := &ent.User{}
	anon.SetGroup(&ent.Group{ID: inventory.AnonymousGroupID})
	member := &ent.User{ID: 10, GroupUsers: 2}
	member.SetGroup(&ent.Group{ID: 2})

	require.Equal(t, []setting.CustomNavItem{items[0], items[1]}, filterCustomNavItems(items, anon))
	require.Equal(t, []setting.CustomNavItem{items[0], items[1]}, filterCustomNavItems(items, nil))
	require.Equal(t, items, filterCustomNavItems(items, member))

	onlyUser := []setting.CustomNavItem{{Name: "members", URL: "https://example.com/members", Scope: "user"}}
	require.Empty(t, filterCustomNavItems(onlyUser, anon))
	require.Empty(t, filterCustomNavItems(nil, anon))
}
