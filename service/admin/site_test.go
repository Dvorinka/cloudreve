package admin

import (
	"context"
	"testing"

	"github.com/stretchr/testify/require"
)

func TestExplorerDefaultsPreProcessor(t *testing.T) {
	require.NoError(t, explorerDefaultsPreProcessor(context.Background(), map[string]string{
		"default_explorer_order":           "name",
		"default_explorer_order_direction": "asc",
		"default_explorer_layout":          "grid",
		"default_explorer_page_size":       "100",
		"default_share_order":              "updated_at",
		"default_share_order_direction":    "desc",
	}))

	for key, value := range map[string]string{
		"default_explorer_order":           "bogus",
		"default_explorer_order_direction": "sideways",
		"default_explorer_layout":          "mosaic",
		"default_explorer_page_size":       "49",
		"default_share_order":              "bogus",
		"default_share_order_direction":    "sideways",
	} {
		require.Error(t, explorerDefaultsPreProcessor(context.Background(), map[string]string{key: value}), key)
	}
}
