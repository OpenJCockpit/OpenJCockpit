# ControlTower (discovery) rules, part of the openjcockpit.workflow decision (see workflow_decision.rego).
#
# ai-control-service asks embabel-agent-service, which asks OPA with the PolicyDecisionContext as input:
#   action                 discovery.spec.approve | discovery.queue.dispatch
#   userId                 the caller's username (from the token)
#   additionalAttributes   userRoles (from the token), createdBy, acceptanceCriteriaCount, containsSecret,
#                          specCount. Spec text never reaches OPA: ai-control-service scans it for secrets itself.
#
# Every rule adds a reason to discovery_deny; a step is allowed when no rule denies it. Tune the values in
# discovery_config below.
package openjcockpit.workflow

discovery_config := {
	# Four-eyes principle: whoever generated a spec may not approve it.
	"require_four_eyes": false,
	# A spec needs this many acceptance criteria ("- [ ] ..." items) before approval.
	"min_acceptance_criteria": 2,
	# A dispatch freeze (a release or an incident) stops all specs going to the spec queue.
	"dispatch_freeze": false,
	# Defence in depth on top of ai-control-service's route roles.
	"writer_roles": {"openjcockpit-operator", "openjcockpit-admin"},
	"dispatch_roles": {"openjcockpit-operator", "openjcockpit-admin"},
}

discovery_actions := {"discovery.spec.approve", "discovery.queue.dispatch"}

discovery_action if {
	discovery_actions[input.action]
}

default discovery_roles := []

discovery_roles := input.additionalAttributes.userRoles if {
	is_array(input.additionalAttributes.userRoles)
}

discovery_has_role(allowed) if {
	some role in discovery_roles
	allowed[role]
}

discovery_deny contains "You need a role that may change specs (operator or admin)" if {
	discovery_action
	not discovery_has_role(discovery_config.writer_roles)
}

discovery_deny contains "The person who generated this spec may not approve it (four-eyes principle)" if {
	input.action == "discovery.spec.approve"
	discovery_config.require_four_eyes
	input.additionalAttributes.createdBy == input.userId
}

default discovery_criteria_count := 0

discovery_criteria_count := input.additionalAttributes.acceptanceCriteriaCount if {
	is_number(input.additionalAttributes.acceptanceCriteriaCount)
}

discovery_deny contains msg if {
	input.action == "discovery.spec.approve"
	discovery_criteria_count < discovery_config.min_acceptance_criteria
	msg := sprintf(
		"A spec needs at least %d acceptance criteria before approval; this one has %d",
		[discovery_config.min_acceptance_criteria, discovery_criteria_count],
	)
}

discovery_deny contains "The spec contains what looks like a private key or access token; remove it before approval" if {
	input.action == "discovery.spec.approve"
	input.additionalAttributes.containsSecret == true
}

discovery_deny contains "Dispatch is frozen: no specs may be sent to the spec queue right now" if {
	input.action == "discovery.queue.dispatch"
	discovery_config.dispatch_freeze
}

discovery_deny contains "Your role may not dispatch specs to the spec queue" if {
	input.action == "discovery.queue.dispatch"
	not discovery_has_role(discovery_config.dispatch_roles)
}
