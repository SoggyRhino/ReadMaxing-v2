import io
import os
import unittest
from contextlib import redirect_stdout
from unittest import mock

import deploy_worker
import ssh_vm


class DeployWorkerTest(unittest.TestCase):
    def test_validate_service_name_accepts_valid_and_rejects_unsafe(self) -> None:
        self.assertEqual("readmaxing-worker", deploy_worker._validate_service_name("readmaxing-worker"))
        self.assertEqual("worker_1.prod", deploy_worker._validate_service_name("worker_1.prod"))

        for bad in ("", " ", "../evil", "a/b", "name;rm -rf /", "-leading-dash", "a" * 65):
            with self.assertRaises(ValueError, msg=f"Should reject {bad!r}"):
                deploy_worker._validate_service_name(bad)

    def test_systemd_unit_uses_current_symlink_and_hardening_directives(self) -> None:
        unit = deploy_worker._build_systemd_unit(
            remote_dir="/opt/readmaxing-worker",
            service_name="readmaxing-worker",
            poll_interval=5.0,
            visibility_timeout=300,
        )
        for directive in (
            "User=readmaxing",
            "Group=readmaxing",
            "WorkingDirectory=/opt/readmaxing-worker/current",
            "ExecStart=/opt/readmaxing-worker/current/.venv/bin/python /opt/readmaxing-worker/current/main.py",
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

    def test_atomic_release_script_tests_before_symlink_swap_and_has_no_dnf_yum(self) -> None:
        script = deploy_worker._build_remote_release_script(
            remote_dir="/opt/readmaxing-worker",
            release_dir="/opt/readmaxing-worker/releases/20261219-133500",
            service_name="readmaxing-worker",
            packages=["ptts"],
            poll_interval=5.0,
            visibility_timeout=300,
            skip_tests=False,
            no_start=False,
        )
        self.assertNotIn("dnf", script)
        self.assertNotIn("yum", script)
        self.assertLess(script.index("unittest discover"), script.index("ln -sfn"))
        self.assertLess(script.index("ln -sfn"), script.index("systemctl restart"))
        self.assertIn("tail -n +4", script)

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

    def test_ssh_vm_builds_command_with_key_and_extra_args(self) -> None:
        env = {
            "ORACLE_SSH_HOST": "203.0.113.99",
            "ORACLE_SSH_USER": "ubuntu",
            "ORACLE_SSH_KEY": "/tmp/id_ed25519",
        }
        with mock.patch.dict(os.environ, env, clear=False):
            cmd = ssh_vm.build_ssh_command(["uptime"])
        self.assertEqual(
            [
                "ssh",
                "-o",
                "BatchMode=no",
                "-o",
                "StrictHostKeyChecking=accept-new",
                "-i",
                "/tmp/id_ed25519",
                "ubuntu@203.0.113.99",
                "uptime",
            ],
            cmd,
        )


if __name__ == "__main__":
    unittest.main()
