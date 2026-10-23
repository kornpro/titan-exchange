"""임시 Git 저장소의 실제 두 커밋을 비교합니다. 프로젝트 이력을 변경하지 않습니다."""
import subprocess
import tempfile
import unittest
from pathlib import Path

from migration_review import DIRECTORY, compare, snapshot


class MigrationReviewTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.repo = Path(self.temp.name)
        self.git("init", "-q")
        self.git("config", "user.name", "Migration test")
        self.git("config", "user.email", "test@example.invalid")
        self.write("V1__base.sql", "SELECT 1;\n")
        self.write("V3__later.sql", "SELECT 3;\n")
        self.base = self.commit()

    def git(self, *args):
        return subprocess.run(["git", "-C", str(self.repo), *args], check=True,
                              capture_output=True, text=True).stdout.strip()

    def write(self, name, content):
        path = self.repo / DIRECTORY / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)

    def commit(self):
        self.git("add", ".")
        self.git("-c", "commit.gpgsign=false", "commit", "-qm", "fixture")
        return self.git("rev-parse", "HEAD")

    def result(self):
        target = self.commit()
        return compare(snapshot(self.repo, self.base), snapshot(self.repo, target))

    def test_same_files_is_not_compatibility_approval(self):
        result = compare(snapshot(self.repo, self.base), snapshot(self.repo, "HEAD"))
        self.assertEqual("SAME_FILES", result["status"])
        self.assertEqual("NOT_ASSESSED", result["compatibility"])

    def test_appended_sql_requires_review_even_if_destructive(self):
        self.write("V10__drop.sql", "DROP TABLE exchange.orders;")
        result = self.result()
        self.assertEqual("APPENDED_REVIEW_REQUIRED", result["status"])
        self.assertEqual(2, result["exit_code"])

    def test_changed_old_bytes_are_blocked(self):
        self.write("V1__base.sql", "SELECT 1; -- changed\n")
        result = self.result()
        self.assertEqual("BLOCKED", result["status"])
        self.assertEqual(["V1__base.sql"], result["modified"])

    def test_removal_is_blocked(self):
        (self.repo / DIRECTORY / "V1__base.sql").unlink()
        self.assertEqual("BLOCKED", self.result()["status"])

    def test_inserted_older_version_is_blocked(self):
        self.write("V2__inserted.sql", "SELECT 2;")
        self.assertEqual(["V2__inserted.sql"], self.result()["non_append"])

    def test_duplicate_version_is_blocked(self):
        self.write("V3__duplicate.sql", "SELECT 3;")
        self.assertEqual("BLOCKED", self.result()["status"])

    def test_unsupported_repeatable_is_blocked(self):
        self.write("R__views.sql", "SELECT 1;")
        self.assertEqual(["R__views.sql"], self.result()["invalid_target"])

    def test_empty_migration_set_is_blocked(self):
        for path in (self.repo / DIRECTORY).glob("*.sql"):
            path.unlink()
        self.assertEqual("BLOCKED", self.result()["status"])

    def test_invalid_revision_is_an_error(self):
        with self.assertRaises(subprocess.CalledProcessError):
            snapshot(self.repo, "--not-a-ref")


if __name__ == "__main__":
    unittest.main()
