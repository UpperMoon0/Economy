"""Repository boundary contracts. Full matrix tests live with the central pipeline."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
TARGETS = (
    "common-1.20.1", "common-1.21.1",
    "fabric-1.20.1",
    "forge-1.20.1",
    "fabric-1.21.1",
    "neoforge-1.21.1",
    "neoforge-26.1.2",
)


class JenkinsContractTest(unittest.TestCase):
    def test_plugin_resolution_and_preinstalled_toolchains(self):
        settings = (ROOT / "settings.gradle").read_text(encoding="utf-8")
        plugins = settings.split("plugins {", 1)[0]
        self.assertLess(plugins.index("mavenCentral()"), plugins.index("maven {"))
        self.assertNotIn("minecraftforge.net", plugins)
        self.assertIn("https://maven.neoforged.net/releases/", plugins)
        self.assertIn("includeGroupAndSubgroups 'net.minecraftforge'", plugins)
        properties = (ROOT / "gradle.properties").read_text(encoding="utf-8")
        self.assertIn("org.gradle.java.installations.fromEnv=JAVA_HOME_17,JAVA_HOME_21,JAVA_HOME_25", properties)

    def test_only_central_jenkins_runs_ci(self):
        self.assertFalse((ROOT / "Jenkinsfile").exists())
        self.assertFalse(list((ROOT / ".github/workflows").glob("*.y*ml")))
        docs = (ROOT / "JENKINS_MIGRATION.md").read_text(encoding="utf-8")
        self.assertIn("jenkins/migration/economy/Economy.CI.Jenkinsfile", docs)
        self.assertIn("jenkins/economy/native-full", docs)

    def test_all_openui_consumers_use_release_coordinates(self):
        properties = (ROOT / "gradle.properties").read_text(encoding="utf-8")
        self.assertRegex(properties, r"(?m)^openui_version\s*=\s*0\.0\.20$")
        build = (ROOT / "build.gradle").read_text(encoding="utf-8")
        self.assertIn("https://nstut.cloud/maven/", build)
        self.assertIn("gradleProperty('nstutMaven')", build)
        self.assertIn("includeModuleByRegex", build)
        self.assertIn("openui-mc-.*", build)
        for target in TARGETS:
            with self.subTest(target=target):
                source = (ROOT / target / "build.gradle").read_text(encoding="utf-8")
                self.assertIn("com.nstut:openui-mc-" + target + ":$", source)
                self.assertIn("openui_version", source)
        settings = (ROOT / "settings.gradle").read_text(encoding="utf-8")
        self.assertNotIn("openui", settings.lower())
