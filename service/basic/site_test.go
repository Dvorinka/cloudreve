package basic

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/stretchr/testify/require"
)

func TestFilterCustomNavItems(t *testing.T) {
	items := []setting.CustomNavItem{
		{Icon: "i-all", Name: "All", URL: "https://example.com/all"},
		{Icon: "i-member", Name: "Member", URL: "https://example.com/member", GroupIDs: []int{1, 2}},
		{Icon: "i-guest", Name: "Guest", URL: "https://example.com/guest", GroupIDs: []int{inventory.AnonymousGroupID}},
		{Icon: "i-vip", Name: "VIP", URL: "https://example.com/vip", GroupIDs: []int{4}},
	}

	t.Run("anonymous user with Group edge and zero GroupUsers", func(t *testing.T) {
		anon := &ent.User{}
		anon.SetGroup(&ent.Group{ID: inventory.AnonymousGroupID})

		got := filterCustomNavItems(items, anon)
		require.Len(t, got, 2)
		require.Equal(t, []string{"All", "Guest"}, []string{got[0].Name, got[1].Name})
		require.Nil(t, got[1].GroupIDs)
	})

	t.Run("nil user falls back to anonymous group", func(t *testing.T) {
		got := filterCustomNavItems(items, nil)
		require.Len(t, got, 2)
		require.Equal(t, []string{"All", "Guest"}, []string{got[0].Name, got[1].Name})
	})

	t.Run("logged-in user sees unrestricted and matching group items only", func(t *testing.T) {
		member := &ent.User{ID: 10, GroupUsers: 2}
		member.SetGroup(&ent.Group{ID: 2})

		got := filterCustomNavItems(items, member)
		require.Len(t, got, 2)
		require.Equal(t, []string{"All", "Member"}, []string{got[0].Name, got[1].Name})
		require.Nil(t, got[1].GroupIDs)
	})

	t.Run("user without loaded Group edge falls back to GroupUsers", func(t *testing.T) {
		vip := &ent.User{ID: 11, GroupUsers: 4}

		got := filterCustomNavItems(items, vip)
		require.Len(t, got, 2)
		require.Equal(t, []string{"All", "VIP"}, []string{got[0].Name, got[1].Name})
	})

	t.Run("user with active membership sees primary and membership group items", func(t *testing.T) {
		future := time.Now().Add(time.Hour)
		expired := time.Now().Add(-time.Hour)
		multi := &ent.User{ID: 12, GroupUsers: 2}
		multi.SetGroup(&ent.Group{ID: 2})
		multi.Edges.Memberships = []*ent.GroupMembership{
			{
				Expires: &future,
				Edges:   ent.GroupMembershipEdges{Group: &ent.Group{ID: 4}},
			},
			{
				Expires: &expired,
				Edges:   ent.GroupMembershipEdges{Group: &ent.Group{ID: inventory.AnonymousGroupID}},
			},
		}

		got := filterCustomNavItems(items, multi)
		require.Len(t, got, 3)
		require.Equal(t, []string{"All", "Member", "VIP"}, []string{got[0].Name, got[1].Name, got[2].Name})
	})

	t.Run("GroupIDs overrides legacy Scope and clears stale Scope in response", func(t *testing.T) {
		mixed := []setting.CustomNavItem{
			{Icon: "i-guest", Name: "Guest", URL: "https://example.com/guest", Scope: "user", GroupIDs: []int{inventory.AnonymousGroupID}},
		}
		anon := &ent.User{}
		anon.SetGroup(&ent.Group{ID: inventory.AnonymousGroupID})

		got := filterCustomNavItems(mixed, anon)
		require.Len(t, got, 1)
		require.Equal(t, "Guest", got[0].Name)
		require.Empty(t, got[0].Scope)
		require.Nil(t, got[0].GroupIDs)
		require.Equal(t, "user", mixed[0].Scope)
		require.Equal(t, []int{inventory.AnonymousGroupID}, mixed[0].GroupIDs)
	})

	t.Run("input slice is not mutated", func(t *testing.T) {
		require.Equal(t, []int{1, 2}, items[1].GroupIDs)
		require.Equal(t, []int{inventory.AnonymousGroupID}, items[2].GroupIDs)
	})
}

func TestSiteConfigDesktopAppPromotionJSON(t *testing.T) {
	enabledRaw, err := json.Marshal(SiteConfig{DesktopAppPromotion: true})
	require.NoError(t, err)
	require.Contains(t, string(enabledRaw), `"desktop_app_promotion":true`)

	disabledRaw, err := json.Marshal(SiteConfig{DesktopAppPromotion: false})
	require.NoError(t, err)
	require.NotContains(t, string(disabledRaw), `"desktop_app_promotion"`)
}
