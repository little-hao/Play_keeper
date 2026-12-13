import importlib.machinery
import importlib.util
import io
import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest import mock
import argparse

loader = importlib.machinery.SourceFileLoader("pk_dev", str(Path(__file__).resolve().parents[1] / "dev"))
spec = importlib.util.spec_from_loader(loader.name, loader)
dev = importlib.util.module_from_spec(spec)
loader.exec_module(dev)


class DevCliTest(unittest.TestCase):
    def archive(self, name, text):
        data = io.BytesIO()
        with tarfile.open(fileobj=data, mode="w") as bundle:
            entry = tarfile.TarInfo(name); entry.size = len(text)
            bundle.addfile(entry, io.BytesIO(text))
        return data.getvalue()

    def test_scrub_credentials_preserves_probe(self):
        value = dev.scrub("retry|missing_entry Bearer private password=hidden https://sgplay.cc/x?token=bad user@example.com")
        self.assertIn("retry|missing_entry", value)
        for secret in ("private", "hidden", "token=bad", "user@example.com"):
            self.assertNotIn(secret, value)

    def test_unpack_rejects_path_traversal(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(dev.DevError):
                dev.unpack(self.archive("../outside", b"unsafe"), Path(directory))

    def test_unpack_rejects_unapproved_files(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(dev.DevError):
                dev.unpack(self.archive("cookies.json", b"unsafe"), Path(directory))

    def test_truncated_archive_is_unknown_not_success(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(dev.DevError):
                dev.unpack(b"partial", Path(directory))

    def test_unpack_sanitizes_text(self):
        with tempfile.TemporaryDirectory() as directory:
            dev.unpack(self.archive("events.jsonl", b'{"detail":"token=private"}\n'), Path(directory))
            self.assertNotIn("private", (Path(directory) / "events.jsonl").read_text())

    def test_unknown_or_unverified_counts_are_not_success(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            (path / "state.json").write_text(json.dumps({"completableScanVerified": True}))
            self.assertFalse(dev.validate_fixture({"scenario": "green-dot", "status": "ok"}, path))

    def test_expected_timeout_is_matrix_success(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            (path / "state.json").write_text(json.dumps({"completableScanVerified": False}))
            self.assertTrue(dev.validate_fixture({"scenario": "missing-entry", "status": "error"}, path))

    def test_cli_only_exposes_single_reward_stage(self):
        args = dev.parser().parse_args(["run"])
        self.assertEqual(args.mode, "fixture")
        self.assertEqual(args.stage, "completed-tasks")
        self.assertFalse(args.allow_live_write)

    def test_attach_never_installs_or_restarts_an_absent_instance(self):
        args = dev.parser().parse_args(["attach", "--device", "serial"])
        with mock.patch.object(dev, "select_device", return_value="serial"), \
                mock.patch.object(dev.shutil, "which", return_value="/bin/scrcpy"), \
                mock.patch.object(dev, "app_pid", return_value=None), \
                mock.patch.object(dev, "adb") as adb, mock.patch.object(dev, "boot") as boot:
            with self.assertRaisesRegex(dev.DevError, "没有正在运行"):
                dev.phone_session(args)
            boot.assert_not_called()
            adb.assert_not_called()

    def test_session_collects_debug_failure_only_from_whitelisted_path(self):
        with tempfile.TemporaryDirectory() as directory, \
                mock.patch.object(dev, "OUTPUT", Path(directory)), \
                mock.patch.object(dev, "adb", return_value=b"\xff\xd8test\xff\xd9") as adb:
            target = Path(directory) / "run"
            target.mkdir()
            dev.save_phone_failure("serial", target, "PlayKeeperDev: evidence_ready failure-0-123.jpg")
            self.assertEqual((target / "failure-0-123.jpg").read_bytes(), b"\xff\xd8test\xff\xd9")
            self.assertEqual(adb.call_args.args[-1], "files/automation_failures/failure-0-123.jpg")

    def test_live_write_requires_explicit_flag_before_launch(self):
        args=argparse.Namespace(device=None,mode="live",allow_live_write=False)
        with mock.patch.object(dev,"select_device",return_value="emulator-test"), mock.patch.object(dev,"adb") as adb:
            with self.assertRaises(dev.DevError):dev.run_stage(args)
            adb.assert_not_called()

    def test_early_app_exit_still_creates_codex_report_without_fake_counts(self):
        args=argparse.Namespace(device=None,mode="fixture",scenario="green-dot",account="fixture-account",timeout=10,allow_live_write=False)
        with tempfile.TemporaryDirectory() as directory, mock.patch.object(dev,"OUTPUT",Path(directory)), \
                mock.patch.object(dev,"select_device",return_value="emulator-test"), \
                mock.patch.object(dev,"adb",return_value=""), mock.patch.object(dev,"read_json",return_value=None), \
                mock.patch.object(dev,"collect_run",side_effect=dev.DevError("not initialized")):
            with self.assertRaises(dev.DevError):dev.run_stage(args)
            latest=json.loads((Path(directory)/"latest.json").read_text())
            result=json.loads((Path(latest["directory"])/"result.json").read_text())
            self.assertEqual(result["status"],"app_not_initialized")
            self.assertNotIn("completed",result)
            self.assertTrue((Path(latest["directory"])/"codex-input.md").exists())


if __name__ == "__main__":
    unittest.main()
