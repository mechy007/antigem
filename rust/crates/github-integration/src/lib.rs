#![forbid(unsafe_code)]

//! Provider-neutral GitHub repository operations and least-privilege authorization.
//!
//! This crate defines policy and operation contracts; it is not an HTTP client and never stores
//! OAuth tokens. The UI/connector adapter performs approved API calls through official GitHub access.

use serde::{Deserialize, Serialize};
use std::fmt;

#[derive(Clone, Debug, Eq, Hash, PartialEq, Serialize, Deserialize)]
pub struct RepositorySlug {
    pub owner: String,
    pub repository: String,
}

impl RepositorySlug {
    pub fn parse(value: &str) -> Result<Self, RepositorySlugError> {
        let mut parts = value.split('/');
        let owner = parts.next().unwrap_or_default();
        let repository = parts.next().unwrap_or_default();
        if parts.next().is_some() || !valid_component(owner) || !valid_component(repository) {
            return Err(RepositorySlugError);
        }
        Ok(Self {
            owner: owner.to_owned(),
            repository: repository.to_owned(),
        })
    }

    pub fn full_name(&self) -> String {
        format!("{}/{}", self.owner, self.repository)
    }
}

fn valid_component(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 100
        && value != "."
        && value != ".."
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.'))
}

#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum GitHubCapability {
    ReadRepository,
    WriteBranch,
    ReadIssues,
    WriteIssues,
    ReadPullRequests,
    WritePullRequests,
    ReadChecks,
    ReadActions,
    DownloadArtifacts,
    MergePullRequests,
    PublishReleases,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum GitHubOperation {
    ReadRepository,
    CreateBranch {
        branch: String,
    },
    PushBranch {
        branch: String,
    },
    ReadIssues,
    CreateIssue,
    ReadPullRequests,
    CreatePullRequest,
    RequestReview,
    ReadChecks,
    ReadActions,
    DownloadArtifact,
    MergePullRequest {
        base_branch: String,
        head_sha: String,
    },
    PublishRelease {
        tag: String,
        commit_sha: String,
    },
}

impl GitHubOperation {
    pub fn required_capability(&self) -> GitHubCapability {
        match self {
            Self::ReadRepository => GitHubCapability::ReadRepository,
            Self::CreateBranch { .. } | Self::PushBranch { .. } => GitHubCapability::WriteBranch,
            Self::ReadIssues => GitHubCapability::ReadIssues,
            Self::CreateIssue => GitHubCapability::WriteIssues,
            Self::ReadPullRequests => GitHubCapability::ReadPullRequests,
            Self::CreatePullRequest | Self::RequestReview => GitHubCapability::WritePullRequests,
            Self::ReadChecks => GitHubCapability::ReadChecks,
            Self::ReadActions => GitHubCapability::ReadActions,
            Self::DownloadArtifact => GitHubCapability::DownloadArtifacts,
            Self::MergePullRequest { .. } => GitHubCapability::MergePullRequests,
            Self::PublishRelease { .. } => GitHubCapability::PublishReleases,
        }
    }

    fn requires_user_approval(&self) -> bool {
        match self {
            Self::MergePullRequest { .. } | Self::PublishRelease { .. } => true,
            Self::PushBranch { branch } => {
                matches!(
                    branch.to_ascii_lowercase().as_str(),
                    "main" | "master" | "standalone"
                )
            }
            _ => false,
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct CapabilityGrant {
    pub repository: RepositorySlug,
    pub capability: GitHubCapability,
    /// None represents a user-approved grant with no locally known expiry; it does not widen its scope.
    pub expires_at_ms: Option<u64>,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct ApprovalProof {
    pub repository: RepositorySlug,
    pub operation: GitHubOperation,
    pub approved_by_user: bool,
    pub expires_at_ms: u64,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Authorization {
    Allowed,
    AwaitingExplicitApproval,
    DeniedMissingCapability,
    DeniedExpiredGrant,
    DeniedInvalidApproval,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RepositorySlugError;

impl fmt::Display for RepositorySlugError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("repository must be a valid owner/repository slug")
    }
}

impl std::error::Error for RepositorySlugError {}

/// Checks the exact repository and operation. Approval proofs are bound to the precise operation,
/// and cannot be replayed for another branch, commit or release tag.
pub fn authorize(
    repository: &RepositorySlug,
    operation: &GitHubOperation,
    grants: &[CapabilityGrant],
    approval: Option<&ApprovalProof>,
    now_ms: u64,
) -> Authorization {
    let capability = operation.required_capability();
    let matching_grant = grants
        .iter()
        .find(|grant| grant.repository == *repository && grant.capability == capability);

    let Some(grant) = matching_grant else {
        return Authorization::DeniedMissingCapability;
    };
    if grant.expires_at_ms.is_some_and(|expiry| expiry <= now_ms) {
        return Authorization::DeniedExpiredGrant;
    }

    if !operation.requires_user_approval() {
        return Authorization::Allowed;
    }

    match approval {
        Some(proof)
            if proof.repository == *repository
                && proof.operation == *operation
                && proof.approved_by_user
                && proof.expires_at_ms > now_ms =>
        {
            Authorization::Allowed
        }
        Some(_) => Authorization::DeniedInvalidApproval,
        None => Authorization::AwaitingExplicitApproval,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn repo() -> RepositorySlug {
        RepositorySlug::parse("mechy007/antigem").unwrap()
    }

    fn grant(capability: GitHubCapability) -> CapabilityGrant {
        CapabilityGrant {
            repository: repo(),
            capability,
            expires_at_ms: Some(10_000),
        }
    }

    #[test]
    fn repository_slug_rejects_paths_and_invalid_components() {
        assert!(RepositorySlug::parse("owner/repo").is_ok());
        assert!(RepositorySlug::parse("owner/repo/tree/main").is_err());
        assert!(RepositorySlug::parse("../repo").is_err());
        assert!(RepositorySlug::parse("owner/").is_err());
    }

    #[test]
    fn ordinary_branch_creation_needs_only_the_branch_scope() {
        let operation = GitHubOperation::CreateBranch {
            branch: "feature/canvas".into(),
        };
        assert_eq!(
            authorize(
                &repo(),
                &operation,
                &[grant(GitHubCapability::WriteBranch)],
                None,
                1
            ),
            Authorization::Allowed
        );
    }

    #[test]
    fn stable_push_and_pull_request_merge_require_operation_bound_approval() {
        let push = GitHubOperation::PushBranch {
            branch: "standalone".into(),
        };
        let grants = [grant(GitHubCapability::WriteBranch)];
        assert_eq!(
            authorize(&repo(), &push, &grants, None, 1),
            Authorization::AwaitingExplicitApproval
        );

        let approval = ApprovalProof {
            repository: repo(),
            operation: push.clone(),
            approved_by_user: true,
            expires_at_ms: 5_000,
        };
        assert_eq!(
            authorize(&repo(), &push, &grants, Some(&approval), 1),
            Authorization::Allowed
        );

        let merge = GitHubOperation::MergePullRequest {
            base_branch: "standalone".into(),
            head_sha: "abcdef".into(),
        };
        let wrong_approval = ApprovalProof {
            repository: repo(),
            operation: GitHubOperation::MergePullRequest {
                base_branch: "main".into(),
                head_sha: "abcdef".into(),
            },
            approved_by_user: true,
            expires_at_ms: 5_000,
        };
        assert_eq!(
            authorize(
                &repo(),
                &merge,
                &[grant(GitHubCapability::MergePullRequests)],
                Some(&wrong_approval),
                1
            ),
            Authorization::DeniedInvalidApproval
        );
    }

    #[test]
    fn missing_or_expired_permissions_fail_closed() {
        let operation = GitHubOperation::ReadRepository;
        assert_eq!(
            authorize(&repo(), &operation, &[], None, 1),
            Authorization::DeniedMissingCapability
        );

        let expired = CapabilityGrant {
            repository: repo(),
            capability: GitHubCapability::ReadRepository,
            expires_at_ms: Some(1),
        };
        assert_eq!(
            authorize(&repo(), &operation, &[expired], None, 1),
            Authorization::DeniedExpiredGrant
        );
    }
}
