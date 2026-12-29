import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "python"))
from avatar_engine import extract_avatar_urls


class AvatarEngineTests(unittest.TestCase):
    def test_extracts_open_graph_avatar(self):
        html = '<meta property="og:image" content="https://p16-sign.tiktokcdn.com/avatar.jpeg">'
        self.assertEqual(extract_avatar_urls(html), ["https://p16-sign.tiktokcdn.com/avatar.jpeg"])

    def test_extracts_nested_avatar_url_list(self):
        html = r'''<script id="SIGI_STATE" type="application/json">
        {"UserModule":{"users":{"sample":{"avatarLarger":{"urlList":[
        "https://p16-sign.tiktokcdn.com/large.jpeg",
        "https://p16-sign.tiktokcdn.com/medium.jpeg"]}}}}}
        </script>'''
        self.assertEqual(extract_avatar_urls(html), [
            "https://p16-sign.tiktokcdn.com/large.jpeg",
            "https://p16-sign.tiktokcdn.com/medium.jpeg",
        ])

    def test_extracts_direct_user_detail_json_avatar_larger_url_list(self):
        payload = r'''{
            "userInfo": {
                "user": {
                    "avatar_larger": {
                        "url_list": [
                            "https://p16-sign.tiktokcdn-us.com/large.jpeg",
                            "https://p16-sign.tiktokcdn-us.com/backup.jpeg"
                        ]
                    }
                }
            }
        }'''
        self.assertEqual(extract_avatar_urls(payload), [
            "https://p16-sign.tiktokcdn-us.com/large.jpeg",
            "https://p16-sign.tiktokcdn-us.com/backup.jpeg",
        ])

    def test_extracts_direct_json_avatar_medium(self):
        payload = """{"user":{"avatarMedium":{"urlList":["https://p16-sign.tiktokcdn.com/medium.webp"]}}}"""
        self.assertEqual(extract_avatar_urls(payload), [
            "https://p16-sign.tiktokcdn.com/medium.webp"
        ])

    def test_direct_json_rejects_untrusted_nested_avatar_urls(self):
        payload = """{"userInfo":{"user":{"avatar_larger":{"url_list":["https://attacker.example/a.jpg","http://p16-sign.tiktokcdn.com/b.jpg"]}}}}"""
        self.assertEqual(extract_avatar_urls(payload), [])

    def test_direct_json_deduplicates_escaped_urls(self):
        payload = r'''{"user":{"avatarLarger":{"urlList":["https:\/\/p16-sign.tiktokcdn.com\/avatar.jpeg","https://p16-sign.tiktokcdn.com/avatar.jpeg"]}}}'''
        self.assertEqual(extract_avatar_urls(payload), [
            "https://p16-sign.tiktokcdn.com/avatar.jpeg"
        ])

    def test_rejects_http_and_untrusted_hosts(self):
        html = r'''{"avatarUrl":"http://p16-sign.tiktokcdn.com/a.jpg",
        "avatarMedium":"https://attacker.example/avatar.jpg"}'''
        self.assertEqual(extract_avatar_urls(html), [])

    def test_deduplicates_candidates(self):
        url = "https://p16-sign.tiktokcdn.com/avatar.jpeg"
        html = f'<meta property="og:image" content="{url}"><script type="application/json">{{"avatarUrl":"{url}"}}</script>'
        self.assertEqual(extract_avatar_urls(html), [url])

    def test_empty_input(self):
        self.assertEqual(extract_avatar_urls(""), [])
        self.assertEqual(extract_avatar_urls(None), [])


if __name__ == "__main__":
    unittest.main()
