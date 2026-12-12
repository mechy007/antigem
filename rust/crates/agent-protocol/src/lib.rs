#![forbid(unsafe_code)]

//! Provider-neutral collaboration contracts. Provider adapters translate their native
//! messages into these records; they do not leak provider-specific session formats here.

use antigem_core::{StableId, TimestampMillis};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::fmt;

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AgentCapability {
    Research,
    Planning,
    SoftwareEngineering,
    InterfaceDesign,
    DataAnalysis,
    MediaProduction,
    TestExecution,
    SecurityReview,
    Documentation,
    ReleaseEngineering,
    GitHubOperations,
    ToolExecution,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AgentAvailability {
    Available,
    Busy,
    RateLimited,
    Unavailable,
    Disabled,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct AgentDescriptor {
    pub id: StableId,
    pub provider_id: String,
    pub model_id: String,
    pub display_name: String,
    pub capabilities: Vec<AgentCapability>,
    pub availability: AgentAvailability,
    /// None means the adapter does not expose a trustworthy context-window value.
    pub context_window_tokens: Option<u64>,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TaskStatus {
    Pending,
    Ready,
    Running,
    AwaitingApproval,
    Verifying,
    Blocked,
    Completed,
    Failed,
    Cancelled,
}

impl TaskStatus {
    pub fn is_terminal(&self) -> bool {
        matches!(self, Self::Completed | Self::Cancelled)
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct Task {
    pub id: StableId,
    pub title: String,
    pub objective: String,
    pub dependencies: Vec<StableId>,
    pub assigned_agents: Vec<StableId>,
    pub status: TaskStatus,
    pub updated_at_ms: TimestampMillis,
}

impl Task {
    pub fn transition(
        &mut self,
        next: TaskStatus,
        now_ms: TimestampMillis,
    ) -> Result<(), TransitionError> {
        use TaskStatus::*;

        let allowed = matches!(
            (&self.status, &next),
            (Pending, Ready | Blocked | Cancelled)
                | (Ready, Running | AwaitingApproval | Blocked | Cancelled)
                | (
                    Running,
                    AwaitingApproval | Verifying | Blocked | Failed | Cancelled
                )
                | (AwaitingApproval, Ready | Running | Blocked | Cancelled)
                | (Verifying, Completed | Ready | Failed | Blocked | Cancelled)
                | (Blocked, Ready | Cancelled)
                | (Failed, Ready | Cancelled)
        );

        if !allowed {
            return Err(TransitionError {
                from: self.status.clone(),
                to: next,
            });
        }

        self.status = next;
        self.updated_at_ms = now_ms;
        Ok(())
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TransitionError {
    pub from: TaskStatus,
    pub to: TaskStatus,
}

impl fmt::Display for TransitionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "invalid task transition: {:?} -> {:?}",
            self.from, self.to
        )
    }
}

impl std::error::Error for TransitionError {}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum DependencyGraphError {
    DuplicateTaskId(String),
    MissingDependency {
        task_id: String,
        dependency_id: String,
    },
    CycleDetected(String),
}

/// Rejects duplicate IDs, missing references and cycles before a task graph is scheduled.
/// Uses an iterative topological pass so large or hostile graphs cannot exhaust the call stack.
pub fn validate_dependency_graph(tasks: &[Task]) -> Result<(), DependencyGraphError> {
    let mut graph: HashMap<String, Vec<String>> = HashMap::new();

    for task in tasks {
        let id = task.id.as_str().to_owned();
        if graph.contains_key(&id) {
            return Err(DependencyGraphError::DuplicateTaskId(id));
        }
        graph.insert(
            id,
            task.dependencies
                .iter()
                .map(|dependency| dependency.as_str().to_owned())
                .collect(),
        );
    }

    for (task_id, dependencies) in &graph {
        for dependency_id in dependencies {
            if !graph.contains_key(dependency_id) {
                return Err(DependencyGraphError::MissingDependency {
                    task_id: task_id.clone(),
                    dependency_id: dependency_id.clone(),
                });
            }
        }
    }

    // A task's indegree is the number of tasks it depends on. Processing dependency-free
    // tasks decrements the indegree of their dependents.
    let mut remaining_dependencies: HashMap<String, usize> = HashMap::new();
    let mut dependents: HashMap<String, Vec<String>> = HashMap::new();

    for (task_id, dependencies) in &graph {
        remaining_dependencies.insert(task_id.clone(), dependencies.len());
        for dependency_id in dependencies {
            dependents
                .entry(dependency_id.clone())
                .or_default()
                .push(task_id.clone());
        }
    }

    let mut ready = VecDeque::new();
    for (task_id, count) in &remaining_dependencies {
        if *count == 0 {
            ready.push_back(task_id.clone());
        }
    }

    let mut processed = 0_usize;
    while let Some(task_id) = ready.pop_front() {
        processed += 1;
        if let Some(children) = dependents.get(&task_id) {
            for child_id in children {
                let count = remaining_dependencies
                    .get_mut(child_id)
                    .expect("every dependent must have an indegree");
                *count -= 1;
                if *count == 0 {
                    ready.push_back(child_id.clone());
                }
            }
        }
    }

    if processed != graph.len() {
        let cycle_member = remaining_dependencies
            .iter()
            .find_map(|(task_id, count)| (*count > 0).then_some(task_id.clone()))
            .unwrap_or_default();
        return Err(DependencyGraphError::CycleDetected(cycle_member));
    }

    Ok(())
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum WorkPhase {
    IndependentAnalysis,
    Collaboration,
    PeerReview,
    Debate,
    Decision,
    Execution,
    Verification,
    Delivery,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MessageKind {
    Analysis,
    HelpRequest,
    Review,
    Challenge,
    Evidence,
    Decision,
    ImplementationUpdate,
    VerificationResult,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct CollaborationMessage {
    pub id: StableId,
    pub project_id: StableId,
    pub task_id: Option<StableId>,
    pub sender_id: StableId,
    pub recipient_ids: Vec<StableId>,
    pub phase: WorkPhase,
    pub kind: MessageKind,
    /// Keep large code, logs and documents as artifact references instead of duplicating them in every prompt.
    pub body: String,
    pub artifact_ids: Vec<StableId>,
    pub created_at_ms: TimestampMillis,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct EvidenceReference {
    pub id: StableId,
    pub description: String,
    pub artifact_id: Option<StableId>,
    pub source_uri: Option<String>,
    pub sha256: Option<String>,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct DecisionRecord {
    pub id: StableId,
    pub project_id: StableId,
    pub task_id: Option<StableId>,
    pub chosen_option: String,
    pub rationale: String,
    pub evidence: Vec<EvidenceReference>,
    pub unresolved_dissent: Vec<String>,
    pub decided_at_ms: TimestampMillis,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn id(value: &str) -> StableId {
        StableId::new(value).expect("valid test ID")
    }

    fn task(name: &str, dependencies: &[&str]) -> Task {
        Task {
            id: id(name),
            title: name.to_owned(),
            objective: String::new(),
            dependencies: dependencies.iter().map(|value| id(value)).collect(),
            assigned_agents: Vec::new(),
            status: TaskStatus::Pending,
            updated_at_ms: 0,
        }
    }

    #[test]
    fn task_lifecycle_rejects_skipping_verification() {
        let mut task = task("build", &[]);
        assert!(task.transition(TaskStatus::Ready, 1).is_ok());
        assert!(task.transition(TaskStatus::Running, 2).is_ok());
        assert!(task.transition(TaskStatus::Completed, 3).is_err());
        assert_eq!(task.status, TaskStatus::Running);
    }

    #[test]
    fn task_lifecycle_allows_verified_completion() {
        let mut task = task("build", &[]);
        task.transition(TaskStatus::Ready, 1).unwrap();
        task.transition(TaskStatus::Running, 2).unwrap();
        task.transition(TaskStatus::Verifying, 3).unwrap();
        task.transition(TaskStatus::Completed, 4).unwrap();
        assert!(task.status.is_terminal());
        assert_eq!(task.updated_at_ms, 4);
    }

    #[test]
    fn dependency_graph_rejects_missing_dependencies_and_cycles() {
        assert!(matches!(
            validate_dependency_graph(&[task("a", &["missing"])]),
            Err(DependencyGraphError::MissingDependency { .. })
        ));
        assert!(matches!(
            validate_dependency_graph(&[task("a", &["b"]), task("b", &["a"])]),
            Err(DependencyGraphError::CycleDetected(_))
        ));
        assert!(validate_dependency_graph(&[task("a", &[]), task("b", &["a"])]).is_ok());
    }
}
