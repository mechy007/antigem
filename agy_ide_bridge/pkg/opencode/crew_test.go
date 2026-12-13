package opencode

import (
	"encoding/json"
	"testing"
)

func TestPlanningCrewAgentUsesCrewNamespaceAndOnlyReadPermissions(t *testing.T) {
	id := "crew-plan-project-run-123"
	if !crewAgentRe.MatchString(id) {
		t.Fatalf("planning agent ID %q is rejected by the bridge", id)
	}

	raw := json.RawMessage(`{
		"system":"Plan only. Do not execute tasks.",
		"mode":"primary",
		"hidden":true,
		"permissions":[
			{"action":"*","resource":"*","effect":"deny"},
			{"action":"read","resource":"*","effect":"allow"},
			{"action":"glob","resource":"*","effect":"allow"},
			{"action":"grep","resource":"*","effect":"allow"}
		]
	}`)
	doc := crewDoc{
		Agents:  map[string]json.RawMessage{id: raw},
		Servers: map[string]json.RawMessage{},
	}
	config := map[string]interface{}{}
	servers := map[string]json.RawMessage{}
	mergeCrew(config, servers, doc)

	agents, ok := config["agents"].(map[string]json.RawMessage)
	if !ok {
		t.Fatalf("crew agents were not merged into OpenCode config: %#v", config["agents"])
	}
	stored, ok := agents[id]
	if !ok {
		t.Fatalf("isolated Planning Model agent %q was not retained", id)
	}
	var agent struct {
		Permissions []struct {
			Action   string `json:"action"`
			Resource string `json:"resource"`
			Effect   string `json:"effect"`
		} `json:"permissions"`
	}
	if err := json.Unmarshal(stored, &agent); err != nil {
		t.Fatal(err)
	}
	if len(agent.Permissions) != 4 ||
		agent.Permissions[0].Action != "*" ||
		agent.Permissions[0].Resource != "*" ||
		agent.Permissions[0].Effect != "deny" {
		t.Fatalf("Planning Model does not start from deny-all: %#v", agent.Permissions)
	}
	allowed := map[string]bool{}
	for _, permission := range agent.Permissions[1:] {
		if permission.Effect != "allow" || permission.Resource != "*" {
			t.Fatalf("unexpected Planning Model permission: %#v", permission)
		}
		allowed[permission.Action] = true
	}
	for _, action := range []string{"read", "glob", "grep"} {
		if !allowed[action] {
			t.Fatalf("read-only planning action %q is not allowed: %#v", action, allowed)
		}
	}
	for _, forbidden := range []string{"edit", "write", "bash", "shell", "task", "mcp"} {
		if allowed[forbidden] {
			t.Fatalf("execution action %q is unexpectedly allowed: %#v", forbidden, allowed)
		}
	}
	if len(doc.Servers) != 0 || len(servers) != 0 {
		t.Fatalf("planning-only setup unexpectedly registers MCP servers: doc=%#v merged=%#v", doc.Servers, servers)
	}
}
