#![forbid(unsafe_code)]

//! Portable project, JSON Canvas, card and flow manifests.
//!
//! Unknown JSON Canvas properties are retained to avoid destroying fields created by
//! other compatible editors. File references are relative workspace paths, not raw URLs.

use antigem_core::StableId;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, VecDeque};
use std::fmt;
use std::io;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(try_from = "String", into = "String")]
pub struct WorkspacePath(String);

impl WorkspacePath {
    pub fn new(value: impl Into<String>) -> Result<Self, WorkspacePathError> {
        let value = value.into();
        if value.trim().is_empty() {
            return Err(WorkspacePathError::Empty);
        }
        if value.starts_with('/') || value.starts_with('\\') || value.contains(':') {
            return Err(WorkspacePathError::AbsoluteOrQualified);
        }
        if value.chars().any(char::is_control) {
            return Err(WorkspacePathError::ControlCharacter);
        }
        if value.contains('\\') {
            return Err(WorkspacePathError::BackslashNotNormalized);
        }
        if value
            .split('/')
            .any(|part| part.is_empty() || part == "." || part == "..")
        {
            return Err(WorkspacePathError::TraversalOrEmptyComponent);
        }
        Ok(Self(value))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }

    /// Resolve an existing workspace file while rejecting symlinks that escape [root].
    /// Callers must use this instead of joining untrusted paths directly.
    pub fn resolve_existing_under(&self, root: &Path) -> io::Result<PathBuf> {
        let canonical_root = root.canonicalize()?;
        let candidate = canonical_root.join(&self.0);
        let resolved = candidate.canonicalize()?;
        if !resolved.starts_with(&canonical_root) {
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "workspace path resolves outside its root",
            ));
        }
        Ok(resolved)
    }

    /// Resolve a new-file destination after canonicalizing its existing parent directory.
    /// This blocks a workspace symlink from redirecting writes outside the project root.
    pub fn resolve_new_file_under(&self, root: &Path) -> io::Result<PathBuf> {
        let canonical_root = root.canonicalize()?;
        let relative = Path::new(&self.0);
        let file_name = relative.file_name().ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::InvalidInput,
                "workspace destination has no file name",
            )
        })?;
        let parent = relative.parent().unwrap_or_else(|| Path::new(""));
        let canonical_parent = canonical_root.join(parent).canonicalize()?;
        if !canonical_parent.starts_with(&canonical_root) {
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "workspace destination parent resolves outside its root",
            ));
        }

        let candidate = canonical_parent.join(file_name);
        match std::fs::symlink_metadata(&candidate) {
            Ok(metadata) if metadata.file_type().is_symlink() => Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "workspace destination must not be a symbolic link",
            )),
            Ok(_) => {
                let resolved = candidate.canonicalize()?;
                if !resolved.starts_with(&canonical_root) {
                    return Err(io::Error::new(
                        io::ErrorKind::PermissionDenied,
                        "workspace destination resolves outside its root",
                    ));
                }
                Ok(resolved)
            }
            Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(candidate),
            Err(error) => Err(error),
        }
    }
}

impl TryFrom<String> for WorkspacePath {
    type Error = WorkspacePathError;

    fn try_from(value: String) -> Result<Self, Self::Error> {
        Self::new(value)
    }
}

impl From<WorkspacePath> for String {
    fn from(value: WorkspacePath) -> Self {
        value.0
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum WorkspacePathError {
    Empty,
    AbsoluteOrQualified,
    ControlCharacter,
    BackslashNotNormalized,
    TraversalOrEmptyComponent,
}

impl fmt::Display for WorkspacePathError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for WorkspacePathError {}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ProjectKind {
    Software,
    Website,
    Game,
    Media,
    Data,
    Research,
    Automation,
    Document,
    General,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct GitRepositoryLink {
    pub host: String,
    pub owner: String,
    pub repository: String,
    pub default_branch: Option<String>,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct ProjectManifest {
    pub schema_version: u32,
    pub id: StableId,
    pub name: String,
    pub kind: ProjectKind,
    pub root: WorkspacePath,
    pub git: Option<GitRepositoryLink>,
    pub created_at_ms: u64,
    pub updated_at_ms: u64,
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct CanvasDocument {
    #[serde(default)]
    pub nodes: Vec<CanvasNode>,
    #[serde(default)]
    pub edges: Vec<CanvasEdge>,
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct CanvasNode {
    pub id: String,
    #[serde(rename = "type")]
    pub kind: String,
    pub x: i64,
    pub y: i64,
    pub width: u64,
    pub height: u64,
    pub text: Option<String>,
    pub file: Option<String>,
    pub url: Option<String>,
    pub label: Option<String>,
    pub color: Option<String>,
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CanvasEdge {
    pub id: String,
    pub from_node: String,
    pub to_node: String,
    pub from_side: Option<String>,
    pub to_side: Option<String>,
    pub from_end: Option<String>,
    pub to_end: Option<String>,
    pub label: Option<String>,
    pub color: Option<String>,
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum CanvasValidationError {
    EmptyId,
    DuplicateNodeId(String),
    DuplicateEdgeId(String),
    InvalidGeometry(String),
    MissingNodeReference {
        edge_id: String,
        node_id: String,
    },
    UnsafeFileReference {
        node_id: String,
        reason: WorkspacePathError,
    },
}

impl CanvasDocument {
    pub fn validate(&self) -> Result<(), CanvasValidationError> {
        let mut node_ids = std::collections::HashSet::new();
        for node in &self.nodes {
            if node.id.trim().is_empty() {
                return Err(CanvasValidationError::EmptyId);
            }
            if !node_ids.insert(node.id.clone()) {
                return Err(CanvasValidationError::DuplicateNodeId(node.id.clone()));
            }
            if node.width == 0 || node.height == 0 {
                return Err(CanvasValidationError::InvalidGeometry(node.id.clone()));
            }
            if node.kind == "file" {
                let file = node.file.as_deref().unwrap_or_default();
                WorkspacePath::new(file.to_owned()).map_err(|reason| {
                    CanvasValidationError::UnsafeFileReference {
                        node_id: node.id.clone(),
                        reason,
                    }
                })?;
            }
        }

        let mut edge_ids = std::collections::HashSet::new();
        for edge in &self.edges {
            if edge.id.trim().is_empty() {
                return Err(CanvasValidationError::EmptyId);
            }
            if !edge_ids.insert(edge.id.clone()) {
                return Err(CanvasValidationError::DuplicateEdgeId(edge.id.clone()));
            }
            for node_id in [&edge.from_node, &edge.to_node] {
                if !node_ids.contains(node_id) {
                    return Err(CanvasValidationError::MissingNodeReference {
                        edge_id: edge.id.clone(),
                        node_id: node_id.clone(),
                    });
                }
            }
        }
        Ok(())
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CardCapability {
    WorkspaceRead,
    WorkspaceWrite,
    Network,
    Clipboard,
    Notifications,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct CardManifest {
    pub id: StableId,
    pub version: String,
    pub entrypoint: WorkspacePath,
    #[serde(default)]
    pub capabilities: Vec<CardCapability>,
    #[serde(default)]
    pub network_hosts: Vec<String>,
}

impl CardManifest {
    pub fn validate(&self) -> Result<(), CardValidationError> {
        if self.version.trim().is_empty() {
            return Err(CardValidationError::EmptyVersion);
        }
        if self.network_hosts.iter().any(|host| {
            host.trim().is_empty()
                || host.contains("://")
                || host.contains('/')
                || host.contains('*')
                || host.chars().any(char::is_control)
        }) {
            return Err(CardValidationError::InvalidNetworkHost);
        }
        if !self.network_hosts.is_empty() && !self.capabilities.contains(&CardCapability::Network) {
            return Err(CardValidationError::NetworkHostWithoutCapability);
        }
        Ok(())
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum CardValidationError {
    EmptyVersion,
    InvalidNetworkHost,
    NetworkHostWithoutCapability,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum FlowStepKind {
    Chat,
    Note,
    Card,
    WebPage,
    Terminal,
    Tool,
    Agent,
    ManualApproval,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FlowStep {
    pub id: StableId,
    pub title: String,
    pub kind: FlowStepKind,
    #[serde(default)]
    pub depends_on: Vec<StableId>,
    #[serde(default)]
    pub config: BTreeMap<String, Value>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FlowDefinition {
    pub id: StableId,
    pub name: String,
    pub steps: Vec<FlowStep>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum FlowValidationError {
    DuplicateStep(String),
    MissingDependency { step: String, dependency: String },
    CycleDetected(String),
}

impl FlowDefinition {
    pub fn validate(&self) -> Result<(), FlowValidationError> {
        let mut graph: HashMap<String, Vec<String>> = HashMap::new();
        for step in &self.steps {
            let id = step.id.as_str().to_owned();
            if graph.contains_key(&id) {
                return Err(FlowValidationError::DuplicateStep(id));
            }
            graph.insert(
                id,
                step.depends_on
                    .iter()
                    .map(|dependency| dependency.as_str().to_owned())
                    .collect(),
            );
        }

        let mut indegree: HashMap<String, usize> = HashMap::new();
        let mut dependents: HashMap<String, Vec<String>> = HashMap::new();
        for (step, dependencies) in &graph {
            indegree.insert(step.clone(), dependencies.len());
            for dependency in dependencies {
                if !graph.contains_key(dependency) {
                    return Err(FlowValidationError::MissingDependency {
                        step: step.clone(),
                        dependency: dependency.clone(),
                    });
                }
                dependents
                    .entry(dependency.clone())
                    .or_default()
                    .push(step.clone());
            }
        }

        let mut ready = VecDeque::new();
        for (step, count) in &indegree {
            if *count == 0 {
                ready.push_back(step.clone());
            }
        }
        let mut visited = 0;
        while let Some(step) = ready.pop_front() {
            visited += 1;
            if let Some(children) = dependents.get(&step) {
                for child in children {
                    let count = indegree.get_mut(child).expect("dependent step must exist");
                    *count -= 1;
                    if *count == 0 {
                        ready.push_back(child.clone());
                    }
                }
            }
        }
        if visited != graph.len() {
            let cycle = indegree
                .iter()
                .find_map(|(step, count)| (*count > 0).then_some(step.clone()))
                .unwrap_or_default();
            return Err(FlowValidationError::CycleDetected(cycle));
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn node(id: &str, kind: &str, file: Option<&str>) -> CanvasNode {
        CanvasNode {
            id: id.into(),
            kind: kind.into(),
            x: 0,
            y: 0,
            width: 320,
            height: 180,
            text: None,
            file: file.map(str::to_owned),
            url: None,
            label: None,
            color: None,
            extra: BTreeMap::new(),
        }
    }

    #[test]
    fn json_canvas_keeps_unknown_properties_when_round_tripped() {
        let input = r#"{
          "nodes":[{"id":"n1","type":"text","x":1,"y":2,"width":320,"height":180,"text":"Hello","customMorphyLikeField":{"keep":true}}],
          "edges":[],
          "workspaceExtension":{"version":2}
        }"#;
        let canvas: CanvasDocument = serde_json::from_str(input).unwrap();
        canvas.validate().unwrap();
        let value = serde_json::to_value(canvas).unwrap();
        assert_eq!(value["nodes"][0]["customMorphyLikeField"]["keep"], true);
        assert_eq!(value["workspaceExtension"]["version"], 2);
    }

    #[test]
    fn canvas_rejects_path_traversal_and_broken_edges() {
        let mut canvas = CanvasDocument {
            nodes: vec![node("file", "file", Some("../secrets.txt"))],
            edges: vec![],
            extra: BTreeMap::new(),
        };
        assert!(matches!(
            canvas.validate(),
            Err(CanvasValidationError::UnsafeFileReference { .. })
        ));

        canvas.nodes = vec![node("a", "text", None)];
        canvas.edges = vec![CanvasEdge {
            id: "e1".into(),
            from_node: "a".into(),
            to_node: "missing".into(),
            from_side: None,
            to_side: None,
            from_end: None,
            to_end: None,
            label: None,
            color: None,
            extra: BTreeMap::new(),
        }];
        assert!(matches!(
            canvas.validate(),
            Err(CanvasValidationError::MissingNodeReference { .. })
        ));
    }

    #[test]
    fn workspace_paths_reject_absolute_and_parent_segments() {
        assert!(WorkspacePath::new("src/main.rs").is_ok());
        assert!(WorkspacePath::new("../outside").is_err());
        assert!(WorkspacePath::new("/tmp/outside").is_err());
        assert!(WorkspacePath::new("C:/outside").is_err());
    }

    #[test]
    fn flow_validation_rejects_cycles_and_accepts_a_dag() {
        let step = |id: &str, depends_on: &[&str]| FlowStep {
            id: StableId::new(id).unwrap(),
            title: id.to_owned(),
            kind: FlowStepKind::Agent,
            depends_on: depends_on
                .iter()
                .map(|dep| StableId::new(*dep).unwrap())
                .collect(),
            config: BTreeMap::new(),
        };
        let flow = FlowDefinition {
            id: StableId::new("flow").unwrap(),
            name: "demo".into(),
            steps: vec![step("a", &["b"]), step("b", &["a"])],
        };
        assert!(matches!(
            flow.validate(),
            Err(FlowValidationError::CycleDetected(_))
        ));
        let dag = FlowDefinition {
            id: StableId::new("flow").unwrap(),
            name: "demo".into(),
            steps: vec![step("a", &[]), step("b", &["a"])],
        };
        assert!(dag.validate().is_ok());
    }

    #[cfg(unix)]
    #[test]
    fn workspace_file_resolution_rejects_symlink_escape_for_reads_and_writes() {
        use std::os::unix::fs::symlink;
        use std::{fs, time::SystemTime};

        let unique = SystemTime::now()
            .duration_since(SystemTime::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let temp = std::env::temp_dir().join(format!(
            "antigem-workspace-path-{}-{unique}",
            std::process::id()
        ));
        let workspace = temp.join("workspace");
        let outside = temp.join("outside");
        fs::create_dir_all(&workspace).unwrap();
        fs::create_dir_all(&outside).unwrap();
        fs::write(workspace.join("inside.txt"), "inside").unwrap();
        fs::write(outside.join("secret.txt"), "secret").unwrap();

        let valid = WorkspacePath::new("inside.txt").unwrap();
        assert_eq!(
            valid.resolve_existing_under(&workspace).unwrap(),
            workspace.join("inside.txt").canonicalize().unwrap()
        );

        symlink(&outside, workspace.join("escape")).unwrap();
        let read_escape = WorkspacePath::new("escape/secret.txt").unwrap();
        assert_eq!(
            read_escape
                .resolve_existing_under(&workspace)
                .unwrap_err()
                .kind(),
            io::ErrorKind::PermissionDenied
        );

        let write_escape = WorkspacePath::new("escape/new.txt").unwrap();
        assert_eq!(
            write_escape
                .resolve_new_file_under(&workspace)
                .unwrap_err()
                .kind(),
            io::ErrorKind::PermissionDenied
        );

        symlink(outside.join("missing.txt"), workspace.join("dangling")).unwrap();
        let dangling_destination = WorkspacePath::new("dangling").unwrap();
        assert_eq!(
            dangling_destination
                .resolve_new_file_under(&workspace)
                .unwrap_err()
                .kind(),
            io::ErrorKind::PermissionDenied
        );

        fs::remove_dir_all(temp).unwrap();
    }

    #[test]
    fn workspace_new_file_resolution_returns_a_path_under_the_canonical_root() {
        use std::{fs, time::SystemTime};

        let unique = SystemTime::now()
            .duration_since(SystemTime::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let root = std::env::temp_dir().join(format!(
            "antigem-workspace-new-{}-{unique}",
            std::process::id()
        ));
        fs::create_dir_all(root.join("workspace")).unwrap();
        let path = WorkspacePath::new("workspace/new.txt").unwrap();
        let resolved = path.resolve_new_file_under(&root).unwrap();
        assert!(resolved.starts_with(root.canonicalize().unwrap()));
        assert!(!resolved.exists());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn morphy_style_workspace_project_and_canvas_template_validate() {
        let project: ProjectManifest = serde_json::from_str(include_str!(
            "../../../../templates/morphy-style-workspace/project.json"
        ))
        .expect("sample project manifest must match the workspace schema");
        assert_eq!(project.name, "Universal creation project");
        assert_eq!(project.kind, ProjectKind::General);

        let canvas: CanvasDocument = serde_json::from_str(include_str!(
            "../../../../templates/morphy-style-workspace/canvases/main.canvas"
        ))
        .expect("sample canvas must deserialize");
        canvas
            .validate()
            .expect("sample canvas references and geometry must be valid");
        assert_eq!(canvas.nodes.len(), 5);
        assert_eq!(canvas.edges.len(), 4);
        assert!(canvas.extra.contains_key("antigem"));
    }

    #[test]
    fn morphy_style_workspace_flow_template_is_a_valid_dependency_graph() {
        let flow: FlowDefinition = serde_json::from_str(include_str!(
            "../../../../templates/morphy-style-workspace/flows/build-and-verify.flow.json"
        ))
        .expect("sample flow must deserialize");
        flow.validate()
            .expect("sample flow must have a valid dependency graph");
        assert_eq!(flow.steps.len(), 5);
        assert_eq!(
            flow.steps.last().unwrap().kind,
            FlowStepKind::ManualApproval
        );
    }

    #[test]
    fn cards_need_explicit_network_capability_for_allowed_hosts() {
        let card = CardManifest {
            id: StableId::new("dashboard").unwrap(),
            version: "1.0".into(),
            entrypoint: WorkspacePath::new("index.html").unwrap(),
            capabilities: vec![],
            network_hosts: vec!["example.com".into()],
        };
        assert_eq!(
            card.validate(),
            Err(CardValidationError::NetworkHostWithoutCapability)
        );
    }
}
