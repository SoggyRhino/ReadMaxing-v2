import io
import os
import unittest
from contextlib import redirect_stdout
from unittest import mock

import deploy_worker


class DeployWorkerTest(unittest.TestCase):
    def test_validate_service_name_accepts_valid_and_rejects_unsafe(self) -> None:
        self.assertEqual("readmaxing-worker", deploy_worker._validate_service_name("readmaxing-worker"))
        self.assertEqual("worker_1.prod", deploy_worker._validate_service_name("worker_1.prod"))

        for bad in ("", " ", "../evil", "a/b", "name;rm -rf /", "-leading-dash", "a" * 65):
            with self.assertRaises(ValueError, msg=f"Should reject {bad!r}"):
                deploy_worker._validate_service_name(bad)

    def test_systemd_unit_hardening_directives(self) -> None:
        unit = deploy_worker._build_systemd_unit(
            remote_dir="/opt/readmaxing-worker",
            service_name="readmaxing-worker",
            poll_interval=5.0,
            visibility_timeout=300,
        )
        for directive in (
            "User=readmaxing",
            "Group=readmaxing",
            "NoNewPrivileges=true",
            "ProtectSystem=strict",
            "ProtectHome=true",
            "PrivateTmp=true",
            "TimeoutStopSec=600",
            "StartLimitBurst=5",
            "ReadWritePaths=/opt/readmaxing-worker/models /var/lib/readmaxing",
        ):
            self.assertIn(directive, unit)
        self.assertNotIn("/bin/bash -c", unit)

    def test_atomic_env_write_creates_0600_temp_before_tee(self) -> None:
        cmd = deploy_worker._build_atomic_env_write_cmd(
            env_path="/etc/readmaxing-worker.env",
            remote_dir="/opt/readmaxing-worker",
            preserve_existing_token=False,
        )
        self.assertIn("umask 077", cmd)
        self.assertIn("sudo install -m 600 -o root -g root /dev/null /etc/readmaxing-worker.env.tmp", cmd)
        self.assertIn("sudo mv -f /etc/readmaxing-worker.env.tmp /etc/readmaxing-worker.env", cmd)
        self.assertLess(cmd.index("install -m 600"), cmd.index("sudo tee"))

    def test_dry_run_does_not_silently_reuse_local_worker_token(self) -> None:
        buf = io.StringIO()
        with mock.patch.dict(os.environ, {"WORKER_TOKEN": "rm_live_from_vm_1"}, clear=False):
            with redirect_stdout(buf):
                rc = deploy_worker.main(
                    [
                        "--host",
                        "203.0.113.20",
                        "--worker-url",
                        "https://edge.example.com",
                        "--dry-run",
                    ],
                )
        self.assertEqual(0, rc)
        output = buf.getvalue()
        self.assertIn("reuse existing remote /etc/readmaxing-worker.env token", output)
        self.assertNotIn("rm_live_from_vm_1", output)

    def test_invalid_service_name_returns_exit_code_2(self) -> None:
        rc = deploy_worker.main(["--service-name", "../escape", "--dry-run"])
        self.assertEqual(2, rc)


if __name__ == "__main__":
    unittest.main()
