"""폐기 가능한 폴더에서 인증서 재생성과 키·비밀번호 보존을 확인합니다."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from environment import ROOT, java_environment


class CertificateTest(unittest.TestCase):
    def test_repair_preserves_key_and_secrets_and_updates_trust(self):
        env = java_environment()
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "dev").mkdir()
            for name in ("prepare.sh", "prepare.py"):
                shutil.copy2(ROOT / "dev" / name, root / "dev" / name)

            def prepare():
                subprocess.run(["bash", "dev/prepare.sh"], cwd=root, env=env,
                               check=True, capture_output=True, timeout=30)

            prepare()
            certs = root / "dev/runtime/certs"
            key_before = (certs / "localhost.key").read_bytes()
            access_before = (root / "dev/runtime/access.json").read_bytes()
            # 읽을 수 없거나 만료된 인증서는 같은 checkend 실패 경로로 들어갑니다.
            (certs / "localhost.crt").write_text("invalid certificate")
            prepare()
            self.assertEqual(key_before, (certs / "localhost.key").read_bytes())
            self.assertEqual(access_before, (root / "dev/runtime/access.json").read_bytes())
            cert_der = subprocess.check_output(["openssl", "x509", "-in", str(certs / "localhost.crt"), "-outform", "DER"])
            trust_der = subprocess.check_output([env["JAVA_HOME"] + "/bin/keytool", "-exportcert",
                "-alias", "demo-localhost", "-keystore", str(certs / "trust.p12"), "-storepass", "local-demo-only"])
            self.assertEqual(hashlib.sha256(cert_der).digest(), hashlib.sha256(trust_der).digest())
            fingerprint_before = (root / "dev/runtime/compose.env").read_text()
            prepare()
            self.assertEqual(fingerprint_before, (root / "dev/runtime/compose.env").read_text())


if __name__ == "__main__":
    unittest.main()
