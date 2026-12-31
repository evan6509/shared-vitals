"""Reject a release JAR with missing entrypoint or incorrect mod metadata."""

import json
from pathlib import Path
import sys
from zipfile import ZipFile


TARGET_DEPENDENCIES = {
    "26.2": (">=0.19.3", ">=0.154.2"),
    "26.3": (">=0.19.5", ">=0.165.0"),
    "26.4": (">=0.20.1", ">=0.169.4"),
    "26.4.1": (">=0.20.1", ">=0.170.1"),
}


def verify(path: Path, expected_version: str) -> None:
    _, _, minecraft = expected_version.rpartition("+mc")
    if minecraft not in TARGET_DEPENDENCIES:
        raise ValueError(f"Unsupported Minecraft target in version {expected_version!r}")
    loader, fabric_api = TARGET_DEPENDENCIES[minecraft]

    with ZipFile(path) as jar:
        corrupt_entry = jar.testzip()
        if corrupt_entry is not None:
            raise ValueError(f"Corrupt JAR entry: {corrupt_entry}")
        metadata = json.loads(jar.read("fabric.mod.json"))
        expected = {
            "id": "shared_vitals",
            "name": "Shared Vitals",
            "version": expected_version,
        }
        for key, value in expected.items():
            if metadata.get(key) != value:
                raise ValueError(f"Unexpected {key}: {metadata.get(key)!r}; expected {value!r}")
        entrypoint = "com.evanchubbuck.sharedvitals.SharedVitalsMod"
        if metadata.get("entrypoints", {}).get("main") != [entrypoint]:
            raise ValueError("Unexpected main entrypoint")
        jar.getinfo(entrypoint.replace(".", "/") + ".class")
        jar.getinfo("com/evanchubbuck/sharedvitals/SharedVitalsState.class")
        jar.getinfo("com/evanchubbuck/sharedvitals/SharedEffects.class")
        jar.getinfo("com/evanchubbuck/sharedvitals/SharedVitalsCommands.class")
        jar.getinfo("com/evanchubbuck/sharedvitals/SharedVitalsSettings.class")
        jar.getinfo("com/evanchubbuck/sharedvitals/SharedVitalsMixinPlugin.class")
        jar.getinfo("com/evanchubbuck/sharedvitals/mixin/LinkedHardcoreTransferMixin.class")
        if metadata.get("mixins") != ["shared_vitals.mixins.json"]:
            raise ValueError("Missing shared vitals mixin configuration")
        mixins = json.loads(jar.read("shared_vitals.mixins.json"))
        if mixins.get("plugin") != "com.evanchubbuck.sharedvitals.SharedVitalsMixinPlugin":
            raise ValueError("Missing optional integration mixin plugin")
        if not mixins.get("required") or mixins.get("injectors", {}).get("defaultRequire") != 1:
            raise ValueError("Gameplay mixins must be required")
        expected_mixins = {
            "FoodDataAccessor", "FoodDataMixin", "LivingEntityMixin", "MobEffectInstanceAccessor", "MobEffectInstanceMixin", "PlayerAccessor",
            "ServerPlayerGameModeMixin", "ServerPlayerMixin",
        }
        if set(mixins.get("mixins", [])) != expected_mixins:
            raise ValueError("Unexpected gameplay mixin list")
        for mixin in expected_mixins:
            jar.getinfo((mixins["package"] + "." + mixin).replace(".", "/") + ".class")
        class_package = "com/evanchubbuck/sharedvitals/"
        test_classes = tuple(class_package + name for name in (
            "SharedVitalsGameTests", "LinkedHardcoreGameTests", "LinkedRunGameTests", "DamageCooldown",
        ))
        if any(name.startswith(test_classes) for name in jar.namelist()):
            raise ValueError("GameTest classes must not be shipped in the mod JAR")
        if metadata.get("jars") or any(
            name.endswith(".jar") or (name.endswith(".class") and not name.startswith(class_package))
            for name in jar.namelist()
        ):
            raise ValueError("Shared Vitals must not bundle another mod or dependency")
        if metadata.get("suggests", {}).get("linkedhardcore") != "*":
            raise ValueError("Expected optional Linked Hardcore integration")
        expected_dependencies = {
            "minecraft": minecraft,
            "fabricloader": loader,
            "fabric-api": fabric_api,
            "java": ">=25",
        }
        if metadata.get("depends") != expected_dependencies:
            raise ValueError(f"Unexpected dependencies: {metadata.get('depends')!r}; expected {expected_dependencies!r}")
    print(f"Verified {path.name}: {expected_version}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("Usage: verify_jar.py JAR EXPECTED_VERSION")
    verify(Path(sys.argv[1]), sys.argv[2])
