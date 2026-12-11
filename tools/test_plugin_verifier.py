from pathlib import Path
import subprocess
import tempfile
import textwrap
import unittest


ROOT = Path(__file__).resolve().parent.parent


class PluginVerifierHomeTest(unittest.TestCase):
    def test_overridden_build_directory_does_not_move_verifier_home(self):
        with tempfile.TemporaryDirectory() as directory:
            shared_build = Path(directory) / "shared build"
            probe = Path(directory) / "verifier-home.gradle"
            probe.write_text(textwrap.dedent("""
                gradle.projectsEvaluated {
                    rootProject.tasks.named("help") {
                        doLast {
                            def verifier = rootProject.tasks.named("verifyPlugin").get()
                            def actual = verifier.systemProperties["plugin.verifier.home.dir"]
                            def expected = new File(rootProject.projectDir,
                                "build/pluginVerifier/home").absolutePath
                            if (actual != expected) {
                                throw new GradleException(
                                    "Plugin Verifier home ${actual} is not checkout-local ${expected}")
                            }
                        }
                    }
                }
            """))
            result = subprocess.run(
                ["./gradlew", "--no-daemon", "--console=plain",
                 f"-PbuildDir={shared_build}", "-I", str(probe), "help"],
                cwd=ROOT, text=True, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, timeout=120,
            )
            self.assertEqual(result.returncode, 0, result.stdout)


if __name__ == "__main__":
    unittest.main()
