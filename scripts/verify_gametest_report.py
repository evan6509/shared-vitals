"""Check that a fresh Fabric GameTest report includes the core gameplay cases."""

import argparse
from pathlib import Path
from xml.etree import ElementTree


TEST_PREFIX = "shared_vitals_tests:shared_vitals_game_tests_"
REQUIRED_TESTS = {
    "shared_hit_sends_hurt_feedback_without_another_hit",
    "effect_icons_and_durations_are_shared_without_multiplying_ticks",
    "zero_absorption_capacity_limits_grants_and_late_joins",
    "timed_absorption_expires_with_capped_tick_leader",
    "milk_clears_shared_health_boost_before_the_next_hit",
    "natural_regeneration_uses_shared_health_cap",
    "shared_death_and_respawns",
    "world_data_survives_disk_reload",
    "linked_command_requires_operator_and_installed_mod",
    "linked_mode_shares_vitals_but_reports_only_original_death",
    "linked_respawns_and_late_arrivals_stay_spectator",
    "ended_linked_world_requires_explicit_standalone_recovery",
    "peaceful_fractional_saturation_survives_save",
    "stale_dead_player_cannot_change_next_life",
    "lethal_damage_fires_once_per_member",
    "credits_return_delivers_pending_death_once",
    "credits_disconnect_persists_death_until_same_profile_rejoins",
    "same_profile_reconnect_adopts_spent_pool",
    "infinite_effect_clock_survives_handoff_and_reload",
    "shared_sound_respects_range_and_source",
}
LINKED_PREFIX = "shared_vitals_tests:linked_hardcore_game_tests_"
LINKED_TESTS = {
    "linked_startup_before_first_standalone_respawn",
    "linked_mode_defers_historical_standalone_death",
    "actual_linked_hardcore_wait_and_countdown_are_compatible",
    "actual_linked_wait_respawns_victim_without_reopening_run",
}
SCENARIO_TESTS = {
    "death": "death_selected_death_and_respawn",
    "wait": "wait_validated_wait_and_countdown",
    "direct": "direct_validated_direct_countdown",
    "none": "none_unselected_modifier_stays_inactive",
}


def verify(path: Path, linked: bool = False, scenario: str | None = None) -> None:
    required = {TEST_PREFIX + name for name in REQUIRED_TESTS}
    if scenario:
        required = {"shared_vitals_tests:" + SCENARIO_TESTS[scenario]}
    elif linked:
        required.update(LINKED_PREFIX + name for name in LINKED_TESTS)
    passed = set()
    for case in ElementTree.parse(path).iter("testcase"):
        name = case.get("name", "")
        if not name.startswith("shared_vitals_tests:"):
            continue
        if case.find("skipped") is not None:
            continue
        if case.find("failure") is not None or case.find("error") is not None:
            raise ValueError(f"Shared Vitals GameTest failed: {name}")
        passed.add(name)
    missing = required - passed
    if missing:
        raise ValueError(f"Missing completed Shared Vitals GameTests: {', '.join(sorted(missing))}")
    print(f"Verified {len(passed)} Shared Vitals GameTests in {path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--linked", action="store_true", help="Require the full legacy Linked Hardcore suite")
    mode.add_argument("--scenario", choices=SCENARIO_TESTS, help="Require this isolated Linked Hardcore run")
    args = parser.parse_args()
    try:
        verify(args.report, args.linked, args.scenario)
    except (OSError, ElementTree.ParseError, ValueError) as error:
        parser.exit(1, f"{error}\n")
