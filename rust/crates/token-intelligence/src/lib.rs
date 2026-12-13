#![forbid(unsafe_code)]

//! Measured token accounting, budget decisions and deterministic context selection.
//!
//! This crate does not bypass provider quotas and does not promise that tokens cannot run out.
//! Unknown provider usage remains unknown; local estimates are labelled as estimates.

use antigem_core::TimestampMillis;
use serde::{Deserialize, Serialize};
use std::fmt;

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ObservationSource {
    ProviderReported,
    LocallyEstimated,
    Unknown,
}

/// Context-window capacity belongs to a model. It is not an account quota, rate limit or billing budget.
#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct ModelContextWindow {
    pub provider_id: String,
    pub model_id: String,
    pub max_input_tokens: Option<u64>,
    pub max_output_tokens: Option<u64>,
    pub source: ObservationSource,
    pub observed_at_ms: TimestampMillis,
}

/// Provider limits are separate dimensions and time windows; none is inferred from a context window.
#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ProviderLimitMetric {
    InputTokens,
    OutputTokens,
    TotalTokens,
    Requests,
    CostMicrosUsd,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ProviderLimitWindow {
    Rolling { window_millis: u64 },
    DailyUtc,
    MonthlyUtc,
    AccountLifetime,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct ProviderLimitSnapshot {
    pub provider_id: String,
    pub model_id: Option<String>,
    pub metric: ProviderLimitMetric,
    pub window: ProviderLimitWindow,
    pub limit: Option<u64>,
    pub remaining: Option<u64>,
    pub resets_at_ms: Option<TimestampMillis>,
    pub source: ObservationSource,
    pub observed_at_ms: TimestampMillis,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum UnknownLimitPolicy {
    Pause,
    AllowWithWarning,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct RequestEnvelope {
    pub input_tokens: u64,
    pub output_tokens: u64,
    pub request_count: u64,
    /// Integer micro-USD avoids floating-point rounding in budget enforcement.
    pub estimated_cost_micros_usd: Option<u64>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum ContextWindowDecision {
    Allow,
    ReduceInput { max_input_tokens: u64 },
    ReduceOutput { max_output_tokens: u64 },
    AllowWithUnknownLimit,
    PauseForUnknownLimit,
}

/// Evaluates model context-window constraints independently of account quotas and billing limits.
pub fn evaluate_context_window(
    context: &ModelContextWindow,
    request: RequestEnvelope,
    unknown_policy: UnknownLimitPolicy,
) -> ContextWindowDecision {
    let (Some(max_input), Some(max_output)) = (context.max_input_tokens, context.max_output_tokens)
    else {
        return match unknown_policy {
            UnknownLimitPolicy::Pause => ContextWindowDecision::PauseForUnknownLimit,
            UnknownLimitPolicy::AllowWithWarning => ContextWindowDecision::AllowWithUnknownLimit,
        };
    };

    if request.output_tokens > max_output {
        return ContextWindowDecision::ReduceOutput {
            max_output_tokens: max_output,
        };
    }
    if request.input_tokens > max_input {
        return ContextWindowDecision::ReduceInput {
            max_input_tokens: max_input,
        };
    }
    ContextWindowDecision::Allow
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum ProviderLimitDecision {
    Allow,
    AllowWithUnknownLimit,
    ReduceInput {
        max_input_tokens: u64,
    },
    Pause {
        metric: ProviderLimitMetric,
        reason: LimitPauseReason,
    },
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum LimitPauseReason {
    UnknownRemaining,
    UnknownCostEstimate,
    LimitExhausted,
    RequestExceedsRemaining,
}

/// Evaluates one observed provider limit against a proposed request.
/// Context-window limits are deliberately not accepted here; callers validate those separately.
/// Unknown values fail closed by default unless the user explicitly chooses AllowWithWarning.
pub fn evaluate_provider_limit(
    snapshot: &ProviderLimitSnapshot,
    request: RequestEnvelope,
    unknown_policy: UnknownLimitPolicy,
) -> ProviderLimitDecision {
    let Some(remaining) = snapshot.remaining else {
        return match unknown_policy {
            UnknownLimitPolicy::Pause => ProviderLimitDecision::Pause {
                metric: snapshot.metric.clone(),
                reason: LimitPauseReason::UnknownRemaining,
            },
            UnknownLimitPolicy::AllowWithWarning => ProviderLimitDecision::AllowWithUnknownLimit,
        };
    };

    let required = match snapshot.metric {
        ProviderLimitMetric::InputTokens => request.input_tokens,
        ProviderLimitMetric::OutputTokens => request.output_tokens,
        ProviderLimitMetric::TotalTokens => {
            match request.input_tokens.checked_add(request.output_tokens) {
                Some(value) => value,
                None => {
                    return ProviderLimitDecision::Pause {
                        metric: snapshot.metric.clone(),
                        reason: LimitPauseReason::RequestExceedsRemaining,
                    }
                }
            }
        }
        ProviderLimitMetric::Requests => request.request_count,
        ProviderLimitMetric::CostMicrosUsd => match request.estimated_cost_micros_usd {
            Some(value) => value,
            None => {
                return match unknown_policy {
                    UnknownLimitPolicy::Pause => ProviderLimitDecision::Pause {
                        metric: snapshot.metric.clone(),
                        reason: LimitPauseReason::UnknownCostEstimate,
                    },
                    UnknownLimitPolicy::AllowWithWarning => {
                        ProviderLimitDecision::AllowWithUnknownLimit
                    }
                }
            }
        },
    };

    if required <= remaining {
        return ProviderLimitDecision::Allow;
    }

    match snapshot.metric {
        ProviderLimitMetric::InputTokens => {
            if request.input_tokens > remaining {
                ProviderLimitDecision::ReduceInput {
                    max_input_tokens: remaining,
                }
            } else {
                ProviderLimitDecision::Allow
            }
        }
        ProviderLimitMetric::TotalTokens => {
            if request.output_tokens > remaining {
                ProviderLimitDecision::Pause {
                    metric: snapshot.metric.clone(),
                    reason: if remaining == 0 {
                        LimitPauseReason::LimitExhausted
                    } else {
                        LimitPauseReason::RequestExceedsRemaining
                    },
                }
            } else {
                let max_input_tokens = remaining - request.output_tokens;
                if request.input_tokens > max_input_tokens {
                    ProviderLimitDecision::ReduceInput { max_input_tokens }
                } else {
                    ProviderLimitDecision::Allow
                }
            }
        }
        _ if remaining == 0 => ProviderLimitDecision::Pause {
            metric: snapshot.metric.clone(),
            reason: LimitPauseReason::LimitExhausted,
        },
        _ => ProviderLimitDecision::Pause {
            metric: snapshot.metric.clone(),
            reason: LimitPauseReason::RequestExceedsRemaining,
        },
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum UsageSource {
    ProviderReported,
    LocallyEstimated,
    Unknown,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct UsageRecord {
    pub provider_id: String,
    pub model_id: String,
    pub project_id: Option<String>,
    pub agent_id: Option<String>,
    pub task_id: Option<String>,
    /// Cached input is included in input_tokens; it is a subset, not an extra amount.
    pub input_tokens: u64,
    pub output_tokens: u64,
    pub cached_input_tokens: u64,
    pub source: UsageSource,
    pub recorded_at_ms: TimestampMillis,
}

impl UsageRecord {
    pub fn total_tokens(&self) -> Option<u64> {
        self.input_tokens.checked_add(self.output_tokens)
    }
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct UsageTotals {
    pub input_tokens: u64,
    pub output_tokens: u64,
    pub cached_input_tokens: u64,
    pub records: u64,
    pub provider_reported_records: u64,
    pub locally_estimated_records: u64,
    pub unknown_records: u64,
}

#[derive(Clone, Debug, Default)]
pub struct UsageLedger {
    records: Vec<UsageRecord>,
}

impl UsageLedger {
    pub fn record(&mut self, record: UsageRecord) {
        self.records.push(record);
    }

    pub fn records(&self) -> &[UsageRecord] {
        &self.records
    }

    pub fn totals_for(
        &self,
        provider_id: &str,
        model_id: &str,
    ) -> Result<UsageTotals, CounterOverflow> {
        self.totals_matching(|record| {
            record.provider_id == provider_id && record.model_id == model_id
        })
    }

    pub fn totals_for_project(&self, project_id: &str) -> Result<UsageTotals, CounterOverflow> {
        self.totals_matching(|record| record.project_id.as_deref() == Some(project_id))
    }

    pub fn totals_for_agent(&self, agent_id: &str) -> Result<UsageTotals, CounterOverflow> {
        self.totals_matching(|record| record.agent_id.as_deref() == Some(agent_id))
    }

    pub fn totals_for_task(&self, task_id: &str) -> Result<UsageTotals, CounterOverflow> {
        self.totals_matching(|record| record.task_id.as_deref() == Some(task_id))
    }

    pub fn totals_all(&self) -> Result<UsageTotals, CounterOverflow> {
        self.totals_matching(|_| true)
    }

    fn totals_matching(
        &self,
        mut matches: impl FnMut(&UsageRecord) -> bool,
    ) -> Result<UsageTotals, CounterOverflow> {
        let mut totals = UsageTotals::default();
        for record in self.records.iter().filter(|record| matches(record)) {
            totals.input_tokens = totals
                .input_tokens
                .checked_add(record.input_tokens)
                .ok_or(CounterOverflow)?;
            totals.output_tokens = totals
                .output_tokens
                .checked_add(record.output_tokens)
                .ok_or(CounterOverflow)?;
            totals.cached_input_tokens = totals
                .cached_input_tokens
                .checked_add(record.cached_input_tokens)
                .ok_or(CounterOverflow)?;
            totals.records = totals.records.checked_add(1).ok_or(CounterOverflow)?;
            let source_count = match record.source {
                UsageSource::ProviderReported => &mut totals.provider_reported_records,
                UsageSource::LocallyEstimated => &mut totals.locally_estimated_records,
                UsageSource::Unknown => &mut totals.unknown_records,
            };
            *source_count = source_count.checked_add(1).ok_or(CounterOverflow)?;
        }
        Ok(totals)
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CounterOverflow;

impl fmt::Display for CounterOverflow {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("token usage counter overflow")
    }
}

impl std::error::Error for CounterOverflow {}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct TokenEstimate {
    pub input_tokens: u64,
    pub output_tokens: u64,
}

impl TokenEstimate {
    pub fn total(self) -> Option<u64> {
        self.input_tokens.checked_add(self.output_tokens)
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct TokenBudget {
    /// None means no local cap was configured; provider quotas still apply.
    pub max_total_tokens: Option<u64>,
    /// Tokens held back for essential verification, recovery or final delivery.
    pub reserve_tokens: u64,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum BudgetDecision {
    Allow {
        projected_total: u64,
        usable_limit: Option<u64>,
    },
    ReduceContext {
        max_input_tokens: u64,
        usable_limit: u64,
    },
    Stop {
        reason: BudgetStopReason,
    },
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum BudgetStopReason {
    OutputEstimateExceedsRemainingBudget,
    CounterOverflow,
    BudgetExhausted,
}

pub fn evaluate_budget(
    budget: TokenBudget,
    used_tokens: u64,
    estimate: TokenEstimate,
) -> BudgetDecision {
    let Some(projected_increment) = estimate.total() else {
        return BudgetDecision::Stop {
            reason: BudgetStopReason::CounterOverflow,
        };
    };

    let Some(max_total) = budget.max_total_tokens else {
        return match used_tokens.checked_add(projected_increment) {
            Some(projected_total) => BudgetDecision::Allow {
                projected_total,
                usable_limit: None,
            },
            None => BudgetDecision::Stop {
                reason: BudgetStopReason::CounterOverflow,
            },
        };
    };

    let usable_limit = max_total.saturating_sub(budget.reserve_tokens);
    let Some(projected_total) = used_tokens.checked_add(projected_increment) else {
        return BudgetDecision::Stop {
            reason: BudgetStopReason::CounterOverflow,
        };
    };

    if projected_total <= usable_limit {
        return BudgetDecision::Allow {
            projected_total,
            usable_limit: Some(usable_limit),
        };
    }

    let Some(output_only_total) = used_tokens.checked_add(estimate.output_tokens) else {
        return BudgetDecision::Stop {
            reason: BudgetStopReason::CounterOverflow,
        };
    };
    if output_only_total > usable_limit {
        return BudgetDecision::Stop {
            reason: if used_tokens >= usable_limit {
                BudgetStopReason::BudgetExhausted
            } else {
                BudgetStopReason::OutputEstimateExceedsRemainingBudget
            },
        };
    }

    BudgetDecision::ReduceContext {
        max_input_tokens: usable_limit - output_only_total,
        usable_limit,
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ContextItem {
    pub id: String,
    pub estimated_tokens: u64,
    /// Relative importance from 0 to 1000. This is a ranking hint, not a probability.
    pub relevance_milli: u16,
    /// Required items are never silently discarded to fit a budget.
    pub required: bool,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ContextSelection {
    pub included_ids: Vec<String>,
    pub excluded_ids: Vec<String>,
    pub estimated_tokens: u64,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum ContextSelectionError {
    RequiredContextExceedsBudget {
        required_tokens: u64,
        budget_tokens: u64,
    },
    CounterOverflow,
}

impl fmt::Display for ContextSelectionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::RequiredContextExceedsBudget {
                required_tokens,
                budget_tokens,
            } => {
                write!(
                    f,
                    "required context needs {required_tokens} tokens but the budget is {budget_tokens}"
                )
            }
            Self::CounterOverflow => f.write_str("context token estimate overflow"),
        }
    }
}

impl std::error::Error for ContextSelectionError {}

/// Selects mandatory context first, then optional context by relevance per estimated token.
/// Returned IDs preserve their original input order. Callers must keep critical policy and
/// security instructions marked as required and must fetch exact source content when necessary.
pub fn select_context(
    items: &[ContextItem],
    budget_tokens: u64,
) -> Result<ContextSelection, ContextSelectionError> {
    let mut required_tokens = 0_u64;
    for item in items.iter().filter(|item| item.required) {
        required_tokens = required_tokens
            .checked_add(item.estimated_tokens)
            .ok_or(ContextSelectionError::CounterOverflow)?;
    }

    if required_tokens > budget_tokens {
        return Err(ContextSelectionError::RequiredContextExceedsBudget {
            required_tokens,
            budget_tokens,
        });
    }

    let mut used_tokens = required_tokens;
    let mut selected = vec![false; items.len()];
    for (index, item) in items.iter().enumerate() {
        selected[index] = item.required;
    }

    let mut optional: Vec<usize> = items
        .iter()
        .enumerate()
        .filter_map(|(index, item)| (!item.required).then_some(index))
        .collect();

    optional.sort_by(|left, right| {
        let a = &items[*left];
        let b = &items[*right];
        let a_score = u128::from(a.relevance_milli.min(1000));
        let b_score = u128::from(b.relevance_milli.min(1000));
        let a_cost = u128::from(a.estimated_tokens.max(1));
        let b_cost = u128::from(b.estimated_tokens.max(1));
        let density = (b_score * a_cost).cmp(&(a_score * b_cost));
        density
            .then_with(|| b_score.cmp(&a_score))
            .then_with(|| left.cmp(right))
    });

    for index in optional {
        let item = &items[index];
        let Some(next_total) = used_tokens.checked_add(item.estimated_tokens) else {
            return Err(ContextSelectionError::CounterOverflow);
        };
        if next_total <= budget_tokens {
            selected[index] = true;
            used_tokens = next_total;
        }
    }

    let mut included_ids = Vec::new();
    let mut excluded_ids = Vec::new();
    for (index, item) in items.iter().enumerate() {
        if selected[index] {
            included_ids.push(item.id.clone());
        } else {
            excluded_ids.push(item.id.clone());
        }
    }

    Ok(ContextSelection {
        included_ids,
        excluded_ids,
        estimated_tokens: used_tokens,
    })
}

/// The concrete dimensions of one provider request. Budget scopes may constrain any subset
/// of these fields (for example, a project-wide cap or a provider+model cap).
#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct UsageScope {
    pub provider_id: String,
    pub model_id: String,
    pub project_id: Option<String>,
    pub agent_id: Option<String>,
    pub task_id: Option<String>,
}

#[derive(Clone, Debug, Default, Eq, PartialEq, Serialize, Deserialize)]
pub struct BudgetScope {
    pub provider_id: Option<String>,
    pub model_id: Option<String>,
    pub project_id: Option<String>,
    pub agent_id: Option<String>,
    pub task_id: Option<String>,
}

impl BudgetScope {
    fn matches(&self, request: &UsageScope) -> bool {
        self.provider_id
            .as_ref()
            .map_or(true, |value| value == &request.provider_id)
            && self
                .model_id
                .as_ref()
                .map_or(true, |value| value == &request.model_id)
            && self
                .project_id
                .as_ref()
                .map_or(true, |value| request.project_id.as_ref() == Some(value))
            && self
                .agent_id
                .as_ref()
                .map_or(true, |value| request.agent_id.as_ref() == Some(value))
            && self
                .task_id
                .as_ref()
                .map_or(true, |value| request.task_id.as_ref() == Some(value))
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct BudgetAccount {
    pub id: String,
    pub scope: BudgetScope,
    pub max_total_tokens: u64,
    pub reserve_tokens: u64,
    pub used_tokens: u64,
    pub reserved_tokens: u64,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct BudgetReservation {
    pub id: String,
    pub scope: UsageScope,
    pub reserved_tokens: u64,
    /// Exact accounts charged when the reservation was created; later account changes cannot corrupt settlement.
    pub account_ids: Vec<String>,
    pub created_at_ms: TimestampMillis,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum BudgetControllerError {
    EmptyIdentifier,
    DuplicateAccount(String),
    DuplicateReservation(String),
    UnknownReservation(String),
    ReserveExceedsLimit(String),
    InsufficientBudget {
        account_id: String,
        remaining_tokens: u64,
        requested_tokens: u64,
    },
    CounterOverflow,
    ReservationInvariant(String),
}

impl fmt::Display for BudgetControllerError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for BudgetControllerError {}

/// In-memory hierarchical reservation controller. Persist its serialized snapshot with the
/// application's durable store; do not recreate it on each request or concurrent work can overbook.
#[derive(Clone, Debug, Default, Eq, PartialEq, Serialize, Deserialize)]
pub struct BudgetController {
    accounts: std::collections::BTreeMap<String, BudgetAccount>,
    reservations: std::collections::BTreeMap<String, BudgetReservation>,
}

impl BudgetController {
    pub fn add_account(&mut self, account: BudgetAccount) -> Result<(), BudgetControllerError> {
        if account.id.trim().is_empty() {
            return Err(BudgetControllerError::EmptyIdentifier);
        }
        if account.reserve_tokens > account.max_total_tokens {
            return Err(BudgetControllerError::ReserveExceedsLimit(account.id));
        }
        if self.accounts.contains_key(&account.id) {
            return Err(BudgetControllerError::DuplicateAccount(account.id));
        }
        self.accounts.insert(account.id.clone(), account);
        Ok(())
    }

    /// Reserve estimated input+output capacity against every matching account atomically.
    pub fn reserve(
        &mut self,
        id: impl Into<String>,
        scope: UsageScope,
        estimate: TokenEstimate,
        now_ms: TimestampMillis,
    ) -> Result<BudgetReservation, BudgetControllerError> {
        let id = id.into();
        if id.trim().is_empty() {
            return Err(BudgetControllerError::EmptyIdentifier);
        }
        if self.reservations.contains_key(&id) {
            return Err(BudgetControllerError::DuplicateReservation(id));
        }
        let requested_tokens = estimate
            .total()
            .ok_or(BudgetControllerError::CounterOverflow)?;
        let mut updates = Vec::new();
        let mut account_ids = Vec::new();
        for account in self.accounts.values() {
            if !account.scope.matches(&scope) {
                continue;
            }
            let usable = account
                .max_total_tokens
                .saturating_sub(account.reserve_tokens);
            let committed_and_reserved = account
                .used_tokens
                .checked_add(account.reserved_tokens)
                .ok_or(BudgetControllerError::CounterOverflow)?;
            let projected = committed_and_reserved
                .checked_add(requested_tokens)
                .ok_or(BudgetControllerError::CounterOverflow)?;
            if projected > usable {
                return Err(BudgetControllerError::InsufficientBudget {
                    account_id: account.id.clone(),
                    remaining_tokens: usable.saturating_sub(committed_and_reserved),
                    requested_tokens,
                });
            }
            updates.push((
                account.id.clone(),
                account
                    .reserved_tokens
                    .checked_add(requested_tokens)
                    .ok_or(BudgetControllerError::CounterOverflow)?,
            ));
            account_ids.push(account.id.clone());
        }
        for (account_id, reserved_tokens) in updates {
            if let Some(account) = self.accounts.get_mut(&account_id) {
                account.reserved_tokens = reserved_tokens;
            }
        }
        let reservation = BudgetReservation {
            id: id.clone(),
            scope,
            reserved_tokens: requested_tokens,
            account_ids,
            created_at_ms: now_ms,
        };
        self.reservations.insert(id, reservation.clone());
        Ok(reservation)
    }

    /// Settle a reservation using actual provider-reported usage. Actual usage is recorded even
    /// when it exceeds the estimate; future reservations then see the exhausted account.
    pub fn settle(
        &mut self,
        reservation_id: &str,
        actual_tokens: u64,
    ) -> Result<(), BudgetControllerError> {
        let reservation = self
            .reservations
            .get(reservation_id)
            .cloned()
            .ok_or_else(|| BudgetControllerError::UnknownReservation(reservation_id.to_owned()))?;
        let mut updates = Vec::new();
        for account_id in &reservation.account_ids {
            let account = self
                .accounts
                .get(account_id)
                .ok_or_else(|| BudgetControllerError::ReservationInvariant(account_id.clone()))?;
            let reserved = account
                .reserved_tokens
                .checked_sub(reservation.reserved_tokens)
                .ok_or_else(|| BudgetControllerError::ReservationInvariant(account.id.clone()))?;
            let used = account
                .used_tokens
                .checked_add(actual_tokens)
                .ok_or(BudgetControllerError::CounterOverflow)?;
            updates.push((account.id.clone(), reserved, used));
        }
        for (account_id, reserved, used) in updates {
            if let Some(account) = self.accounts.get_mut(&account_id) {
                account.reserved_tokens = reserved;
                account.used_tokens = used;
            }
        }
        self.reservations.remove(reservation_id);
        Ok(())
    }

    pub fn cancel(&mut self, reservation_id: &str) -> Result<(), BudgetControllerError> {
        let reservation = self
            .reservations
            .get(reservation_id)
            .cloned()
            .ok_or_else(|| BudgetControllerError::UnknownReservation(reservation_id.to_owned()))?;
        let mut updates = Vec::new();
        for account_id in &reservation.account_ids {
            let account = self
                .accounts
                .get(account_id)
                .ok_or_else(|| BudgetControllerError::ReservationInvariant(account_id.clone()))?;
            let reserved = account
                .reserved_tokens
                .checked_sub(reservation.reserved_tokens)
                .ok_or_else(|| BudgetControllerError::ReservationInvariant(account.id.clone()))?;
            updates.push((account.id.clone(), reserved));
        }
        for (account_id, reserved) in updates {
            if let Some(account) = self.accounts.get_mut(&account_id) {
                account.reserved_tokens = reserved;
            }
        }
        self.reservations.remove(reservation_id);
        Ok(())
    }

    /// Record usage that did not originate from this controller's reservation (e.g. a resumed
    /// provider session). All matching accounts are updated; overflow is rejected atomically.
    pub fn record_usage(
        &mut self,
        scope: &UsageScope,
        actual_tokens: u64,
    ) -> Result<(), BudgetControllerError> {
        let mut updates = Vec::new();
        for account in self.accounts.values() {
            if account.scope.matches(scope) {
                updates.push((
                    account.id.clone(),
                    account
                        .used_tokens
                        .checked_add(actual_tokens)
                        .ok_or(BudgetControllerError::CounterOverflow)?,
                ));
            }
        }
        for (account_id, used) in updates {
            if let Some(account) = self.accounts.get_mut(&account_id) {
                account.used_tokens = used;
            }
        }
        Ok(())
    }

    pub fn remaining_tokens(&self, account_id: &str) -> Option<u64> {
        self.accounts.get(account_id).map(|account| {
            account
                .max_total_tokens
                .saturating_sub(account.reserve_tokens)
                .saturating_sub(account.used_tokens)
                .saturating_sub(account.reserved_tokens)
        })
    }

    pub fn reservations(&self) -> &std::collections::BTreeMap<String, BudgetReservation> {
        &self.reservations
    }

    pub fn accounts(&self) -> &std::collections::BTreeMap<String, BudgetAccount> {
        &self.accounts
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn record(provider: &str, model: &str, input: u64, output: u64, cached: u64) -> UsageRecord {
        UsageRecord {
            provider_id: provider.to_owned(),
            model_id: model.to_owned(),
            project_id: None,
            agent_id: None,
            task_id: None,
            input_tokens: input,
            output_tokens: output,
            cached_input_tokens: cached,
            source: UsageSource::ProviderReported,
            recorded_at_ms: 1,
        }
    }

    #[test]
    fn ledger_aggregates_by_provider_and_model_without_double_counting_cache() {
        let mut ledger = UsageLedger::default();
        ledger.record(record("provider-a", "model-x", 100, 20, 30));
        ledger.record(record("provider-a", "model-x", 50, 10, 5));
        ledger.record(record("provider-b", "model-x", 999, 999, 0));

        let totals = ledger.totals_for("provider-a", "model-x").unwrap();
        assert_eq!(totals.input_tokens, 150);
        assert_eq!(totals.output_tokens, 30);
        assert_eq!(totals.cached_input_tokens, 35);
        assert_eq!(totals.records, 2);
    }

    #[test]
    fn budget_controller_protects_the_reserve_and_requests_context_reduction() {
        let decision = evaluate_budget(
            TokenBudget {
                max_total_tokens: Some(1_000),
                reserve_tokens: 100,
            },
            700,
            TokenEstimate {
                input_tokens: 250,
                output_tokens: 50,
            },
        );
        assert_eq!(
            decision,
            BudgetDecision::ReduceContext {
                max_input_tokens: 150,
                usable_limit: 900,
            }
        );
    }

    #[test]
    fn budget_controller_stops_when_output_alone_cannot_fit() {
        let decision = evaluate_budget(
            TokenBudget {
                max_total_tokens: Some(500),
                reserve_tokens: 50,
            },
            420,
            TokenEstimate {
                input_tokens: 20,
                output_tokens: 60,
            },
        );
        assert_eq!(
            decision,
            BudgetDecision::Stop {
                reason: BudgetStopReason::OutputEstimateExceedsRemainingBudget,
            }
        );
    }

    #[test]
    fn selector_never_discards_required_context() {
        let items = vec![
            ContextItem {
                id: "optional-low".into(),
                estimated_tokens: 500,
                relevance_milli: 100,
                required: false,
            },
            ContextItem {
                id: "policy".into(),
                estimated_tokens: 100,
                relevance_milli: 1000,
                required: true,
            },
            ContextItem {
                id: "optional-high".into(),
                estimated_tokens: 200,
                relevance_milli: 900,
                required: false,
            },
        ];
        let selected = select_context(&items, 350).unwrap();
        assert_eq!(selected.included_ids, vec!["policy", "optional-high"]);
        assert_eq!(selected.excluded_ids, vec!["optional-low"]);
        assert_eq!(selected.estimated_tokens, 300);
    }

    #[test]
    fn context_window_and_provider_quota_are_distinct_and_limits_fail_closed() {
        let context = ModelContextWindow {
            provider_id: "provider-a".into(),
            model_id: "model-x".into(),
            max_input_tokens: Some(32_000),
            max_output_tokens: Some(4_000),
            source: ObservationSource::ProviderReported,
            observed_at_ms: 1,
        };
        assert_eq!(context.max_input_tokens, Some(32_000));

        let request = RequestEnvelope {
            input_tokens: 900,
            output_tokens: 100,
            request_count: 1,
            estimated_cost_micros_usd: Some(25),
        };
        let quota = ProviderLimitSnapshot {
            provider_id: "provider-a".into(),
            model_id: Some("model-x".into()),
            metric: ProviderLimitMetric::TotalTokens,
            window: ProviderLimitWindow::Rolling {
                window_millis: 60_000,
            },
            limit: Some(1_000),
            remaining: Some(700),
            resets_at_ms: Some(60_000),
            source: ObservationSource::ProviderReported,
            observed_at_ms: 1,
        };
        assert_eq!(
            evaluate_provider_limit(&quota, request, UnknownLimitPolicy::Pause),
            ProviderLimitDecision::ReduceInput {
                max_input_tokens: 600
            }
        );
    }

    #[test]
    fn unknown_rate_limits_pause_by_default_and_can_only_be_allowed_explicitly() {
        let snapshot = ProviderLimitSnapshot {
            provider_id: "provider-a".into(),
            model_id: None,
            metric: ProviderLimitMetric::Requests,
            window: ProviderLimitWindow::DailyUtc,
            limit: None,
            remaining: None,
            resets_at_ms: None,
            source: ObservationSource::Unknown,
            observed_at_ms: 1,
        };
        let request = RequestEnvelope {
            input_tokens: 100,
            output_tokens: 20,
            request_count: 1,
            estimated_cost_micros_usd: None,
        };
        assert!(matches!(
            evaluate_provider_limit(&snapshot, request, UnknownLimitPolicy::Pause),
            ProviderLimitDecision::Pause {
                reason: LimitPauseReason::UnknownRemaining,
                ..
            }
        ));
        assert_eq!(
            evaluate_provider_limit(&snapshot, request, UnknownLimitPolicy::AllowWithWarning),
            ProviderLimitDecision::AllowWithUnknownLimit
        );
    }

    #[test]
    fn input_token_limit_does_not_subtract_output_tokens() {
        let snapshot = ProviderLimitSnapshot {
            provider_id: "provider-a".into(),
            model_id: Some("model-x".into()),
            metric: ProviderLimitMetric::InputTokens,
            window: ProviderLimitWindow::Rolling {
                window_millis: 60_000,
            },
            limit: Some(1_000),
            remaining: Some(700),
            resets_at_ms: None,
            source: ObservationSource::ProviderReported,
            observed_at_ms: 1,
        };
        let request = RequestEnvelope {
            input_tokens: 900,
            output_tokens: 100,
            request_count: 1,
            estimated_cost_micros_usd: None,
        };
        assert_eq!(
            evaluate_provider_limit(&snapshot, request, UnknownLimitPolicy::Pause),
            ProviderLimitDecision::ReduceInput {
                max_input_tokens: 700
            }
        );
    }

    #[test]
    fn total_token_quota_pauses_when_output_alone_exceeds_remaining_capacity() {
        let snapshot = ProviderLimitSnapshot {
            provider_id: "provider-a".into(),
            model_id: None,
            metric: ProviderLimitMetric::TotalTokens,
            window: ProviderLimitWindow::DailyUtc,
            limit: Some(1_000),
            remaining: Some(50),
            resets_at_ms: None,
            source: ObservationSource::ProviderReported,
            observed_at_ms: 1,
        };
        let request = RequestEnvelope {
            input_tokens: 1,
            output_tokens: 100,
            request_count: 1,
            estimated_cost_micros_usd: None,
        };
        assert_eq!(
            evaluate_provider_limit(&snapshot, request, UnknownLimitPolicy::Pause),
            ProviderLimitDecision::Pause {
                metric: ProviderLimitMetric::TotalTokens,
                reason: LimitPauseReason::RequestExceedsRemaining,
            }
        );
    }

    #[test]
    fn context_window_is_checked_separately_from_provider_quota() {
        let context = ModelContextWindow {
            provider_id: "provider-a".into(),
            model_id: "model-x".into(),
            max_input_tokens: Some(32_000),
            max_output_tokens: Some(4_000),
            source: ObservationSource::ProviderReported,
            observed_at_ms: 1,
        };
        let request = RequestEnvelope {
            input_tokens: 33_000,
            output_tokens: 2_000,
            request_count: 1,
            estimated_cost_micros_usd: None,
        };
        assert_eq!(
            evaluate_context_window(&context, request, UnknownLimitPolicy::Pause),
            ContextWindowDecision::ReduceInput {
                max_input_tokens: 32_000
            }
        );
    }

    #[test]
    fn hierarchical_budgets_reserve_atomically_across_project_and_provider_caps() {
        let mut controller = BudgetController::default();
        controller
            .add_account(BudgetAccount {
                id: "project-cap".into(),
                scope: BudgetScope {
                    project_id: Some("project-a".into()),
                    ..BudgetScope::default()
                },
                max_total_tokens: 500,
                reserve_tokens: 100,
                used_tokens: 0,
                reserved_tokens: 0,
            })
            .unwrap();
        controller
            .add_account(BudgetAccount {
                id: "provider-model-cap".into(),
                scope: BudgetScope {
                    provider_id: Some("provider-a".into()),
                    model_id: Some("model-x".into()),
                    ..BudgetScope::default()
                },
                max_total_tokens: 350,
                reserve_tokens: 0,
                used_tokens: 0,
                reserved_tokens: 0,
            })
            .unwrap();

        let scope = UsageScope {
            provider_id: "provider-a".into(),
            model_id: "model-x".into(),
            project_id: Some("project-a".into()),
            agent_id: Some("agent-1".into()),
            task_id: Some("task-1".into()),
        };
        controller
            .reserve(
                "reservation-1",
                scope.clone(),
                TokenEstimate {
                    input_tokens: 200,
                    output_tokens: 100,
                },
                1,
            )
            .unwrap();
        assert_eq!(controller.remaining_tokens("project-cap"), Some(100));
        assert_eq!(controller.remaining_tokens("provider-model-cap"), Some(50));

        assert_eq!(
            controller.reserve(
                "reservation-2",
                scope.clone(),
                TokenEstimate {
                    input_tokens: 40,
                    output_tokens: 20,
                },
                2
            ),
            Err(BudgetControllerError::InsufficientBudget {
                account_id: "provider-model-cap".into(),
                remaining_tokens: 50,
                requested_tokens: 60,
            })
        );
        // Failed reservations do not partially reserve the broader project account.
        assert_eq!(controller.remaining_tokens("project-cap"), Some(100));
        controller.settle("reservation-1", 320).unwrap();
        assert_eq!(controller.remaining_tokens("project-cap"), Some(80));
        assert_eq!(controller.remaining_tokens("provider-model-cap"), Some(30));
    }

    #[test]
    fn cancelling_a_reservation_releases_every_matching_account() {
        let mut controller = BudgetController::default();
        controller
            .add_account(BudgetAccount {
                id: "agent-cap".into(),
                scope: BudgetScope {
                    agent_id: Some("agent-1".into()),
                    ..BudgetScope::default()
                },
                max_total_tokens: 1_000,
                reserve_tokens: 100,
                used_tokens: 200,
                reserved_tokens: 0,
            })
            .unwrap();
        let scope = UsageScope {
            provider_id: "p".into(),
            model_id: "m".into(),
            project_id: Some("project".into()),
            agent_id: Some("agent-1".into()),
            task_id: Some("task".into()),
        };
        controller
            .reserve(
                "r1",
                scope,
                TokenEstimate {
                    input_tokens: 300,
                    output_tokens: 100,
                },
                1,
            )
            .unwrap();
        assert_eq!(controller.remaining_tokens("agent-cap"), Some(300));
        controller.cancel("r1").unwrap();
        assert_eq!(controller.remaining_tokens("agent-cap"), Some(700));
        assert!(controller.reservations().is_empty());
    }

    #[test]
    fn budget_controller_snapshot_preserves_active_reservations_across_restart() {
        let mut controller = BudgetController::default();
        controller
            .add_account(BudgetAccount {
                id: "project".into(),
                scope: BudgetScope {
                    project_id: Some("p".into()),
                    ..BudgetScope::default()
                },
                max_total_tokens: 1_000,
                reserve_tokens: 100,
                used_tokens: 50,
                reserved_tokens: 0,
            })
            .unwrap();
        controller
            .reserve(
                "pending-task",
                UsageScope {
                    provider_id: "provider".into(),
                    model_id: "model".into(),
                    project_id: Some("p".into()),
                    agent_id: Some("agent".into()),
                    task_id: Some("task".into()),
                },
                TokenEstimate {
                    input_tokens: 300,
                    output_tokens: 100,
                },
                42,
            )
            .unwrap();

        let serialized = serde_json::to_string(&controller).unwrap();
        let mut restored: BudgetController = serde_json::from_str(&serialized).unwrap();
        assert_eq!(restored.remaining_tokens("project"), Some(450));
        restored.settle("pending-task", 350).unwrap();
        assert_eq!(restored.accounts()["project"].used_tokens, 400);
        assert_eq!(restored.remaining_tokens("project"), Some(500));
    }

    #[test]
    fn settlement_uses_the_accounts_captured_when_reserving() {
        let mut controller = BudgetController::default();
        controller
            .add_account(BudgetAccount {
                id: "initial".into(),
                scope: BudgetScope {
                    project_id: Some("p".into()),
                    ..BudgetScope::default()
                },
                max_total_tokens: 1_000,
                reserve_tokens: 0,
                used_tokens: 0,
                reserved_tokens: 0,
            })
            .unwrap();
        let scope = UsageScope {
            provider_id: "provider".into(),
            model_id: "model".into(),
            project_id: Some("p".into()),
            agent_id: None,
            task_id: None,
        };
        controller
            .reserve(
                "r",
                scope,
                TokenEstimate {
                    input_tokens: 100,
                    output_tokens: 0,
                },
                1,
            )
            .unwrap();
        controller
            .add_account(BudgetAccount {
                id: "added-later".into(),
                scope: BudgetScope {
                    project_id: Some("p".into()),
                    ..BudgetScope::default()
                },
                max_total_tokens: 1_000,
                reserve_tokens: 0,
                used_tokens: 0,
                reserved_tokens: 0,
            })
            .unwrap();
        controller.settle("r", 90).unwrap();
        assert_eq!(controller.accounts()["initial"].used_tokens, 90);
        assert_eq!(controller.accounts()["added-later"].used_tokens, 0);
    }

    #[test]
    fn usage_ledger_can_report_project_agent_task_and_provenance_totals() {
        let mut ledger = UsageLedger::default();
        let mut provider = record("p", "m", 100, 20, 10);
        provider.project_id = Some("project".into());
        provider.agent_id = Some("agent".into());
        provider.task_id = Some("task".into());
        ledger.record(provider);
        let mut estimate = record("p", "m", 40, 10, 0);
        estimate.project_id = Some("project".into());
        estimate.agent_id = Some("agent".into());
        estimate.task_id = Some("other-task".into());
        estimate.source = UsageSource::LocallyEstimated;
        ledger.record(estimate);

        let totals = ledger.totals_for_project("project").unwrap();
        assert_eq!(totals.records, 2);
        assert_eq!(totals.provider_reported_records, 1);
        assert_eq!(totals.locally_estimated_records, 1);
        assert_eq!(ledger.totals_for_agent("agent").unwrap().records, 2);
        assert_eq!(ledger.totals_for_task("task").unwrap().records, 1);
    }

    #[test]
    fn selector_reports_when_mandatory_context_does_not_fit() {
        let items = vec![
            ContextItem {
                id: "instructions".into(),
                estimated_tokens: 100,
                relevance_milli: 1000,
                required: true,
            },
            ContextItem {
                id: "security".into(),
                estimated_tokens: 100,
                relevance_milli: 1000,
                required: true,
            },
        ];
        assert_eq!(
            select_context(&items, 150),
            Err(ContextSelectionError::RequiredContextExceedsBudget {
                required_tokens: 200,
                budget_tokens: 150,
            })
        );
    }
}
