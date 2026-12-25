import io
import os
import tarfile
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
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

    def test_validate_remote_dir_accepts_valid_and_rejects_unsafe(self) -> None:
        self.assertEqual("/opt/readmaxing-worker", deploy_worker._validate_remote_dir("/opt/readmaxing-worker/"))
        for bad in ("", "relative/path", "/opt/../etc", "/opt/foo;bar", "/opt/a b"):
            with self.assertRaises(ValueError, msg=f"Should reject {bad!r}"):
                deploy_worker._validate_remote_dir(bad)

    def test_build_worker_tarball_bundles_edge_client(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            worker_dir = root / "worker"
            edge_dir = root / "edge-client"
            worker_dir.mkdir()
            (edge_dir / "src" / "edge_client").mkdir(parents=True)
            (worker_dir / "main.py").write_text("print('worker')\n", encoding="utf-8")
            (edge_dir / "pyproject.toml").write_text("[project]\nname='readmaxing-edge-client'\n", encoding="utf-8")
            (edge_dir / "src" / "edge_client" / "__init__.py").write_text("", encoding="utf-8")

            raw = deploy_worker._build_worker_tarball(worker_dir, edge_dir)
            with tarfile.open(fileobj=io.BytesIO(raw), mode="r:gz") as tar:
                names = set(tar.getnames())

            self.assertIn("main.py", names)
            self.assertIn("vendor/edge-client/pyproject.toml", names)
            self.assertIn("vendor/edge-client/src/edge_client/__init__.py", names)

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
            staged_env_path="/etc/readmaxing-worker.env.staged",
        )
        self.assertNotIn("dnf", script)
        self.assertNotIn("yum", script)
        self.assertNotIn("astral.sh/uv/install.sh", script)
        self.assertIn("sha256sum -c -", script)
        self.assertIn(deploy_worker.UV_VERSION, script)
        self.assertIn("/vendor/edge-client", script)
        self.assertIn("chown -R root:readmaxing", script)
        self.assertIn("chown -R readmaxing:readmaxing /opt/readmaxing-worker/models /var/lib/readmaxing", script)
        self.assertIn("rolling back to previous release", script)
        self.assertIn("PREV_ENV_BACKUP", script)
        self.assertIn("PREV_UNIT_BACKUP", script)
        self.assertIn("find /opt/readmaxing-worker/releases -mindepth 1 -maxdepth 1 -type d -printf", script)
        self.assertLess(script.index("unittest discover"), script.index("mv -f /etc/readmaxing-worker.env.staged"))
        self.assertLess(script.index("unittest discover"), script.index("ln -sfn"))
        self.assertLess(script.index("ln -sfn"), script.index("systemctl restart"))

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

    def test_ssh_base_cmd_supports_batch_mode_and_known_hosts(self) -> None:
        cmd = deploy_worker._ssh_base_cmd(
            "ubuntu",
            "203.0.113.10",
            "/tmp/key",
            batch_mode=True,
            known_hosts="/tmp/known_hosts",
        )
        self.assertEqual(
            [
                "ssh",
                "-o",
                "BatchMode=yes",
                "-o",
                "StrictHostKeyChecking=yes",
                "-o",
                "UserKnownHostsFile=/tmp/known_hosts",
                "-i",
                "/tmp/key",
                "ubuntu@203.0.113.10",
            ],
            cmd,
        )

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

    def test_invalid_remote_dir_returns_exit_code_2(self) -> None:
        rc = deploy_worker.main(["--remote-dir", "/opt/../evil", "--dry-run"])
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
