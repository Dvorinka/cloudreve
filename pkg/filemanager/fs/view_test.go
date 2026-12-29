package fs

import (
	"testing"

	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/gin-gonic/gin/binding"
	"github.com/stretchr/testify/require"
)

func TestViewFields(t *testing.T) {
	disabled := false
	column := types.ListViewColumn{Type: 1}
	for _, tc := range []struct {
		name   string
		fields ViewFields
		valid  bool
	}{
		{"empty", ViewFields{}, false},
		{"reset", ViewFields{Reset: true}, true},
		{"ambiguous reset", ViewFields{Reset: true, View: "list"}, false},
		{"layout", ViewFields{View: "gallery"}, true},
		{"unknown layout", ViewFields{View: "table"}, false},
		{"sort", ViewFields{Order: "size", OrderDirection: "desc"}, true},
		{"unknown order", ViewFields{Order: "path"}, false},
		{"unknown direction", ViewFields{OrderDirection: "down"}, false},
		{"page size", ViewFields{PageSize: 1001}, false},
		{"width", ViewFields{GalleryWidth: 49}, false},
		{"thumbnail off", ViewFields{Thumbnail: &disabled}, true},
		{"column", ViewFields{Columns: &[]types.ListViewColumn{column}}, true},
		{"invalid column", ViewFields{Columns: &[]types.ListViewColumn{{Type: -1}}}, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			require.Equal(t, tc.valid, tc.fields.Valid() && binding.Validator.ValidateStruct(tc.fields) == nil)
		})
	}
}

func TestViewFieldsPreserveInheritedPreferences(t *testing.T) {
	parent := types.ExplorerView{View: "gallery", GalleryWidth: 222, PageSize: 150, Thumbnail: true,
		Columns: []types.ListViewColumn{{Type: 1}}, Order: "name", OrderDirection: "asc"}
	sorted := ViewFields{Order: "size", OrderDirection: "desc"}.Apply(parent)
	disabled := false
	child := ViewFields{Thumbnail: &disabled}.Apply(*sorted)
	require.True(t, sorted.Thumbnail)
	require.Equal(t, "name", parent.Order)
	want := parent
	want.Order, want.OrderDirection, want.Thumbnail = "size", "desc", false
	require.Equal(t, &want, child)
	require.Nil(t, ViewFields{Reset: true}.Apply(*child))
}
