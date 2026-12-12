#![forbid(unsafe_code)]

//! Capability-driven agent discovery and task-specific routing.
//!
//! Provider names are metadata, not hard-coded roles. Unknown budgets and context
//! windows remain unknown unless the caller explicitly allows them.

use agent_protocol::{AgentAvailability, AgentDescriptor};
use std::collections::{BTreeSet, HashSet};

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AgentOffer {
    pub descriptor: AgentDescriptor,
    /// None means the adapter cannot determine a trustworthy remaining token budget.
    pub remaining_budget_tokens: Option<u64>,
    /// Task-specific suitability supplied by measured history or a configured policy (0..=1000).
    pub quality_fit_milli: u16,
    /// Recent verified reliability (0..=1000), not a model's self-reported confidence.
    pub reliability_milli: u16,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TaskProfile {
    pub required_capabilities: Vec<agent_protocol::AgentCapability>,
    pub required_context_tokens: u64,
    pub estimated_total_tokens: u64,
    pub max_agents: usize,
    pub allow_unknown_context_window: bool,
    pub allow_unknown_budget: bool,
    pub excluded_providers: BTreeSet<String>,
    pub prefer_provider_diversity: bool,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RankedAgent {
    pub offer: AgentOffer,
    pub score: u32,
    pub context_headroom_milli: Option<u16>,
    pub budget_headroom_milli: Option<u16>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum RegistryError {
    EmptyAgentId,
}

fn ratio_headroom(limit: u64, required: u64) -> u16 {
    if limit == 0 {
        return 0;
    }
    let remaining = limit.saturating_sub(required);
    ((u128::from(remaining) * 1000) / u128::from(limit)).min(1000) as u16
}

/// Returns eligible agents sorted by deterministic score and stable ID tie-breaker.
pub fn rank_agents(
    offers: &[AgentOffer],
    task: &TaskProfile,
) -> Result<Vec<RankedAgent>, RegistryError> {
    let mut ranked = Vec::new();

    for offer in offers {
        let descriptor = &offer.descriptor;
        if descriptor.id.as_str().trim().is_empty() {
            return Err(RegistryError::EmptyAgentId);
        }
        if descriptor.availability != AgentAvailability::Available {
            continue;
        }
        if task.excluded_providers.contains(&descriptor.provider_id) {
            continue;
        }
        if !task
            .required_capabilities
            .iter()
            .all(|required| descriptor.capabilities.contains(required))
        {
            continue;
        }

        let context_headroom = match descriptor.context_window_tokens {
            Some(limit) if limit >= task.required_context_tokens => {
                Some(ratio_headroom(limit, task.required_context_tokens))
            }
            Some(_) => continue,
            None if task.allow_unknown_context_window => None,
            None => continue,
        };

        let budget_headroom = match offer.remaining_budget_tokens {
            Some(remaining) if remaining >= task.estimated_total_tokens => {
                Some(ratio_headroom(remaining, task.estimated_total_tokens))
            }
            Some(_) => continue,
            None if task.allow_unknown_budget => None,
            None => continue,
        };

        let quality = u32::from(offer.quality_fit_milli.min(1000));
        let reliability = u32::from(offer.reliability_milli.min(1000));
        // Unknown headroom contributes no bonus: it is not treated as unlimited capacity.
        let context_bonus = u32::from(context_headroom.unwrap_or(0));
        let budget_bonus = u32::from(budget_headroom.unwrap_or(0));
        let score = quality * 2 + reliability + context_bonus / 4 + budget_bonus / 4;

        ranked.push(RankedAgent {
            offer: offer.clone(),
            score,
            context_headroom_milli: context_headroom,
            budget_headroom_milli: budget_headroom,
        });
    }

    ranked.sort_by(|a, b| {
        b.score.cmp(&a.score).then_with(|| {
            a.offer
                .descriptor
                .id
                .as_str()
                .cmp(b.offer.descriptor.id.as_str())
        })
    });
    Ok(ranked)
}

/// Picks the strongest team. When diversity is preferred, it chooses one agent per provider
/// first, then fills remaining slots from the ranked list if there are not enough providers.
pub fn select_team(ranked: &[RankedAgent], task: &TaskProfile) -> Vec<RankedAgent> {
    if task.max_agents == 0 {
        return Vec::new();
    }

    let mut selected = Vec::new();
    let mut selected_ids = HashSet::<String>::new();
    let mut selected_providers = HashSet::<String>::new();

    if task.prefer_provider_diversity {
        for candidate in ranked {
            if selected.len() >= task.max_agents {
                break;
            }
            let id = candidate.offer.descriptor.id.as_str().to_owned();
            let provider = candidate.offer.descriptor.provider_id.clone();
            if !selected_providers.contains(&provider) && selected_ids.insert(id) {
                selected_providers.insert(provider);
                selected.push(candidate.clone());
            }
        }
    }

    for candidate in ranked {
        if selected.len() >= task.max_agents {
            break;
        }
        let id = candidate.offer.descriptor.id.as_str().to_owned();
        if selected_ids.insert(id) {
            selected.push(candidate.clone());
        }
    }

    selected
}

#[cfg(test)]
mod tests {
    use super::*;
    use agent_protocol::AgentCapability;
    use antigem_core::StableId;

    fn offer(
        id: &str,
        provider: &str,
        quality: u16,
        availability: AgentAvailability,
    ) -> AgentOffer {
        AgentOffer {
            descriptor: AgentDescriptor {
                id: StableId::new(id).unwrap(),
                provider_id: provider.to_owned(),
                model_id: "model".to_owned(),
                display_name: id.to_owned(),
                capabilities: vec![
                    AgentCapability::Research,
                    AgentCapability::SoftwareEngineering,
                ],
                availability,
                context_window_tokens: Some(32_000),
            },
            remaining_budget_tokens: Some(20_000),
            quality_fit_milli: quality,
            reliability_milli: 800,
        }
    }

    fn profile() -> TaskProfile {
        TaskProfile {
            required_capabilities: vec![AgentCapability::SoftwareEngineering],
            required_context_tokens: 8_000,
            estimated_total_tokens: 10_000,
            max_agents: 3,
            allow_unknown_context_window: false,
            allow_unknown_budget: false,
            excluded_providers: BTreeSet::new(),
            prefer_provider_diversity: true,
        }
    }

    #[test]
    fn only_capable_available_and_budget_safe_agents_are_ranked() {
        let offline = offer("offline", "p1", 1000, AgentAvailability::Unavailable);
        let mut limited = offer("limited", "p2", 1000, AgentAvailability::Available);
        limited.remaining_budget_tokens = Some(100);
        let mut incapable = offer("incapable", "p3", 1000, AgentAvailability::Available);
        incapable.descriptor.capabilities.clear();
        let eligible = offer("eligible", "p4", 700, AgentAvailability::Available);

        let ranked =
            rank_agents(&[offline, limited, incapable, eligible.clone()], &profile()).unwrap();
        assert_eq!(ranked.len(), 1);
        assert_eq!(ranked[0].offer.descriptor.id, eligible.descriptor.id);
    }

    #[test]
    fn provider_diversity_is_preferred_but_does_not_block_team_completion() {
        let ranked = rank_agents(
            &[
                offer("a", "provider-1", 1000, AgentAvailability::Available),
                offer("b", "provider-1", 950, AgentAvailability::Available),
                offer("c", "provider-2", 900, AgentAvailability::Available),
            ],
            &profile(),
        )
        .unwrap();
        let selected = select_team(&ranked, &profile());
        assert_eq!(selected.len(), 3);
        assert_eq!(selected[0].offer.descriptor.provider_id, "provider-1");
        assert_eq!(selected[1].offer.descriptor.provider_id, "provider-2");
    }

    #[test]
    fn unknown_context_or_budget_requires_explicit_opt_in() {
        let mut candidate = offer("a", "p", 900, AgentAvailability::Available);
        candidate.descriptor.context_window_tokens = None;
        candidate.remaining_budget_tokens = None;
        assert!(rank_agents(&[candidate.clone()], &profile())
            .unwrap()
            .is_empty());

        let mut task = profile();
        task.allow_unknown_context_window = true;
        task.allow_unknown_budget = true;
        assert_eq!(rank_agents(&[candidate], &task).unwrap().len(), 1);
    }
}
