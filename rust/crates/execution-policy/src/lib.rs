#![forbid(unsafe_code)]

//! One capability and approval policy for agents, plugins, cards, workflows and users.
//!
//! This crate only evaluates policy. A platform adapter must still enforce the decision,
//! isolate execution, record audit events, and revoke or cancel running operations.

use antigem_core::StableId;
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::fmt;

#[derive(Clone, Debug, Eq, Hash, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ActorKind {
    User,
    Agent,
    Plugin,
    Card,
    Workflow,
    RemoteWorker,
}

#[derive(Clone, Debug, Eq, Hash, PartialEq, Serialize, Deserialize)]
pub struct Actor {
    pub id: StableId,
    pub kind: ActorKind,
}

#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Capability {
    WorkspaceRead,
    WorkspaceWrite,
    ProcessExecute,
    NetworkConnect,
    PackageInstall,
    SecretUse,
    GitBranchWrite,
    PullRequestWrite,
    Merge,
    Release,
    Deploy,
    DeviceControl,
    RemoteControl,
    DestructiveDelete,
    ExternalPublish,
    Purchase,
}

#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq, Ord, PartialOrd, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RiskLevel {
    Low,
    Moderate,
    High,
    Critical,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct ActionRequest {
    pub id: StableId,
    pub actor: Actor,
    pub project_id: Option<StableId>,
    /// A stable identifier for the exact resource, e.g. a repository slug or workspace file ID.
    pub resource_id: String,
    pub capability: Capability,
    pub risk: RiskLevel,
    pub reversible: bool,
    pub idempotency_key: Option<String>,
    pub requested_at_ms: u64,
}

impl ActionRequest {
    pub fn validate(&self) -> Result<(), RequestError> {
        if self.resource_id.trim().is_empty() {
            return Err(RequestError::EmptyResource);
        }
        if self.resource_id.len() > 1_024 {
            return Err(RequestError::ResourceTooLong);
        }
        if self.resource_id.chars().any(char::is_control) {
            return Err(RequestError::ControlCharacterInResource);
        }
        if self.idempotency_key.as_ref().is_some_and(|key| {
            key.trim().is_empty() || key.len() > 256 || key.chars().any(char::is_control)
        }) {
            return Err(RequestError::InvalidIdempotencyKey);
        }
        if matches!(
            self.capability,
            Capability::Purchase | Capability::DestructiveDelete
        ) && self.risk < RiskLevel::High
        {
            return Err(RequestError::SensitiveActionMustBeHighRisk);
        }
        Ok(())
    }

    pub fn always_requires_approval(&self) -> bool {
        matches!(
            self.capability,
            Capability::Merge
                | Capability::Release
                | Capability::Deploy
                | Capability::SecretUse
                | Capability::DeviceControl
                | Capability::RemoteControl
                | Capability::DestructiveDelete
                | Capability::ExternalPublish
                | Capability::Purchase
        ) || self.risk >= RiskLevel::Critical
            || (!self.reversible && self.risk >= RiskLevel::High)
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct CapabilityGrant {
    pub actor_id: StableId,
    pub actor_kind: ActorKind,
    pub project_id: Option<StableId>,
    pub resource_id: String,
    pub capability: Capability,
    pub expires_at_ms: Option<u64>,
    pub issued_at_ms: u64,
    pub issued_by_user: bool,
}

impl CapabilityGrant {
    fn matches(&self, request: &ActionRequest) -> bool {
        self.actor_id == request.actor.id
            && self.actor_kind == request.actor.kind
            && self.project_id == request.project_id
            && self.resource_id == request.resource_id
            && self.capability == request.capability
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct ApprovalProof {
    pub request_id: StableId,
    pub actor_id: StableId,
    pub project_id: Option<StableId>,
    pub resource_id: String,
    pub capability: Capability,
    pub approved_at_ms: u64,
    pub expires_at_ms: u64,
    pub approved_by_user: bool,
}

impl ApprovalProof {
    fn matches(&self, request: &ActionRequest, now_ms: u64) -> bool {
        self.request_id == request.id
            && self.actor_id == request.actor.id
            && self.project_id == request.project_id
            && self.resource_id == request.resource_id
            && self.capability == request.capability
            && self.approved_by_user
            && self.approved_at_ms <= now_ms
            && self.expires_at_ms > now_ms
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct Policy {
    /// Risk at or above this level requires explicit approval, regardless of grants.
    pub approval_threshold: RiskLevel,
    /// Capabilities that always require approval even if the request is otherwise low-risk.
    pub always_approval: BTreeSet<Capability>,
    /// A caller must set this to false when it cannot provide a trusted usage/time observation.
    pub allow_unknown_expiry: bool,
}

impl Default for Policy {
    fn default() -> Self {
        Self {
            approval_threshold: RiskLevel::High,
            always_approval: BTreeSet::new(),
            allow_unknown_expiry: false,
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Authorization {
    AllowedByGrant,
    AllowedAfterApproval,
    AwaitingApproval,
    DeniedInvalidRequest(RequestError),
    DeniedNoGrant,
    DeniedExpiredGrant,
    DeniedUntrustedGrant,
    DeniedInvalidGrant,
    DeniedInvalidApproval,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum RequestError {
    EmptyResource,
    ResourceTooLong,
    ControlCharacterInResource,
    InvalidIdempotencyKey,
    SensitiveActionMustBeHighRisk,
}

impl fmt::Display for RequestError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for RequestError {}

/// Evaluate an exact request against an exact actor/project/resource/capability grant.
/// No wildcard or prefix matching is supported; a grant for one path cannot authorize another.
pub fn authorize(
    policy: &Policy,
    request: &ActionRequest,
    grants: &[CapabilityGrant],
    approval: Option<&ApprovalProof>,
    now_ms: u64,
) -> Authorization {
    if let Err(error) = request.validate() {
        return Authorization::DeniedInvalidRequest(error);
    }

    let Some(grant) = grants.iter().find(|grant| grant.matches(request)) else {
        return Authorization::DeniedNoGrant;
    };

    if !grant.issued_by_user {
        return Authorization::DeniedUntrustedGrant;
    }
    if grant.issued_at_ms > now_ms
        || grant
            .expires_at_ms
            .is_some_and(|expiry| expiry <= grant.issued_at_ms)
    {
        return Authorization::DeniedInvalidGrant;
    }

    match grant.expires_at_ms {
        Some(expiry) if expiry <= now_ms => return Authorization::DeniedExpiredGrant,
        None if !policy.allow_unknown_expiry => return Authorization::DeniedExpiredGrant,
        _ => {}
    }

    let needs_approval = request.always_requires_approval()
        || request.risk >= policy.approval_threshold
        || policy.always_approval.contains(&request.capability);

    if !needs_approval {
        return Authorization::AllowedByGrant;
    }

    match approval {
        Some(proof) if proof.matches(request, now_ms) => Authorization::AllowedAfterApproval,
        Some(_) => Authorization::DeniedInvalidApproval,
        None => Authorization::AwaitingApproval,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn id(value: &str) -> StableId {
        StableId::new(value).unwrap()
    }

    fn request(capability: Capability, risk: RiskLevel, reversible: bool) -> ActionRequest {
        ActionRequest {
            id: id("request-1"),
            actor: Actor {
                id: id("agent-1"),
                kind: ActorKind::Agent,
            },
            project_id: Some(id("project-1")),
            resource_id: "workspace/src/main.rs".into(),
            capability,
            risk,
            reversible,
            idempotency_key: Some("write-1".into()),
            requested_at_ms: 100,
        }
    }

    fn grant(request: &ActionRequest) -> CapabilityGrant {
        CapabilityGrant {
            actor_id: request.actor.id.clone(),
            actor_kind: request.actor.kind.clone(),
            project_id: request.project_id.clone(),
            resource_id: request.resource_id.clone(),
            capability: request.capability.clone(),
            expires_at_ms: Some(5_000),
            issued_at_ms: 50,
            issued_by_user: true,
        }
    }

    fn proof(request: &ActionRequest) -> ApprovalProof {
        ApprovalProof {
            request_id: request.id.clone(),
            actor_id: request.actor.id.clone(),
            project_id: request.project_id.clone(),
            resource_id: request.resource_id.clone(),
            capability: request.capability.clone(),
            approved_at_ms: 100,
            expires_at_ms: 1_000,
            approved_by_user: true,
        }
    }

    #[test]
    fn scoped_grant_allows_only_the_exact_actor_resource_and_capability() {
        let request = request(Capability::WorkspaceWrite, RiskLevel::Moderate, true);
        let grant = grant(&request);
        assert_eq!(
            authorize(
                &Policy::default(),
                &request,
                std::slice::from_ref(&grant),
                None,
                200
            ),
            Authorization::AllowedByGrant
        );

        let mut another_path = request.clone();
        another_path.resource_id = "workspace/secrets.env".into();
        assert_eq!(
            authorize(&Policy::default(), &another_path, &[grant], None, 200),
            Authorization::DeniedNoGrant
        );
    }

    #[test]
    fn critical_actions_wait_for_request_bound_user_approval() {
        let request = request(Capability::Merge, RiskLevel::High, false);
        let grant = grant(&request);
        assert_eq!(
            authorize(
                &Policy::default(),
                &request,
                std::slice::from_ref(&grant),
                None,
                200
            ),
            Authorization::AwaitingApproval
        );
        assert_eq!(
            authorize(
                &Policy::default(),
                &request,
                std::slice::from_ref(&grant),
                Some(&proof(&request)),
                200
            ),
            Authorization::AllowedAfterApproval
        );

        let mut replay = proof(&request);
        replay.resource_id = "another-repository".into();
        assert_eq!(
            authorize(&Policy::default(), &request, &[grant], Some(&replay), 200),
            Authorization::DeniedInvalidApproval
        );
    }

    #[test]
    fn expired_and_untrusted_grants_fail_closed() {
        let request = request(Capability::WorkspaceRead, RiskLevel::Low, true);
        let mut expired = grant(&request);
        expired.expires_at_ms = Some(200);
        assert_eq!(
            authorize(&Policy::default(), &request, &[expired], None, 200),
            Authorization::DeniedExpiredGrant
        );

        let mut untrusted = grant(&request);
        untrusted.issued_by_user = false;
        assert_eq!(
            authorize(&Policy::default(), &request, &[untrusted], None, 200),
            Authorization::DeniedUntrustedGrant
        );
    }

    #[test]
    fn future_or_internally_invalid_grants_fail_closed() {
        let request = request(Capability::WorkspaceRead, RiskLevel::Low, true);
        let mut future = grant(&request);
        future.issued_at_ms = 300;
        assert_eq!(
            authorize(&Policy::default(), &request, &[future], None, 200),
            Authorization::DeniedInvalidGrant
        );

        let mut inverted = grant(&request);
        inverted.issued_at_ms = 400;
        inverted.expires_at_ms = Some(300);
        assert_eq!(
            authorize(&Policy::default(), &request, &[inverted], None, 500),
            Authorization::DeniedInvalidGrant
        );
    }

    #[test]
    fn risky_delete_cannot_be_mislabelled_low_risk() {
        let mut request = request(Capability::DestructiveDelete, RiskLevel::Low, false);
        request.resource_id = "project/build-output".into();
        assert_eq!(
            authorize(&Policy::default(), &request, &[grant(&request)], None, 200),
            Authorization::DeniedInvalidRequest(RequestError::SensitiveActionMustBeHighRisk)
        );
    }

    #[test]
    fn policy_can_raise_approval_for_reversible_operations() {
        let request = request(Capability::WorkspaceWrite, RiskLevel::Moderate, true);
        let mut policy = Policy::default();
        policy.always_approval.insert(Capability::WorkspaceWrite);
        assert_eq!(
            authorize(&policy, &request, &[grant(&request)], None, 200),
            Authorization::AwaitingApproval
        );
    }
}
