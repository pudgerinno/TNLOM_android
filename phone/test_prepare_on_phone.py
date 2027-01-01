import hashlib
import io
import json
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch

import prepare_on_phone


class FakeResponse(io.BytesIO):
    def __init__(self, payload):
        super().__init__(payload)
        self.headers = {"Content-Length": str(len(payload))}

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        self.close()


class PinnedManifestTests(unittest.TestCase):
    def test_url_uses_the_immutable_lock_sha1(self):
        self.assertEqual(
            prepare_on_phone.pinned_version_manifest_url(
                "26.4.1", "2e78ccd27d8b41f8450ba452a9d47689ee544578"
            ),
            "https://piston-meta.mojang.com/v1/packages/"
            "2e78ccd27d8b41f8450ba452a9d47689ee544578/26.4.1.json",
        )

    def test_invalid_lock_hash_is_rejected(self):
        with self.assertRaises(RuntimeError):
            prepare_on_phone.pinned_version_manifest_url("26.4.1", "not-a-sha1")


class MarkerFormatTests(unittest.TestCase):
    def test_new_markers_end_with_a_real_newline(self):
        value = "c" * 40
        serialized = prepare_on_phone.marker_contents(value)
        self.assertEqual(serialized, value + "\n")
        self.assertFalse(serialized.endswith("\\n"))

    def test_legacy_literal_backslash_n_marker_is_accepted(self):
        value = "c" * 40
        self.assertEqual(
            prepare_on_phone.normalize_marker_text(value + "\\n"),
            value,
        )

    def test_normal_marker_with_newline_is_accepted(self):
        value = "26.4.1"
        self.assertEqual(prepare_on_phone.normalize_marker_text(value + "\n"), value)


class ExistingInstallTests(unittest.TestCase):
    def make_install(self, shared, commit="c" * 40, schema=7, version="26.4.1",
                     legacy_markers=True):
        folder = shared / version
        folder.mkdir(parents=True)
        (folder / "horizon-resources.json").write_text(
            json.dumps({"schema": schema, "minecraft": version}), encoding="utf-8"
        )
        marker_dir = shared / ".tnlom-commits"
        marker_dir.mkdir()
        suffix = "\\n" if legacy_markers else "\n"
        (marker_dir / f"{version}.txt").write_text(commit + suffix, encoding="utf-8")
        (shared / "current-version.txt").write_text(version + suffix, encoding="utf-8")
        return folder

    def test_existing_matching_install_is_found_and_legacy_markers_repaired(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            shared = Path(temp_dir) / "Horizon"
            shared.mkdir()
            commit = "c" * 40
            folder = self.make_install(shared, commit=commit)
            found = prepare_on_phone.find_prepared_install(shared, commit, 7)
            self.assertEqual(found, "26.4.1")
            marker = (shared / ".tnlom-commits" / "26.4.1.txt").read_text(encoding="utf-8")
            current = (shared / "current-version.txt").read_text(encoding="utf-8")
            self.assertEqual(marker, commit + "\n")
            self.assertEqual(current, "26.4.1\n")
            self.assertTrue((folder / "horizon-resources.json").is_file())

    def test_existing_install_with_wrong_commit_is_not_reused(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            shared = Path(temp_dir) / "Horizon"
            shared.mkdir()
            self.make_install(shared, commit="c" * 40)
            self.assertIsNone(prepare_on_phone.find_prepared_install(shared, "d" * 40, 7))

    def test_existing_install_with_wrong_schema_is_not_reused(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            shared = Path(temp_dir) / "Horizon"
            shared.mkdir()
            self.make_install(shared, schema=6)
            self.assertIsNone(prepare_on_phone.find_prepared_install(shared, "c" * 40, 7))

    def test_existing_install_with_wrong_minecraft_version_is_not_reused(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            shared = Path(temp_dir) / "Horizon"
            shared.mkdir()
            self.make_install(shared, version="26.3")
            self.assertIsNone(
                prepare_on_phone.find_prepared_install(shared, "c" * 40, 7, "26.4.1")
            )


class ResourceSchemaTests(unittest.TestCase):
    def test_pinned_schema_is_accepted(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            metadata = Path(temp_dir) / "horizon-resources.json"
            metadata.write_text('{"schema":7}', encoding="utf-8")
            self.assertEqual(
                prepare_on_phone.validate_resource_schema(
                    "26.4.1", metadata, 7, "c" * 40
                ),
                7,
            )

    def test_schema_mismatch_reports_expected_schema_and_commit(self):
        commit = "c" * 40
        with tempfile.TemporaryDirectory() as temp_dir:
            metadata = Path(temp_dir) / "horizon-resources.json"
            metadata.write_text('{"schema":6}', encoding="utf-8")
            with self.assertRaisesRegex(
                RuntimeError, f"ожидалась schema=7 для Horizon {commit}"
            ):
                prepare_on_phone.validate_resource_schema(
                    "26.4.1", metadata, 7, commit
                )

    def test_boolean_is_not_accepted_as_an_integer_schema(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            metadata = Path(temp_dir) / "horizon-resources.json"
            metadata.write_text('{"schema":true}', encoding="utf-8")
            with self.assertRaises(RuntimeError):
                prepare_on_phone.validate_resource_schema(
                    "26.4.1", metadata, 1, "c" * 40
                )


class FetchConcurrencyTests(unittest.TestCase):
    def test_parallel_downloads_to_same_target_use_isolated_temp_files(self):
        payload = b"same asset requested by several activities" * 2048
        digest = hashlib.sha1(payload).hexdigest()
        barrier = threading.Barrier(4)

        def fake_urlopen(url, timeout=120):
            barrier.wait(timeout=5)
            return FakeResponse(payload)

        with tempfile.TemporaryDirectory() as temp_dir:
            target = Path(temp_dir) / "asset.bin"
            with patch.object(prepare_on_phone.urllib.request, "urlopen", side_effect=fake_urlopen):
                with ThreadPoolExecutor(max_workers=4) as pool:
                    futures = [
                        pool.submit(
                            prepare_on_phone.fetch,
                            "https://example.invalid/asset",
                            target,
                            digest,
                            len(payload),
                        )
                        for _ in range(4)
                    ]
                    for future in futures:
                        future.result(timeout=10)

            self.assertEqual(target.read_bytes(), payload)
            self.assertEqual(hashlib.sha1(target.read_bytes()).hexdigest(), digest)
            self.assertEqual(list(Path(temp_dir).glob(".*.part")), [])

    def test_transient_connection_error_is_retried(self):
        payload = b"retry worked"
        digest = hashlib.sha1(payload).hexdigest()
        calls = 0

        def flaky_urlopen(url, timeout=120):
            nonlocal calls
            calls += 1
            if calls == 1:
                raise prepare_on_phone.urllib.error.URLError("temporary disconnect")
            return FakeResponse(payload)

        with tempfile.TemporaryDirectory() as temp_dir:
            target = Path(temp_dir) / "asset.bin"
            with patch.object(prepare_on_phone.urllib.request, "urlopen", side_effect=flaky_urlopen), \
                 patch.object(prepare_on_phone.time, "sleep", return_value=None):
                prepare_on_phone.fetch(
                    "https://example.invalid/asset", target, digest, len(payload)
                )

            self.assertEqual(calls, 2)
            self.assertEqual(target.read_bytes(), payload)


if __name__ == "__main__":
    unittest.main()
