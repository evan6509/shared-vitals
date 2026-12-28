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
    "actual_linked_hardcore_wait_and_countdown_are_compatible",
    "actual_linked_wait_respawns_victim_without_reopening_run",
}


def verify(path: Path) -> None:
    passed = set()
    for case in ElementTree.parse(path).iter("testcase"):
        name = case.get("name", "")
        if not name.startswith(TEST_PREFIX):
            continue
        if case.find("skipped") is not None:
            continue
        if case.find("failure") is not None or case.find("error") is not None:
            raise ValueError(f"Shared Vitals GameTest failed: {name}")
        passed.add(name.removeprefix(TEST_PREFIX))
    missing = REQUIRED_TESTS - passed
    if missing:
        raise ValueError(f"Missing completed Shared Vitals GameTests: {', '.join(sorted(missing))}")
    print(f"Verified {len(passed)} Shared Vitals GameTests in {path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    try:
        verify(args.report)
    except (OSError, ElementTree.ParseError, ValueError) as error:
        parser.exit(1, f"{error}\n")
