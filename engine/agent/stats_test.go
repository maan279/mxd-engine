package main

import (
	"os"
	"testing"
)

func TestUseIsReadFromControlGroups(t *testing.T) {
	d := t.TempDir()
	os.Mkdir(d+"/abc", 0o755)
	for f, s := range map[string]string{"memory.current": "1000\n", "memory.stat": "anon 5\ninactive_file 400\n", "cpu.stat": "usage_usec 77\nuser_usec 7\n"} {
		os.WriteFile(d+"/abc/"+f, []byte(s), 0o644)
	}
	os.WriteFile(d+"/cpu.stat", nil, 0o644)
	if u := containerUses(d); len(u) != 1 || u["abc"] != (containerUse{600, 77}) {
		t.Error(u)
	}
}
