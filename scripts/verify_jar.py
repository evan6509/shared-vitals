"""Reject a release JAR with missing entrypoint or incorrect mod metadata."""

import json
from pathlib import Path
import sys
from zipfile import ZipFile


TARGET_DEPENDENCIES = {
    "26.2": (">=0.19.3", ">=0.154.2"),
    "26.3": (">=0.19.5", ">=0.165.0"),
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
        class_package = "com/evanchubbuck/sharedvitals/"
        production = {
            "SharedVitalsMod", "SharedVitalsState", "LinkedHardcoreCompat", "FoodSnapshot",
            "SharedEffects", "SharedVitalsCommands", "SharedVitalsSettings", "SharedVitalsMixinPlugin",
            "mixin/LinkedHardcoreTransferMixin",
        }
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
        if mixins.get("package") != "com.evanchubbuck.sharedvitals.mixin":
            raise ValueError("Unexpected mixin package")
        production.update("mixin/" + mixin for mixin in expected_mixins)
        for name in sorted(production):
            jar.getinfo(class_package + name + ".class")
        # Allow nested production types, but no same-package GameTest fixtures or helpers.
        if "fabric-gametest" in metadata.get("entrypoints", {}) or any(
            name.startswith(class_package) and name.endswith(".class")
            and name[len(class_package):-6].split("$", 1)[0] not in production
            for name in jar.namelist()
        ):
            raise ValueError("GameTest or unexpected classes must not be shipped in the mod JAR")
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
