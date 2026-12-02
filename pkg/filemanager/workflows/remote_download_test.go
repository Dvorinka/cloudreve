package workflows

import (
	"context"
	"encoding/json"
	"os"
	"path"
	"path/filepath"
	"runtime"
	"testing"

	"github.com/cloudreve/Cloudreve/v4/application/dependency"
	"github.com/cloudreve/Cloudreve/v4/ent"
	"github.com/cloudreve/Cloudreve/v4/ent/task"
	"github.com/cloudreve/Cloudreve/v4/inventory"
	"github.com/cloudreve/Cloudreve/v4/inventory/types"
	"github.com/cloudreve/Cloudreve/v4/pkg/boolset"
	"github.com/cloudreve/Cloudreve/v4/pkg/cluster"
	"github.com/cloudreve/Cloudreve/v4/pkg/downloader"
	"github.com/cloudreve/Cloudreve/v4/pkg/filemanager/fs"
	"github.com/cloudreve/Cloudreve/v4/pkg/queue"
	"github.com/cloudreve/Cloudreve/v4/pkg/setting"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestRemoteDownloadDestination(t *testing.T) {
	tests := []struct {
		name string
		want string
	}{
		{name: "file.txt", want: "file.txt"},
		{name: "torrent/sub/file.txt", want: "torrent/sub/file.txt"},
		{name: `torrent/a:b\c?.txt`, want: "torrent/a_b_c_.txt"},
		{name: ".hidden/.../file.txt", want: ".hidden/.../file.txt"},
		{name: "%2e%2e/%2ffile.txt", want: "%2e%2e/%2ffile.txt"},
		{name: ""},
		{name: "."},
		{name: ".."},
		{name: "../outside.txt"},
		{name: "../../outside.txt"},
		{name: "../downloads-other/outside.txt"},
		{name: "torrent/../outside.txt"},
		{name: "torrent/./file.txt"},
		{name: "/absolute.txt"},
		{name: "torrent//file.txt"},
		{name: "torrent/"},
		{name: "file\x00.txt"},
	}
	for _, root := range []string{"cloudreve://my/downloads", "cloudreve://my/"} {
		t.Run(root, func(t *testing.T) {
			base, err := fs.NewUriFromString(root)
			require.NoError(t, err)
			for _, test := range tests {
				t.Run(test.name, func(t *testing.T) {
					dst, err := remoteDownloadDestination(base, test.name)
					if test.want == "" {
						require.Error(t, err)
						require.Nil(t, dst)
						return
					}
					require.NoError(t, err)
					require.Equal(t, path.Join(base.Path(), test.want), dst.Path())
					require.True(t, dst.EqualOrIsDescendantOf(base, ""))
					require.False(t, dst.IsSame(base, ""))
				})
			}
		})
	}
}

func TestRemoteDownloadRejectsUnsafeFiles(t *testing.T) {
	ctx := context.Background()
	for _, name := range []string{"", "../outside.txt", "torrent/../outside.txt", "/absolute.txt"} {
		for _, mode := range []string{"prevalidate", "master", "slave"} {
			if mode == "prevalidate" && name == "" {
				continue
			}
			t.Run(mode+"/"+name, func(t *testing.T) {
				status := &downloader.TaskStatus{
					SavePath: t.TempDir(),
					Total:    2,
					Files: []downloader.TaskFile{
						{Index: 1, Name: "safe.txt", Selected: true, Size: 1},
						{Index: 2, Name: name, Selected: true, Size: 1},
					},
				}
				m := &RemoteDownloadTask{
					state: &RemoteDownloadTaskState{
						Dst:    "cloudreve://my/",
						Status: status,
						Phase:  RemoteDownloadTaskPhaseTransfer,
					},
				}
				if mode == "prevalidate" {
					require.Error(t, m.validateFiles(ctx, nil, status))
					return
				}
				var next task.Status
				var err error
				if mode == "master" {
					next, err = m.masterTransfer(ctx, nil)
				} else {
					next, err = m.slaveTransfer(ctx, nil)
				}
				require.Equal(t, task.StatusError, next)
				require.ErrorIs(t, err, queue.CriticalErr)
			})
		}
	}
}

type remoteDownloadTestSettings struct {
	setting.Provider
}

func (remoteDownloadTestSettings) MaxParallelTransfer(context.Context) int { return 1 }

type remoteDownloadTestDep struct {
	dependency.Dep
}

func (remoteDownloadTestDep) SettingProvider() setting.Provider {
	return remoteDownloadTestSettings{}
}

type remoteDownloadTestNode struct {
	cluster.Node
	state string
}

func (n *remoteDownloadTestNode) CreateTask(_ context.Context, taskType, state string) (int, error) {
	n.state = state
	return 1, nil
}

func TestRemoteDownloadSlaveTransferSourceRoot(t *testing.T) {
	ctx := context.WithValue(context.Background(), inventory.UserCtx{}, &ent.User{ID: 1})
	for _, root := range []string{"/downloads/task", "C:/downloads/task"} {
		t.Run(root, func(t *testing.T) {
			node := &remoteDownloadTestNode{}
			m := &RemoteDownloadTask{
				DBTask: &queue.DBTask{},
				node:   node,
				state: &RemoteDownloadTaskState{
					Dst: "cloudreve://my/downloads",
					Status: &downloader.TaskStatus{
						SavePath: root,
						Files: []downloader.TaskFile{
							{Index: 1, Name: "torrent/sub/a:b.txt", Selected: true},
						},
					},
				},
			}
			next, err := m.slaveTransfer(ctx, remoteDownloadTestDep{})
			require.NoError(t, err)
			require.Equal(t, task.StatusSuspending, next)
			var payload SlaveUploadTaskState
			require.NoError(t, json.Unmarshal([]byte(node.state), &payload))
			require.Equal(t, root, payload.SourceRoot)
			require.Len(t, payload.Files, 1)
			require.Equal(t, root+"/torrent/sub/a:b.txt", payload.Files[0].Src)
			require.Equal(t, "/downloads/torrent/sub/a_b.txt", payload.Files[0].Uri.Path())
		})
	}
}

func TestOpenFileInRoot(t *testing.T) {
	temp := t.TempDir()
	root := filepath.Join(temp, "download")
	require.NoError(t, os.MkdirAll(filepath.Join(root, "torrent", "sub"), 0o700))
	inside := filepath.Join(root, "torrent", "sub", "file.txt")
	outside := filepath.Join(temp, "download-other", "file.txt")
	require.NoError(t, os.MkdirAll(filepath.Dir(outside), 0o700))
	require.NoError(t, os.WriteFile(inside, []byte("inside"), 0o600))
	require.NoError(t, os.WriteFile(outside, []byte("outside"), 0o600))

	t.Run("nested file", func(t *testing.T) {
		handle, err := openFileInRoot(filepath.ToSlash(root), filepath.ToSlash(inside))
		require.NoError(t, err)
		require.NoError(t, handle.Close())
	})
	t.Run("outside sibling", func(t *testing.T) {
		handle, err := openFileInRoot(filepath.ToSlash(root), filepath.ToSlash(outside))
		require.Error(t, err)
		require.Nil(t, handle)
	})
	t.Run("parent traversal", func(t *testing.T) {
		handle, err := openFileInRoot(root, root+"/../download-other/file.txt")
		require.Error(t, err)
		require.Nil(t, handle)
	})
	t.Run("root directory", func(t *testing.T) {
		handle, err := openFileInRoot(root, root)
		require.Error(t, err)
		require.Nil(t, handle)
	})
	t.Run("empty root", func(t *testing.T) {
		handle, err := openFileInRoot("", outside)
		require.Error(t, err)
		require.Nil(t, handle)
	})
	t.Run("source name is not sanitized", func(t *testing.T) {
		if runtime.GOOS == "windows" {
			t.Skip("colon and literal backslash are not Windows filename characters")
		}
		src := filepath.Join(root, `a:b\c.txt`)
		require.NoError(t, os.WriteFile(src, []byte("inside"), 0o600))
		handle, err := openFileInRoot(root, src)
		require.NoError(t, err)
		require.NoError(t, handle.Close())
	})
	t.Run("symlink outside root", func(t *testing.T) {
		link := filepath.Join(root, "outside.txt")
		if err := os.Symlink(filepath.Join("..", "download-other", "file.txt"), link); err != nil {
			if runtime.GOOS == "windows" {
				t.Skipf("symlinks are unavailable: %v", err)
			}
			require.NoError(t, err)
		}
		handle, err := openFileInRoot(root, link)
		require.Error(t, err)
		require.Nil(t, handle)
	})
	t.Run("native Windows traversal", func(t *testing.T) {
		if runtime.GOOS != "windows" {
			t.Skip("backslashes are path separators only on Windows")
		}
		handle, err := openFileInRoot(root, root+`\..\download-other\file.txt`)
		require.Error(t, err)
		require.Nil(t, handle)
	})
}

type stubNode struct {
	cluster.Node
	settings *types.NodeSetting
}

func (s *stubNode) Settings(ctx context.Context) *types.NodeSetting {
	return s.settings
}

func newRemoteDownloadTaskForOptions(state *RemoteDownloadTaskState, provider types.DownloaderProvider) *RemoteDownloadTask {
	return &RemoteDownloadTask{
		state: state,
		node:  &stubNode{settings: &types.NodeSetting{Provider: provider}},
	}
}

func TestBuildDownloadOptionsAria2(t *testing.T) {
	a := assert.New(t)
	m := newRemoteDownloadTaskForOptions(&RemoteDownloadTaskState{
		SrcUri:       "https://example.com/file.zip",
		FileName:     "renamed.zip",
		HTTPUsername: "user",
		HTTPPassword: "pass",
	}, types.DownloaderProviderAria2)

	base := map[string]interface{}{"max-connection-per-server": "4"}
	opts, taskUrl := m.buildDownloadOptions(context.Background(), base, "https://example.com/file.zip")

	a.Equal("renamed.zip", opts["out"])
	a.Equal("user", opts["http-user"])
	a.Equal("pass", opts["http-passwd"])
	a.Equal("4", opts["max-connection-per-server"])
	a.Equal("https://example.com/file.zip", taskUrl)
	_, exists := base["out"]
	a.False(exists, "base options must not be mutated")
}

func TestBuildDownloadOptionsQBittorrent(t *testing.T) {
	a := assert.New(t)
	m := newRemoteDownloadTaskForOptions(&RemoteDownloadTaskState{
		SrcUri:       "https://example.com/file.torrent",
		FileName:     "renamed",
		HTTPUsername: "user",
		HTTPPassword: "p@ss:word",
	}, types.DownloaderProviderQBittorrent)

	opts, taskUrl := m.buildDownloadOptions(context.Background(), nil, "https://example.com/file.torrent")

	a.Equal("renamed", opts["rename"])
	_, exists := opts["out"]
	a.False(exists)
	a.Equal("https://user:p%40ss%3Aword@example.com/file.torrent", taskUrl)
}

func TestBuildDownloadOptionsNonHttpSrc(t *testing.T) {
	a := assert.New(t)

	// Torrent source file: aria2 "out" and HTTP credentials must not apply.
	m := newRemoteDownloadTaskForOptions(&RemoteDownloadTaskState{
		SrcFileUri:   "cloudreve://my/file.torrent",
		FileName:     "renamed",
		HTTPUsername: "user",
		HTTPPassword: "pass",
	}, types.DownloaderProviderAria2)

	opts, taskUrl := m.buildDownloadOptions(context.Background(), nil, "https://slave.example.com/entity/1")
	_, hasOut := opts["out"]
	a.False(hasOut)
	_, hasUser := opts["http-user"]
	a.False(hasUser)
	a.Equal("https://slave.example.com/entity/1", taskUrl)

	// Magnet link: same for aria2.
	m = newRemoteDownloadTaskForOptions(&RemoteDownloadTaskState{
		SrcUri:       "magnet:?xt=urn:btih:abc",
		FileName:     "renamed",
		HTTPUsername: "user",
	}, types.DownloaderProviderAria2)
	opts, _ = m.buildDownloadOptions(context.Background(), nil, "magnet:?xt=urn:btih:abc")
	_, hasOut = opts["out"]
	a.False(hasOut)
	_, hasUser = opts["http-user"]
	a.False(hasUser)
}

func TestBuildDownloadOptionsNoExtras(t *testing.T) {
	a := assert.New(t)
	m := newRemoteDownloadTaskForOptions(&RemoteDownloadTaskState{
		SrcUri: "https://example.com/file.zip",
	}, types.DownloaderProviderAria2)

	base := map[string]interface{}{"k": "v"}
	opts, taskUrl := m.buildDownloadOptions(context.Background(), base, "https://example.com/file.zip")
	a.Equal("v", opts["k"])
	a.Equal("https://example.com/file.zip", taskUrl)
}

func TestBuildDownloadOptionsHeaders(t *testing.T) {
	a := assert.New(t)

	// aria2: arbitrary headers pass through as a list.
	m := newRemoteDownloadTaskForOptions(&RemoteDownloadTaskState{
		SrcUri:      "https://example.com/f.zip",
		HTTPHeaders: []string{"Cookie: sid=abc", "Referer: https://example.com/"},
	}, types.DownloaderProviderAria2)
	opts, _ := m.buildDownloadOptions(context.Background(), nil, "https://example.com/f.zip")
	a.Equal([]string{"Cookie: sid=abc", "Referer: https://example.com/"}, opts["header"])

	// qBittorrent: only the Cookie line maps onto the cookie field.
	m = newRemoteDownloadTaskForOptions(&RemoteDownloadTaskState{
		SrcUri:      "https://example.com/f.torrent",
		HTTPHeaders: []string{"Referer: https://x/", "Cookie: sid=abc"},
	}, types.DownloaderProviderQBittorrent)
	opts, _ = m.buildDownloadOptions(context.Background(), nil, "https://example.com/f.torrent")
	a.Equal("sid=abc", opts["cookie"])
	_, hasHeader := opts["header"]
	a.False(hasHeader)
}

func TestHasEarlyTransferCandidates(t *testing.T) {
	a := assert.New(t)
	m := &RemoteDownloadTask{state: &RemoteDownloadTaskState{}}

	status := &downloader.TaskStatus{Files: []downloader.TaskFile{
		{Index: 0, Selected: true, Progress: 1},
		{Index: 1, Selected: true, Progress: 0.5},
		{Index: 2, Selected: false, Progress: 1},
	}}
	a.True(m.hasEarlyTransferCandidates(status))

	m.state.Transferred = map[int]interface{}{0: struct{}{}}
	a.False(m.hasEarlyTransferCandidates(status))

	status.Files[1].Progress = 1
	a.True(m.hasEarlyTransferCandidates(status))
}

func TestNewRemoteDownloadTaskSanitizesFileName(t *testing.T) {
	a := assert.New(t)
	tsk, err := NewRemoteDownloadTask(context.Background(), "https://example.com/f", "", "cloudreve://my/dst", &RemoteDownloadTaskOption{
		FileName: "../../etc/passwd",
	})
	a.NoError(err)

	state := &RemoteDownloadTaskState{}
	a.NoError(json.Unmarshal([]byte(tsk.(*RemoteDownloadTask).Task.PrivateState), state))
	a.Equal(".._.._etc_passwd", state.FileName)
}

func TestPickProviderNode(t *testing.T) {
	caps := &boolset.BooleanSet{}
	boolset.Set(types.NodeCapabilityRemoteDownload, true, caps)

	nodes := []*ent.Node{
		{ID: 3, Capabilities: caps, Settings: &types.NodeSetting{Provider: types.DownloaderProviderQBittorrent}},
		{ID: 1, Capabilities: caps, Settings: &types.NodeSetting{Provider: types.DownloaderProviderAria2}},
		{ID: 2, Capabilities: caps, Settings: &types.NodeSetting{Provider: types.DownloaderProviderAria2}},
		{ID: 4, Capabilities: nil, Settings: &types.NodeSetting{Provider: types.DownloaderProviderAria2}},
		{ID: 5, Capabilities: caps, Settings: nil},
	}

	assert.Equal(t, 1, PickProviderNode(nodes, string(types.DownloaderProviderAria2)))
	assert.Equal(t, 3, PickProviderNode(nodes, string(types.DownloaderProviderQBittorrent)))
	assert.Equal(t, 0, PickProviderNode(nodes, "deluge"))
	assert.Equal(t, 0, PickProviderNode(nil, string(types.DownloaderProviderAria2)))
}
