package main

import (
	"bytes"
	"context"
	"os"
	"strings"
	"testing"
)

func TestVolumeBackupAndRestore(t *testing.T) {
	volumesDir = t.TempDir()
	defer func() { volumesDir = "/data/docker/volumes" }()
	os.MkdirAll(volumesDir+"/db/_data/sub", 0o755)
	os.WriteFile(volumesDir+"/db/_data/sub/a", []byte("one"), 0o640)
	os.Symlink("sub/a", volumesDir+"/db/_data/link")
	dir, err := volumeDir("db")
	if err != nil {
		t.Fatal(err)
	}
	var file bytes.Buffer
	if err := packVolume(context.Background(), dir, &file); err != nil {
		t.Skip("no usable tar here: ", err)
	}
	read := func() string { b, _ := os.ReadFile(dir + "/_data/link"); return string(b) }
	os.WriteFile(dir+"/_data/sub/a", []byte("two"), 0o640)
	os.WriteFile(dir+"/_data/extra", nil, 0o644)

	// A damaged file changes nothing and leaves nothing behind.
	for _, bad := range [][]byte{[]byte("not a backup"), file.Bytes()[:file.Len()/2], nil} {
		if unpackVolume(context.Background(), dir, bytes.NewReader(bad)) == nil {
			t.Error("a damaged file was accepted")
		}
	}
	if _, err := os.Stat(dir + "/_new"); read() != "two" || err == nil {
		t.Error("a failed restore changed something")
	}
	if err := unpackVolume(context.Background(), dir, bytes.NewReader(file.Bytes())); err != nil {
		t.Fatal(err)
	}
	if err := swapVolume(dir); err != nil || read() != "one" {
		t.Error(err, read())
	}
	if _, err := os.Stat(dir + "/_data/extra"); err == nil {
		t.Error("files from after the backup are still there")
	}
	// Losing power between the two renames.
	os.Rename(dir+"/_data", dir+"/_old")
	mendVolumes()
	if read() != "one" {
		t.Error("the old files were not put back")
	}
}

func TestVolumeNames(t *testing.T) {
	for _, n := range []string{"", "..", "../x", "a/b", strings.Repeat("-", 3)} {
		if _, err := volumeDir(n); err == nil {
			t.Errorf("%q was accepted", n)
		}
	}
}
