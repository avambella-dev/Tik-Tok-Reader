"""Local TikTok avatar candidate extractor. No network or background tasks. Runtime is demand-driven."""
from html import unescape
from html.parser import HTMLParser
import json
import re
from urllib.parse import urlparse

_AVATAR_KEYS = {"avatar", "avatarurl", "avatar_url", "avatarlarger", "avatarmedium",
                "avatarthumb", "avatar_larger", "avatar_medium", "avatar_thumb",
                "profilepicture", "profile_picture", "profileimage", "profile_image"}
_CONTAINER_KEYS = {"url", "uri", "urllist", "url_list"}
_ALLOWED_DOMAINS = ("tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com",
                    "tiktokcdn-in.com", "byteoversea.com", "ibytedtos.com",
                    "byteimg.com", "muscdn.com")
_MAX_PAYLOAD_CHARS = 3_000_000


class _MetaImageParser(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.urls = []

    def handle_starttag(self, tag, attrs):
        if tag.lower() != "meta":
            return
        values = {str(k).lower(): (v or "") for k, v in attrs}
        key = (values.get("property") or values.get("name") or "").lower()
        if key in {"og:image", "twitter:image", "twitter:image:src"}:
            self.urls.append(values.get("content", ""))


def _walk_avatar_value(value, output):
    if isinstance(value, str):
        output.append(value)
    elif isinstance(value, dict):
        for key, child in value.items():
            normalized = str(key).replace("-", "_").lower()
            if normalized in _CONTAINER_KEYS:
                if isinstance(child, list):
                    output.extend(item for item in child if isinstance(item, str))
                elif isinstance(child, str):
                    output.append(child)
                elif isinstance(child, dict):
                    _walk_avatar_value(child, output)
            else:
                _walk_avatar_value(child, output)
    elif isinstance(value, list):
        for child in value:
            _walk_avatar_value(child, output)


def _walk_json(value, output):
    if isinstance(value, dict):
        for key, child in value.items():
            normalized = str(key).replace("-", "_").lower()
            compact = normalized.replace("_", "")
            if normalized in _AVATAR_KEYS or compact in _AVATAR_KEYS:
                _walk_avatar_value(child, output)
            else:
                _walk_json(child, output)
    elif isinstance(value, list):
        for child in value:
            _walk_json(child, output)


def _decode_transport(value):
    value = unescape(str(value)).strip().replace(r"\/", "/")
    for encoded, decoded in (
        (r"\\u002F", "/"), (r"\u002F", "/"),
        (r"\\u0026", "&"), (r"\u0026", "&"),
        (r"\\u003D", "="), (r"\u003D", "="),
        (r"\\u003F", "?"), (r"\u003F", "?"),
    ):
        value = value.replace(encoded, decoded)
    return value.strip("\"' ")


def _trusted_url(raw):
    candidate = _decode_transport(raw)
    try:
        parsed = urlparse(candidate)
        host = (parsed.hostname or "").lower()
        return candidate if parsed.scheme == "https" and any(
            host == domain or host.endswith("." + domain)
            for domain in _ALLOWED_DOMAINS
        ) else None
    except (TypeError, ValueError):
        return None


def extract_avatar_urls(payload):
    """Return unique trusted HTTPS avatar candidates in source preference order."""
    if not isinstance(payload, str) or not payload:
        return []
    payload = payload[:_MAX_PAYLOAD_CHARS]
    candidates = []
    parser = _MetaImageParser()
    try:
        parser.feed(payload)
        candidates.extend(parser.urls)
    except Exception:
        pass

    # API endpoints may return JSON directly instead of HTML.
    # Walk the complete document so nested userInfo.user.avatar_larger.url_list
    # structures are handled by the same bounded recursive extractor.
    try:
        _walk_json(json.loads(payload), candidates)
    except (ValueError, TypeError):
        pass

    scripts = re.findall(r"<script\b[^>]*>(.*?)</script\s*>", payload,
                         flags=re.IGNORECASE | re.DOTALL)
    decoder = json.JSONDecoder()
    for script in scripts:
        text = script.strip()
        if not text:
            continue
        try:
            _walk_json(json.loads(text), candidates)
            continue
        except (ValueError, TypeError):
            pass
        for match in re.finditer(r"[\\[{]", text):
            try:
                value, _ = decoder.raw_decode(text[match.start():])
                _walk_json(value, candidates)
            except (ValueError, TypeError):
                continue

    field_pattern = re.compile(
        r"""["'](?:avatarLarger|avatarMedium|avatarThumb|avatar_larger|avatar_medium|avatar_thumb|avatarUrl|avatar_url|avatar)["']\s*:\s*["']((?:\\.|[^"'])+)["']""",
        re.IGNORECASE,
    )
    candidates.extend(match.group(1) for match in field_pattern.finditer(payload))

    result, seen = [], set()
    for raw in candidates:
        url = _trusted_url(raw)
        if url and url not in seen:
            seen.add(url)
            result.append(url)
    return result
