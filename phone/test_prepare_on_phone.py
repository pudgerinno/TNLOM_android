import hashlib
import io
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch

import prepare_on_phone


class FakeUrlResponse(io.BytesIO):
    def __init__(self, payload):
        super().__init__(payload)
        self.headers = {"Content-Length": str(len(payload))}

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        self.close()


class FakeAssetResponse(io.BytesIO):
    status = 200
    reason = "OK"

    def __init__(self, payload):
        super().__init__(payload)
        self.headers = {"Content-Length": str(len(payload))}

    def getheader(self, name):
        return self.headers.get(name)

    def close(self):
        super().close()


class FakeHttpsConnection:
    def __init__(self, payload, barrier=None, fail_request=False):
        self.payload = payload
        self.barrier = barrier
        self.fail_request = fail_request
        self.requests = []
        self.closed = False

    def request(self, method, path, headers=None):
        self.requests.append((method, path, headers))
        if self.barrier is not None:
            self.barrier.wait(timeout=5)
        if self.fail_request:
            self.fail_request = False
            raise ConnectionResetError("simulated dropped connection")

    def getresponse(self):
        return FakeAssetResponse(self.payload)

    def close(self):
        self.closed = True


class FetchConcurrencyTests(unittest.TestCase):
    def test_generic_fetch_parallel_downloads_to_same_target_use_isolated_temp_files(self):
        payload = b"same asset requested by several activities" * 2048
        digest = hashlib.sha1(payload).hexdigest()
        barrier = threading.Barrier(4)

        def fake_urlopen(url, timeout=120):
            barrier.wait(timeout=5)
            return FakeUrlResponse(payload)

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

    def test_generic_fetch_retries_transient_connection_error(self):
        payload = b"retry worked"
        digest = hashlib.sha1(payload).hexdigest()
        calls = 0

        def flaky_urlopen(url, timeout=120):
            nonlocal calls
            calls += 1
            if calls == 1:
                raise prepare_on_phone.urllib.error.URLError("temporary disconnect")
            return FakeUrlResponse(payload)

        with tempfile.TemporaryDirectory() as temp_dir:
            target = Path(temp_dir) / "asset.bin"
            with patch.object(prepare_on_phone.urllib.request, "urlopen", side_effect=flaky_urlopen), \
                 patch.object(prepare_on_phone.time, "sleep", return_value=None):
                prepare_on_phone.fetch(
                    "https://example.invalid/asset", target, digest, len(payload)
                )

            self.assertEqual(calls, 2)
            self.assertEqual(target.read_bytes(), payload)

    def test_asset_downloader_reuses_https_connection_on_same_worker(self):
        payload = b"persistent HTTPS connection" * 1024
        digest = hashlib.sha1(payload).hexdigest()
        connection = FakeHttpsConnection(payload)

        with tempfile.TemporaryDirectory() as temp_dir:
            with patch.object(
                prepare_on_phone.http.client, "HTTPSConnection", return_value=connection
            ) as factory:
                downloader = prepare_on_phone.AssetDownloader()
                downloader.fetch(digest, len(payload), Path(temp_dir) / "one")
                downloader.fetch(digest, len(payload), Path(temp_dir) / "two")

            factory.assert_called_once()
            self.assertEqual(len(connection.requests), 2)
            self.assertFalse(connection.closed)

    def test_asset_downloader_parallel_same_target_is_race_safe(self):
        payload = b"same asset with independent HTTPS streams" * 2048
        digest = hashlib.sha1(payload).hexdigest()
        barrier = threading.Barrier(4)
        connections = []
        lock = threading.Lock()

        def make_connection(*args, **kwargs):
            connection = FakeHttpsConnection(payload, barrier=barrier)
            with lock:
                connections.append(connection)
            return connection

        with tempfile.TemporaryDirectory() as temp_dir:
            target = Path(temp_dir) / "asset.bin"
            with patch.object(
                prepare_on_phone.http.client, "HTTPSConnection", side_effect=make_connection
            ):
                downloader = prepare_on_phone.AssetDownloader()
                with ThreadPoolExecutor(max_workers=4) as pool:
                    futures = [
                        pool.submit(downloader.fetch, digest, len(payload), target)
                        for _ in range(4)
                    ]
                    for future in futures:
                        future.result(timeout=10)

            self.assertEqual(len(connections), 4)
            self.assertEqual(target.read_bytes(), payload)
            self.assertEqual(list(Path(temp_dir).glob(".*.part")), [])

    def test_asset_downloader_reports_live_download_bytes(self):
        payload = b"visible byte progress" * 2048
        digest = hashlib.sha1(payload).hexdigest()
        received = []
        connection = FakeHttpsConnection(payload)

        with tempfile.TemporaryDirectory() as temp_dir:
            with patch.object(
                prepare_on_phone.http.client, "HTTPSConnection", return_value=connection
            ):
                downloader = prepare_on_phone.AssetDownloader(on_bytes=received.append)
                downloader.fetch(digest, len(payload), Path(temp_dir) / "asset.bin")

        self.assertEqual(sum(received), len(payload))
        self.assertTrue(all(amount > 0 for amount in received))

    def test_asset_downloader_retries_connection_reset(self):
        payload = b"retry persistent HTTPS"
        digest = hashlib.sha1(payload).hexdigest()
        failed = FakeHttpsConnection(payload, fail_request=True)
        recovered = FakeHttpsConnection(payload)

        with tempfile.TemporaryDirectory() as temp_dir:
            with patch.object(
                prepare_on_phone.http.client,
                "HTTPSConnection",
                side_effect=[failed, recovered],
            ) as factory, patch.object(prepare_on_phone.time, "sleep", return_value=None):
                downloader = prepare_on_phone.AssetDownloader()
                target = Path(temp_dir) / "asset.bin"
                downloader.fetch(digest, len(payload), target)

            self.assertEqual(factory.call_count, 2)
            self.assertTrue(failed.closed)
            self.assertEqual(target.read_bytes(), payload)


if __name__ == "__main__":
    unittest.main()
