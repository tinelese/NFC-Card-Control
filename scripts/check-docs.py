"""Validate repository references without sending private paths to link checkers."""
from pathlib import Path
from urllib.parse import urlsplit, unquote
from html import unescape
import re
import xml.etree.ElementTree as ET

root = Path.cwd().resolve()
links = {}
for file in [*Path('.').glob('*.md'), *Path('docs').rglob('*.md'), *Path('.github').rglob('*.md')]:
    body = file.read_text(encoding='utf-8')
    assert body.startswith(('# ', '## ', '<div ')) and body.count('```') % 2 == 0, file
    assert all(not line.endswith((' ', '\t')) for line in body.splitlines()), file
    refs = set(re.findall(r'\]\(([^)]+)\)|(?:src|srcset|href)="([^"]+)"', body))
    links[file.name] = {unescape(a or b) for a,b in refs}
    for url in links[file.name]:
        parsed = urlsplit(url)
        if parsed.scheme:
            assert parsed.scheme == 'https' and parsed.hostname and not parsed.username, url
            continue
        target = (file.parent / unquote(parsed.path)).resolve()
        assert target.is_relative_to(root) and target.is_file(), (file, url)
        if target.suffix == '.svg':
            ET.parse(target)
        if target.suffix == '.webp':
            assert target.read_bytes()[8:12] == b'WEBP', target
        if target.suffix == '.png':
            assert target.read_bytes()[:8] == b'\x89PNG\r\n\x1a\n', target
for name in ['README.md', 'README.zh-CN.md']:
    body = Path(name).read_text()
    assert all(s in body for s in ['Star History', 'Commons Clause', 'API 102', '26.10.09.4.f', '4230', 'actions/workflows/ci.yml'])
    shots = [s for s in links[name] if s.startswith('assets/screenshots/')]
    assert len(shots) == 6 and body.count('<!-- device-gallery-start -->') == 1
    assert body.count('<!-- device-gallery-end -->') == 1
    sections = re.findall(r'^## (.+)$', body, re.M)
    zh = name == 'README.zh-CN.md'
    assert sections[-2:] == ['Star History', '致谢与许可' if zh else 'Acknowledgements and license']
    for scheme in ['light', 'dark']:
        chart = re.search(rf'<source media="\(prefers-color-scheme: {scheme}\)" srcset="([^"]+)"', body)
        assert chart and 'api.star-history.com/' in chart[1] and ('theme=dark' in chart[1]) == (scheme == 'dark')
    for graph in ['smart-selection', 'learning']:
        assert 'assets/diagrams/' + graph + ('-zh' if zh else '') + '.svg' in links[name]
english = links['README.md']
chinese = {url.replace('-zh.svg', '.svg') for url in links['README.zh-CN.md']}
assert english == chinese, english ^ chinese
version = re.search(r'versionName = "([0-9.]+)"',Path('app/build.gradle.kts').read_text())[1]
assert f'## {version} (' in Path('CHANGELOG.md').read_text()
assert Path(f'docs/releases/v{version}.md').is_file()
forms = list(Path('.github/ISSUE_TEMPLATE').glob('*.yml'))
assert len(forms)==4 and all('id: privacy' in f.read_text() for f in forms)
print(f'Checked {len(links)} documents, bilingual links, images, release notes and issue forms')
