package claude

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// A Teams member's setup becomes CLI flags and private files; a changed key means "restart before the next prompt".
func TestCrewArgsWriteFilesAndFlags(t *testing.T) {
	home := t.TempDir()
	m := NewManager(home, home, "")
	id := "123e4567-e89b-12d3-a456-426614174000"
	none := []string{}
	c := &CrewSpawn{
		Key:                "k1",
		AppendSystemPrompt: "You are Raj.",
		McpServers:         map[string]json.RawMessage{"team": json.RawMessage(`{"type":"http","url":"http://127.0.0.1:1/team/s/x"}`)},
		StrictMcp:          true,
		Tools:              &none,
		AllowedTools:       []string{"mcp__team"},
		AddDirs:            []string{home, filepath.Join(home, "missing")},
	}
	args, err := m.crewArgs(id, c)
	if err != nil {
		t.Fatal(err)
	}
	joined := strings.Join(args, " ")
	for _, want := range []string{"--append-system-prompt-file", "--mcp-config", "--strict-mcp-config", "--tools ", "--allowedTools mcp__team", "--add-dir " + home} {
		if !strings.Contains(joined, want) {
			t.Fatalf("missing %q in %v", want, args)
		}
	}
	if strings.Contains(joined, "missing") {
		t.Fatalf("a folder that does not exist was added: %v", args)
	}
	dir := m.crewDir(id)
	for _, f := range []string{"prompt.md", "mcp.json"} {
		fi, err := os.Stat(filepath.Join(dir, f))
		if err != nil {
			t.Fatal(err)
		}
		if fi.Mode().Perm() != 0o600 {
			t.Fatalf("%s mode %v", f, fi.Mode().Perm())
		}
	}
	data, _ := os.ReadFile(filepath.Join(dir, "mcp.json"))
	if !strings.Contains(string(data), `"mcpServers"`) || !strings.Contains(string(data), "/team/s/x") {
		t.Fatalf("mcp.json: %s", data)
	}
	if crewKeyOf(c) != "k1" || crewKeyOf(nil) != "" {
		t.Fatal("crew key")
	}
	m.removeCrewFiles(id)
	if _, err := os.Stat(dir); !os.IsNotExist(err) {
		t.Fatal("files left after removal")
	}
}

// A Planning Model gets only local read/search tools and no inherited user MCP servers.
func TestPlanningCrewArgsExposeOnlyReadToolsAndNoUserMcp(t *testing.T) {
	home := t.TempDir()
	m := NewManager(home, home, "")
	readOnly := []string{"Read", "Grep", "Glob"}
	c := &CrewSpawn{
		Key:       "planning-read-only",
		StrictMcp: true,
		Tools:     &readOnly,
	}
	args, err := m.crewArgs("123e4567-e89b-12d3-a456-426614174010", c)
	if err != nil {
		t.Fatal(err)
	}
	toolsAt := -1
	for i, arg := range args {
		if arg == "--tools" {
			toolsAt = i
		}
		if arg == "--mcp-config" || arg == "--allowedTools" {
			t.Fatalf("planning session unexpectedly enabled MCP tools: %v", args)
		}
	}
	if toolsAt < 0 || toolsAt+1 >= len(args) || args[toolsAt+1] != "Read,Grep,Glob" {
		t.Fatalf("unexpected builtin planning tool set: %q", args)
	}
	for _, forbidden := range []string{"Bash", "Write", "Edit", "Task", "WebFetch", "WebSearch"} {
		if strings.Contains(args[toolsAt+1], forbidden) {
			t.Fatalf("planning session exposes forbidden tool %q: %q", forbidden, args[toolsAt+1])
		}
	}
	if !planningHasArg(args, "--strict-mcp-config") {
		t.Fatalf("strict MCP isolation was not enabled: %q", args)
	}
}

func planningHasArg(args []string, want string) bool {
	for _, arg := range args {
		if arg == want {
			return true
		}
	}
	return false
}

// bridge_config merges the setup; an empty key removes it.
func TestConfigureCrew(t *testing.T) {
	home := t.TempDir()
	m := NewManager(home, home, "")
	s := &Session{ID: "123e4567-e89b-12d3-a456-426614174001", mgr: m}
	s.Configure(SpawnOptions{Crew: &CrewSpawn{Key: "a", AppendSystemPrompt: "x"}})
	if s.opts.Crew == nil || s.opts.Crew.Key != "a" {
		t.Fatal("crew not set")
	}
	s.Configure(SpawnOptions{Model: "sonnet"})
	if s.opts.Crew == nil {
		t.Fatal("a config without crew removed it")
	}
	s.Configure(SpawnOptions{Crew: &CrewSpawn{Key: ""}})
	if s.opts.Crew != nil {
		t.Fatal("empty key did not remove the crew setup")
	}
}
