import importlib.util
from pathlib import Path
import urllib.request


def _load_module():
    path = Path(__file__).resolve().parent.parent / "scripts" / "prepare_runtime_bundle.py"
    spec = importlib.util.spec_from_file_location("prepare_runtime_bundle", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_safe_redirect_strips_authorization_on_cross_host_redirect():
    mod = _load_module()
    handler = mod._SafeRedirectHandler()
    orig = urllib.request.Request(
        "https://api.github.com/repos/foo/bar/releases/latest",
        headers={"Authorization": "Bearer secret-token", "User-Agent": "test"},
    )
    redirected = handler.redirect_request(
        orig,
        None,
        302,
        "Found",
        {},
        "https://objects.githubusercontent.com/assets/file.zip",
    )
    assert redirected is not None
    all_keys = {k.lower() for k in list(redirected.headers) + list(redirected.unredirected_hdrs)}
    assert "authorization" not in all_keys
    assert any(k.lower() == "user-agent" for k in redirected.headers)


def test_download_bytes_attaches_token_only_to_api_github_com(monkeypatch):
    mod = _load_module()
    monkeypatch.setenv("GITHUB_TOKEN", "ghs_test_secret_token")
    seen_headers = []

    class FakeResp:
        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def read(self):
            return b"ok"

    class FakeOpener:
        def open(self, req, timeout=120.0):
            hdrs = {k.lower(): v for k, v in req.header_items()}
            seen_headers.append((req.full_url, hdrs))
            return FakeResp()

    monkeypatch.setattr(urllib.request, "build_opener", lambda *args: FakeOpener())

    mod._download_bytes("https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe")
    mod._download_bytes("https://api.github.com/repos/BtbN/FFmpeg-Builds/releases/latest")

    assert "authorization" not in seen_headers[0][1]
    assert seen_headers[1][1].get("authorization") == "Bearer ghs_test_secret_token"
