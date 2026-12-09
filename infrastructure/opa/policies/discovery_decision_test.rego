# Unit tests for discovery_decision.rego: `opa test infrastructure/opa/policies -v`.
package openjcockpit.workflow

operator := ["openjcockpit-operator"]

approve(attributes) := {
	"action": "discovery.spec.approve",
	"userId": "alice",
	"additionalAttributes": object.union({"userRoles": operator}, attributes),
}

dispatch(attributes) := {
	"action": "discovery.queue.dispatch",
	"userId": "alice",
	"additionalAttributes": object.union({"userRoles": operator, "specCount": 2}, attributes),
}

test_approval_with_enough_criteria_is_allowed if {
	d := decision with input as approve({"acceptanceCriteriaCount": 2, "containsSecret": false, "createdBy": "alice"})
	d.allowed == true
	d.auditTags == ["controltower"]
}

test_discovery_step_needs_no_workflow_id if {
	d := decision with input as dispatch({})
	d.allowed == true
}

test_approval_with_too_few_criteria_is_denied if {
	d := decision with input as approve({"acceptanceCriteriaCount": 1, "containsSecret": false})
	d.allowed == false
	d.reason == "A spec needs at least 2 acceptance criteria before approval; this one has 1"
}

test_approval_without_a_criteria_count_is_denied if {
	d := decision with input as approve({"containsSecret": false})
	d.allowed == false
}

test_approval_of_a_spec_with_a_secret_is_denied if {
	d := decision with input as approve({"acceptanceCriteriaCount": 3, "containsSecret": true})
	d.allowed == false
	contains(d.reason, "private key or access token")
}

test_four_eyes_denies_the_author_when_required if {
	d := decision with input as approve({"acceptanceCriteriaCount": 3, "containsSecret": false, "createdBy": "alice"})
		with discovery_config as object.union(discovery_config, {"require_four_eyes": true})
	d.allowed == false
	contains(d.reason, "four-eyes")
}

test_four_eyes_allows_another_person if {
	d := decision with input as approve({"acceptanceCriteriaCount": 3, "containsSecret": false, "createdBy": "bob"})
		with discovery_config as object.union(discovery_config, {"require_four_eyes": true})
	d.allowed == true
}

test_a_viewer_may_not_take_discovery_steps if {
	every request in [
		approve({"acceptanceCriteriaCount": 3, "containsSecret": false, "userRoles": ["openjcockpit-viewer"]}),
		dispatch({"userRoles": ["openjcockpit-viewer"]}),
		dispatch({"userRoles": "not-a-list"}),
	] {
		d := decision with input as request
		d.allowed == false
	}
}

test_dispatch_freeze_denies_dispatch if {
	d := decision with input as dispatch({})
		with discovery_config as object.union(discovery_config, {"dispatch_freeze": true})
	d.allowed == false
	d.reason == "Dispatch is frozen: no specs may be sent to the spec queue right now"
}

test_multiple_reasons_are_joined_in_order if {
	d := decision with input as approve({"acceptanceCriteriaCount": 0, "containsSecret": true, "userRoles": []})
	d.allowed == false
	d.reason == concat("; ", [
		"A spec needs at least 2 acceptance criteria before approval; this one has 0",
		"The spec contains what looks like a private key or access token; remove it before approval",
		"You need a role that may change specs (operator or admin)",
	])
}

test_other_actions_are_not_discovery_steps if {
	not discovery_action with input as {"action": "workflow.start"}
}
