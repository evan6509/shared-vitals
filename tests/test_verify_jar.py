from pathlib import Path
from string import Template
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from scripts.verify_jar import verify

ROOT = Path(__file__).resolve().parents[1] / "src/main"
PACKAGE = "com/evanchubbuck/sharedvitals/"
VERSION = "0.1.0+mc26.2"


class ReleaseJarTests(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "test.jar"

    def archive(self, *, omit=None, extra=None):
        resources = ROOT / "resources"
        metadata = Template((resources / "fabric.mod.json").read_text()).substitute(
            version=VERSION, minecraftVersion="26.2", loaderVersion="0.19.3", fabricApiMinimum="0.154.2"
        )
        with ZipFile(self.path, "w") as jar:
            jar.writestr("fabric.mod.json", metadata)
            jar.write(resources / "shared_vitals.mixins.json", "shared_vitals.mixins.json")
            for source in (ROOT / "java").rglob("*.java"):
                name = source.relative_to(ROOT / "java").with_suffix(".class").as_posix()
                if name != omit:
                    jar.writestr(name, b"")
            if extra:
                jar.writestr(PACKAGE + extra + ".class", b"")

    def test_production_classes(self):
        self.archive()
        verify(self.path, VERSION)

    def test_missing_selector(self):
        self.archive(omit=PACKAGE + "LinkedHardcoreCompat.class")
        with self.assertRaisesRegex(KeyError, "LinkedHardcoreCompat"):
            verify(self.path, VERSION)

    def test_test_classes_and_nested_types(self):
        for fixture in ("ModifierSelectionGameTests", "ModifierSelectionGameTests$1",
                        "SharedVitalsGameTests$Fixture", "DamageCooldown", "FutureGameTests$Helper", "TestHelper$Inner"):
            with self.subTest(fixture=fixture):
                self.archive(extra=fixture)
                with self.assertRaisesRegex(ValueError, "GameTest"):
                    verify(self.path, VERSION)
