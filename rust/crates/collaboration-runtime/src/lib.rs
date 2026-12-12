#![forbid(unsafe_code)]

//! Explicit multi-agent collaboration lifecycle with an independent-analysis barrier,
//! peer review, bounded debate, evidence-linked decisions and verified completion.

use agent_protocol::{CollaborationMessage, DecisionRecord, EvidenceReference};
use antigem_core::{StableId, TimestampMillis};
use std::collections::{BTreeMap, HashSet};
use std::fmt;

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum CollaborationPhase {
    IndependentAnalysis,
    Collaboration,
    PeerReview,
    Debate,
    Decision,
    Execution,
    Verification,
    Completed,
    Blocked,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct InitialAnalysis {
    pub agent_id: StableId,
    pub summary: String,
    pub artifact_ids: Vec<StableId>,
    pub submitted_at_ms: TimestampMillis,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum ReviewVerdict {
    Pass,
    Issues,
    NeedsEvidence,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PeerReview {
    pub reviewer_id: StableId,
    pub subject_id: StableId,
    pub verdict: ReviewVerdict,
    pub findings: String,
    pub evidence: Vec<EvidenceReference>,
    pub reviewed_at_ms: TimestampMillis,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct HelpRequest {
    pub requester_id: StableId,
    pub helper_id: StableId,
    pub reason: String,
    pub created_at_ms: TimestampMillis,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct VerificationResult {
    pub passed: bool,
    pub evidence: Vec<EvidenceReference>,
    pub verified_at_ms: TimestampMillis,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum CollaborationError {
    NoParticipants,
    UnknownAgent(String),
    DuplicateParticipant(String),
    MissingPeerReviews {
        unreviewed_subjects: Vec<String>,
    },
    WrongPhase {
        expected: CollaborationPhase,
        actual: CollaborationPhase,
    },
    DuplicateAnalysis(String),
    MissingIndependentAnalyses {
        missing: Vec<String>,
    },
    EmptyContent,
    InvalidHelpTarget,
    SelfReview,
    DebateLimitReached,
    MissingDecisionEvidence,
    MissingVerificationEvidence,
    MissingDecision,
    InvalidDecision,
    AlreadyTerminal,
}

impl fmt::Display for CollaborationError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for CollaborationError {}

#[derive(Clone, Debug)]
pub struct CollaborationSession {
    project_id: StableId,
    task_id: StableId,
    participants: Vec<StableId>,
    phase: CollaborationPhase,
    analyses: BTreeMap<String, InitialAnalysis>,
    reviews: Vec<PeerReview>,
    help_requests: Vec<HelpRequest>,
    messages: Vec<CollaborationMessage>,
    debate_rounds: u8,
    max_debate_rounds: u8,
    active_debate_topic: Option<String>,
    decision: Option<DecisionRecord>,
    verification: Option<VerificationResult>,
}

impl CollaborationSession {
    pub fn new(
        project_id: StableId,
        task_id: StableId,
        participants: Vec<StableId>,
        max_debate_rounds: u8,
    ) -> Result<Self, CollaborationError> {
        if participants.is_empty() {
            return Err(CollaborationError::NoParticipants);
        }
        let mut seen = HashSet::new();
        for participant in &participants {
            if !seen.insert(participant.as_str().to_owned()) {
                return Err(CollaborationError::DuplicateParticipant(
                    participant.as_str().to_owned(),
                ));
            }
        }
        Ok(Self {
            project_id,
            task_id,
            participants,
            phase: CollaborationPhase::IndependentAnalysis,
            analyses: BTreeMap::new(),
            reviews: Vec::new(),
            help_requests: Vec::new(),
            messages: Vec::new(),
            debate_rounds: 0,
            max_debate_rounds: max_debate_rounds.max(1),
            active_debate_topic: None,
            decision: None,
            verification: None,
        })
    }

    pub fn phase(&self) -> &CollaborationPhase {
        &self.phase
    }

    pub fn analyses(&self) -> Vec<&InitialAnalysis> {
        self.analyses.values().collect()
    }

    /// During independent analysis an agent can see only its own submission.
    /// All initial analyses become visible after the barrier opens.
    pub fn visible_analyses(&self, viewer: &StableId) -> Vec<&InitialAnalysis> {
        if !self.is_participant(viewer) {
            return Vec::new();
        }
        if self.phase == CollaborationPhase::IndependentAnalysis {
            self.analyses.get(viewer.as_str()).into_iter().collect()
        } else {
            self.analyses.values().collect()
        }
    }

    pub fn active_debate_topic(&self) -> Option<&str> {
        self.active_debate_topic.as_deref()
    }

    pub fn reviews(&self) -> &[PeerReview] {
        &self.reviews
    }

    pub fn help_requests(&self) -> &[HelpRequest] {
        &self.help_requests
    }

    pub fn messages(&self) -> &[CollaborationMessage] {
        &self.messages
    }

    pub fn decision(&self) -> Option<&DecisionRecord> {
        self.decision.as_ref()
    }

    pub fn verification(&self) -> Option<&VerificationResult> {
        self.verification.as_ref()
    }

    pub fn submit_initial_analysis(
        &mut self,
        agent_id: StableId,
        summary: String,
        artifact_ids: Vec<StableId>,
        now_ms: TimestampMillis,
    ) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::IndependentAnalysis)?;
        self.require_participant(&agent_id)?;
        if summary.trim().is_empty() {
            return Err(CollaborationError::EmptyContent);
        }
        if self.analyses.contains_key(agent_id.as_str()) {
            return Err(CollaborationError::DuplicateAnalysis(
                agent_id.as_str().to_owned(),
            ));
        }
        self.analyses.insert(
            agent_id.as_str().to_owned(),
            InitialAnalysis {
                agent_id,
                summary,
                artifact_ids,
                submitted_at_ms: now_ms,
            },
        );
        Ok(())
    }

    pub fn begin_collaboration(&mut self) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::IndependentAnalysis)?;
        let missing: Vec<String> = self
            .participants
            .iter()
            .filter(|agent| !self.analyses.contains_key(agent.as_str()))
            .map(|agent| agent.as_str().to_owned())
            .collect();
        if !missing.is_empty() {
            return Err(CollaborationError::MissingIndependentAnalyses { missing });
        }
        self.phase = CollaborationPhase::Collaboration;
        Ok(())
    }

    /// Agents can request peer help at any non-terminal stage, including implementation and testing.
    pub fn request_help(
        &mut self,
        requester_id: StableId,
        helper_id: StableId,
        reason: String,
        now_ms: TimestampMillis,
    ) -> Result<(), CollaborationError> {
        self.ensure_not_terminal()?;
        self.require_participant(&requester_id)?;
        self.require_participant(&helper_id)?;
        if requester_id == helper_id || reason.trim().is_empty() {
            return Err(CollaborationError::InvalidHelpTarget);
        }
        self.help_requests.push(HelpRequest {
            requester_id,
            helper_id,
            reason,
            created_at_ms: now_ms,
        });
        Ok(())
    }

    pub fn begin_peer_review(&mut self) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::Collaboration)?;
        self.phase = CollaborationPhase::PeerReview;
        Ok(())
    }

    pub fn add_review(&mut self, review: PeerReview) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::PeerReview)?;
        self.require_participant(&review.reviewer_id)?;
        self.require_participant(&review.subject_id)?;
        if review.reviewer_id == review.subject_id {
            return Err(CollaborationError::SelfReview);
        }
        if review.findings.trim().is_empty() {
            return Err(CollaborationError::EmptyContent);
        }
        self.reviews.push(review);
        Ok(())
    }

    pub fn begin_debate(&mut self, topic: String) -> Result<u8, CollaborationError> {
        self.require_phase(CollaborationPhase::PeerReview)?;
        self.require_peer_reviews()?;
        if topic.trim().is_empty() {
            return Err(CollaborationError::EmptyContent);
        }
        if self.debate_rounds >= self.max_debate_rounds {
            return Err(CollaborationError::DebateLimitReached);
        }
        self.debate_rounds += 1;
        self.active_debate_topic = Some(topic);
        self.phase = CollaborationPhase::Debate;
        Ok(self.debate_rounds)
    }

    /// Ends this round. Returns to peer review when another bounded debate round remains.
    /// Once the configured limit is reached, the session advances to the decision phase.
    pub fn finish_debate(&mut self) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::Debate)?;
        self.active_debate_topic = None;
        self.phase = if self.debate_rounds < self.max_debate_rounds {
            CollaborationPhase::PeerReview
        } else {
            CollaborationPhase::Decision
        };
        Ok(())
    }

    pub fn proceed_to_decision_without_debate(&mut self) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::PeerReview)?;
        self.require_peer_reviews()?;
        self.phase = CollaborationPhase::Decision;
        Ok(())
    }

    pub fn record_decision(
        &mut self,
        decision_id: StableId,
        chosen_option: String,
        rationale: String,
        evidence: Vec<EvidenceReference>,
        unresolved_dissent: Vec<String>,
        now_ms: TimestampMillis,
    ) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::Decision)?;
        if chosen_option.trim().is_empty() || rationale.trim().is_empty() {
            return Err(CollaborationError::InvalidDecision);
        }
        if !has_provenance(&evidence) {
            return Err(CollaborationError::MissingDecisionEvidence);
        }
        self.decision = Some(DecisionRecord {
            id: decision_id,
            project_id: self.project_id.clone(),
            task_id: Some(self.task_id.clone()),
            chosen_option,
            rationale,
            evidence,
            unresolved_dissent,
            decided_at_ms: now_ms,
        });
        Ok(())
    }

    pub fn begin_execution(&mut self) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::Decision)?;
        if self.decision.is_none() {
            return Err(CollaborationError::MissingDecision);
        }
        self.phase = CollaborationPhase::Execution;
        Ok(())
    }

    pub fn begin_verification(&mut self) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::Execution)?;
        self.phase = CollaborationPhase::Verification;
        Ok(())
    }

    /// A task completes only with recorded verification evidence. Failed verification blocks,
    /// rather than falsely marking the task complete.
    pub fn record_verification(
        &mut self,
        passed: bool,
        evidence: Vec<EvidenceReference>,
        now_ms: TimestampMillis,
    ) -> Result<(), CollaborationError> {
        self.require_phase(CollaborationPhase::Verification)?;
        if !has_provenance(&evidence) {
            return Err(CollaborationError::MissingVerificationEvidence);
        }
        self.verification = Some(VerificationResult {
            passed,
            evidence,
            verified_at_ms: now_ms,
        });
        self.phase = if passed {
            CollaborationPhase::Completed
        } else {
            CollaborationPhase::Blocked
        };
        Ok(())
    }

    pub fn add_message(&mut self, message: CollaborationMessage) -> Result<(), CollaborationError> {
        self.ensure_not_terminal()?;
        self.require_participant(&message.sender_id)?;
        for recipient in &message.recipient_ids {
            self.require_participant(recipient)?;
        }
        if message.project_id != self.project_id || message.task_id.as_ref() != Some(&self.task_id)
        {
            return Err(CollaborationError::InvalidDecision);
        }
        self.messages.push(message);
        Ok(())
    }

    fn require_peer_reviews(&self) -> Result<(), CollaborationError> {
        // A single-agent run is supported, but it must not pretend to have an independent peer.
        if self.participants.len() <= 1 {
            return Ok(());
        }

        let unreviewed_subjects: Vec<String> =
            self.participants
                .iter()
                .filter(|subject| {
                    !self.reviews.iter().any(|review| {
                        review.subject_id == **subject && review.reviewer_id != **subject
                    })
                })
                .map(|subject| subject.as_str().to_owned())
                .collect();

        if unreviewed_subjects.is_empty() {
            Ok(())
        } else {
            Err(CollaborationError::MissingPeerReviews {
                unreviewed_subjects,
            })
        }
    }

    fn is_participant(&self, agent: &StableId) -> bool {
        self.participants.iter().any(|candidate| candidate == agent)
    }

    fn require_participant(&self, agent: &StableId) -> Result<(), CollaborationError> {
        if self.is_participant(agent) {
            Ok(())
        } else {
            Err(CollaborationError::UnknownAgent(agent.as_str().to_owned()))
        }
    }

    fn require_phase(&self, expected: CollaborationPhase) -> Result<(), CollaborationError> {
        if self.phase == expected {
            Ok(())
        } else {
            Err(CollaborationError::WrongPhase {
                expected,
                actual: self.phase.clone(),
            })
        }
    }

    fn ensure_not_terminal(&self) -> Result<(), CollaborationError> {
        if matches!(
            self.phase,
            CollaborationPhase::Completed | CollaborationPhase::Blocked
        ) {
            Err(CollaborationError::AlreadyTerminal)
        } else {
            Ok(())
        }
    }
}

fn has_provenance(evidence: &[EvidenceReference]) -> bool {
    evidence.iter().any(|item| {
        item.artifact_id.is_some()
            || item
                .source_uri
                .as_ref()
                .is_some_and(|value| !value.trim().is_empty())
            || item
                .sha256
                .as_ref()
                .is_some_and(|value| !value.trim().is_empty())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn id(value: &str) -> StableId {
        StableId::new(value).unwrap()
    }

    fn session() -> CollaborationSession {
        CollaborationSession::new(
            id("project"),
            id("task"),
            vec![id("agent-a"), id("agent-b")],
            2,
        )
        .unwrap()
    }

    fn evidence() -> Vec<EvidenceReference> {
        vec![EvidenceReference {
            id: id("evidence-1"),
            description: "test output".to_owned(),
            artifact_id: Some(id("artifact-1")),
            source_uri: None,
            sha256: Some("abc123".to_owned()),
        }]
    }

    fn add_cross_reviews(session: &mut CollaborationSession) {
        session
            .add_review(PeerReview {
                reviewer_id: id("agent-a"),
                subject_id: id("agent-b"),
                verdict: ReviewVerdict::Pass,
                findings: "Reviewed the proposal".into(),
                evidence: evidence(),
                reviewed_at_ms: 2,
            })
            .unwrap();
        session
            .add_review(PeerReview {
                reviewer_id: id("agent-b"),
                subject_id: id("agent-a"),
                verdict: ReviewVerdict::Pass,
                findings: "Reviewed the proposal".into(),
                evidence: evidence(),
                reviewed_at_ms: 2,
            })
            .unwrap();
    }

    #[test]
    fn independent_analyses_are_hidden_until_every_participant_submits() {
        let mut session = session();
        session
            .submit_initial_analysis(id("agent-a"), "analysis a".into(), vec![], 1)
            .unwrap();
        assert_eq!(session.visible_analyses(&id("agent-a")).len(), 1);
        assert!(session.visible_analyses(&id("agent-b")).is_empty());
        assert!(matches!(
            session.begin_collaboration(),
            Err(CollaborationError::MissingIndependentAnalyses { .. })
        ));

        session
            .submit_initial_analysis(id("agent-b"), "analysis b".into(), vec![], 2)
            .unwrap();
        session.begin_collaboration().unwrap();
        assert_eq!(session.visible_analyses(&id("agent-a")).len(), 2);
    }

    #[test]
    fn agents_can_request_help_during_execution() {
        let mut session = session();
        session
            .submit_initial_analysis(id("agent-a"), "a".into(), vec![], 1)
            .unwrap();
        session
            .submit_initial_analysis(id("agent-b"), "b".into(), vec![], 2)
            .unwrap();
        session.begin_collaboration().unwrap();
        session.begin_peer_review().unwrap();
        assert!(matches!(
            session.proceed_to_decision_without_debate(),
            Err(CollaborationError::MissingPeerReviews { .. })
        ));
        add_cross_reviews(&mut session);
        session.proceed_to_decision_without_debate().unwrap();
        session
            .record_decision(
                id("decision"),
                "option".into(),
                "reason".into(),
                evidence(),
                vec![],
                3,
            )
            .unwrap();
        session.begin_execution().unwrap();
        session
            .request_help(
                id("agent-a"),
                id("agent-b"),
                "Please inspect the failing test".into(),
                4,
            )
            .unwrap();
        assert_eq!(session.help_requests().len(), 1);
    }

    #[test]
    fn decisions_and_completion_require_evidence_and_debate_is_bounded() {
        let mut session = session();
        session
            .submit_initial_analysis(id("agent-a"), "a".into(), vec![], 1)
            .unwrap();
        session
            .submit_initial_analysis(id("agent-b"), "b".into(), vec![], 2)
            .unwrap();
        session.begin_collaboration().unwrap();
        session.begin_peer_review().unwrap();
        assert!(matches!(
            session.begin_debate("which design?".into()),
            Err(CollaborationError::MissingPeerReviews { .. })
        ));
        add_cross_reviews(&mut session);
        session.begin_debate("which design?".into()).unwrap();
        assert_eq!(session.active_debate_topic(), Some("which design?"));
        session.finish_debate().unwrap();
        assert_eq!(session.active_debate_topic(), None);
        assert_eq!(*session.phase(), CollaborationPhase::PeerReview);
        assert_eq!(
            session
                .begin_debate("resolve remaining concern".into())
                .unwrap(),
            2
        );
        session.finish_debate().unwrap();
        assert_eq!(*session.phase(), CollaborationPhase::Decision);
        assert!(matches!(
            session.begin_debate("a third round is not permitted".into()),
            Err(CollaborationError::WrongPhase { .. })
        ));
        assert!(matches!(
            session.record_decision(
                id("decision"),
                "option".into(),
                "reason".into(),
                vec![],
                vec![],
                3
            ),
            Err(CollaborationError::MissingDecisionEvidence)
        ));
        session
            .record_decision(
                id("decision"),
                "option".into(),
                "reason".into(),
                evidence(),
                vec![],
                3,
            )
            .unwrap();
        session.begin_execution().unwrap();
        session.begin_verification().unwrap();
        assert!(matches!(
            session.record_verification(true, vec![], 4),
            Err(CollaborationError::MissingVerificationEvidence)
        ));
        session.record_verification(true, evidence(), 5).unwrap();
        assert_eq!(*session.phase(), CollaborationPhase::Completed);
    }
}
