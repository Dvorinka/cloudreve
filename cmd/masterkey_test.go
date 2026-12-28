package cmd

import (
	"context"
	"os"
	"path/filepath"
	"testing"
)

// The master-key commands must be able to open the database on their own.
func TestMasterKeyDependencyOpensDatabase(t *testing.T) {
	dir := t.TempDir()
	conf := filepath.Join(dir, "conf.ini")
	ini := "[System]\nMode = master\n[Database]\nType = sqlite\nDBFile = " + filepath.Join(dir, "cr.db") + "\n"
	if err := os.WriteFile(conf, []byte(ini), 0600); err != nil {
		t.Fatal(err)
	}
	old := confPath
	confPath = conf
	defer func() { confPath = old }()

	if got := newMasterKeyDependency().SettingProvider().MasterEncryptKeyVault(context.Background()); got != "setting" {
		t.Fatalf("vault = %q, want setting", got)
	}
}
