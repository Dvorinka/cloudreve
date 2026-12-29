package fs

import "github.com/cloudreve/Cloudreve/v4/inventory/types"

// ViewFields contains only the settings changed by this client. Reset removes
// the folder override so it follows its parent again.
type ViewFields struct {
	View           string                  `json:"view,omitempty" binding:"omitempty,oneof=list grid gallery"`
	Order          string                  `json:"order,omitempty" binding:"omitempty,oneof=name size created_at updated_at"`
	OrderDirection string                  `json:"order_direction,omitempty" binding:"omitempty,oneof=asc desc"`
	PageSize       int                     `json:"page_size,omitempty" binding:"omitempty,min=50,max=1000"`
	Thumbnail      *bool                   `json:"thumbnail,omitempty"`
	GalleryWidth   int                     `json:"gallery_width,omitempty" binding:"omitempty,min=50,max=500"`
	Columns        *[]types.ListViewColumn `json:"columns,omitempty" binding:"omitempty,max=1000,dive"`
	Reset          bool                    `json:"reset,omitempty"`
}

// Valid rejects empty updates and ambiguous reset requests.
func (p ViewFields) Valid() bool {
	changed := p.View != "" || p.Order != "" || p.OrderDirection != "" || p.PageSize != 0 ||
		p.Thumbnail != nil || p.GalleryWidth != 0 || p.Columns != nil
	return changed != p.Reset
}

// Apply copies the effective view before editing so inherited settings stay intact.
func (p ViewFields) Apply(view types.ExplorerView) *types.ExplorerView {
	if p.Reset {
		return nil
	}
	if p.View != "" {
		view.View = p.View
	}
	if p.Order != "" {
		view.Order = p.Order
	}
	if p.OrderDirection != "" {
		view.OrderDirection = p.OrderDirection
	}
	if p.PageSize != 0 {
		view.PageSize = p.PageSize
	}
	if p.Thumbnail != nil {
		view.Thumbnail = *p.Thumbnail
	}
	if p.GalleryWidth != 0 {
		view.GalleryWidth = p.GalleryWidth
	}
	if p.Columns != nil {
		view.Columns = *p.Columns
	}
	return &view
}
