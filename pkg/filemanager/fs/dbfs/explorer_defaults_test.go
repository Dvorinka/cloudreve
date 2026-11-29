package dbfs

import (
	"context"
	"testing"

	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/stretchr/testify/require"
)

type explorerDefaultsProvider struct {
	setting.Provider
	defaults *setting.ExplorerDefaults
}

func (p explorerDefaultsProvider) ExplorerDefaults(context.Context) *setting.ExplorerDefaults {
	return p.defaults
}

func TestApplyExplorerViewDefaultsPrecedence(t *testing.T) {
	provider := explorerDefaultsProvider{defaults: &setting.ExplorerDefaults{
		Order:               "size",
		OrderDirection:      "asc",
		Layout:              "list",
		PageSize:            150,
		ShareOrder:          "created_at",
		ShareOrderDirection: "desc",
	}}
	user := &ent.User{Settings: &types.UserSetting{
		ExplorerOrder:          "name",
		ExplorerOrderDirection: "asc",
		ExplorerLayout:         "gallery",
		ExplorerPageSize:       200,
	}}

	view := &types.ExplorerView{}
	applyExplorerViewDefaults(context.Background(), provider, user, view, true)
	require.Equal(t, "name", view.Order)
	require.Equal(t, "asc", view.OrderDirection)
	require.Equal(t, "gallery", view.View)
	require.Equal(t, 200, view.PageSize)
}

func TestApplyExplorerViewDefaultsShareOverridesGeneralSiteOrder(t *testing.T) {
	provider := explorerDefaultsProvider{defaults: &setting.ExplorerDefaults{
		Order:               "size",
		OrderDirection:      "asc",
		Layout:              "list",
		PageSize:            150,
		ShareOrder:          "created_at",
		ShareOrderDirection: "desc",
	}}

	view := &types.ExplorerView{}
	applyExplorerViewDefaults(context.Background(), provider, nil, view, true)
	require.Equal(t, "created_at", view.Order)
	require.Equal(t, "desc", view.OrderDirection)
	require.Equal(t, "list", view.View)
	require.Equal(t, 150, view.PageSize)

	view = &types.ExplorerView{}
	applyExplorerViewDefaults(context.Background(), provider, nil, view, false)
	require.Equal(t, "size", view.Order)
	require.Equal(t, "asc", view.OrderDirection)
}

func TestApplyExplorerViewDefaultsRejectsOutOfRangePageSizes(t *testing.T) {
	provider := explorerDefaultsProvider{defaults: &setting.ExplorerDefaults{PageSize: 49}}
	view := &types.ExplorerView{PageSize: 100}
	applyExplorerViewDefaults(context.Background(), provider, nil, view, false)
	require.Equal(t, 100, view.PageSize)

	user := &ent.User{Settings: &types.UserSetting{ExplorerPageSize: 1001}}
	applyExplorerViewDefaults(context.Background(), provider, user, view, false)
	require.Equal(t, 100, view.PageSize)
}
