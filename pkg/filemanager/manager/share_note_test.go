package manager

import (
	"testing"

	"github.com/stretchr/testify/require"
)

func TestSanitizeShareNote(t *testing.T) {
	require.Equal(t, "", sanitizeShareNote("   \r\n\t  "))
	require.Equal(t, "line1 line2 line3", sanitizeShareNote("  line1\r\nline2\nline3\r  "))
	require.Equal(t, "Client A - 30d", sanitizeShareNote("Client A - 30d"))
}
