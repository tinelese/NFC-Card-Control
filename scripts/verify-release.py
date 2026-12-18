"""Verify the pre-signed draft against this run's exact build before publication."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
import zipfile


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def api(route, *args):
    path = 'repos/tinelese/NFC-Card-Control' + ('/' + route if route else '')
    return subprocess.check_output(['gh', 'api', path, *args])


def draft():
    releases = json.loads(api('releases?per_page=100'))
    matches = [r for r in releases if r['tag_name'] == tag and r['draft']]
    require(len(matches) == 1, 'Expected one matching release draft')
    r = matches[0]
    require(r['target_commitish'] == os.environ['GITHUB_SHA'], 'Draft target differs from CI commit')
    require(not r['prerelease'] and r['author']['login'] == 'tinelese', 'Unexpected release metadata')
    require(r['body'].replace('\r\n','\n').strip() == notes.strip(), 'Draft notes differ from repository')
    require(len(r['assets']) == 3 and {a['name'] for a in r['assets']} == expected, 'Unexpected draft files')
    return r


def payload(path):
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)), 'Duplicate APK entries')
        return {n: hashlib.sha256(archive.read(n)).digest() for n in names}


def check(apk):
    sdk = Path(os.environ['ANDROID_HOME']) / 'build-tools/36.0.0'
    env = {k:v for k,v in os.environ.items() if k != 'GH_TOKEN'}
    def run(*cmd):
        return subprocess.check_output(cmd, text=True, env=env)
    info = run(sdk/'apksigner', 'verify', '--verbose', '--print-certs', apk)
    require('Number of signers: 1\n' in info and 'Verified using v3 scheme (APK Signature Scheme v3): true' in info, 'Signing scheme')
    require('Signer #1 certificate SHA-256 digest: ' + signer + '\n' in info, 'Signing certificate mismatch')
    package = run(sdk/'aapt', 'dump', 'badging', apk)
    require(package.startswith(f"package: name='io.github.tinelese.nfccardcontrol' versionCode='{code}' versionName='{version}' "), 'Package/version mismatch')
    require('application-debuggable' not in package, 'Debuggable release')
    permissions = run(sdk/'aapt', 'dump', 'permissions', apk).splitlines()
    require(sorted(permissions) == sorted(Path('scripts/release-permissions.txt').read_text().splitlines()), 'Permission change')
    signed = payload(apk)
    built = payload('unsigned/app-release-unsigned.apk')
    differences = sorted(n for n in set(signed) | set(built) if signed.get(n) != built.get(n))
    require(not differences, f'Signed APK payload differs from the CI build in {differences}')
    with zipfile.ZipFile(apk) as archive:
        revision = archive.read('META-INF/version-control-info.textproto').decode()
    require(os.environ['GITHUB_SHA'] in revision, 'APK built at a different Git revision')
    print(run('python3', 'scripts/verify-module.py', apk))


gradle = Path('app/build.gradle.kts').read_text()
version = re.search(r'versionName = "(\d+\.\d+\.\d+)"', gradle)[1]
code = re.search(r'versionCode = (\d+)', gradle)[1]
tag = 'v' + version
name = f'NFC-Card-Control-{tag}.apk'
expected = {name, name + '.sha256', 'CHANGELOG.md'}
signer = '571c62e5608013f4d2e6a6d8d9ece4badb330a0459806a8e6c9782e964a8bd3c'
notes = Path(f'docs/releases/{tag}.md').read_text()
require(signer in notes, 'Signer missing from release notes')
require(f'## {version} ({code})' in Path('CHANGELOG.md').read_text(), 'Changelog version mismatch')
rows = Path('docs/COMPATIBILITY.md').read_text().splitlines()
require(any(row.startswith(f'| {version} ({code}) | ') and row.endswith(' | 通过 / Pass' * 3 + ' |')
            for row in rows), 'Device review pending for this build')
for page in ['README.md', 'README.zh-CN.md']:
    require(Path(page).read_text().count('src="assets/screenshots/') == 6, 'Device gallery missing')
release = draft()
with TemporaryDirectory() as directory:
    for asset in release['assets']:
        data = api(f"releases/assets/{asset['id']}", '-H', 'Accept: application/octet-stream')
        require('sha256:' + hashlib.sha256(data).hexdigest() == asset['digest'], 'Asset digest mismatch')
        (Path(directory)/asset['name']).write_bytes(data)
    apk = Path(directory)/name
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    require(name + ".sha256" in notes and Path(str(apk)+'.sha256').read_text() == f'{digest}  {name}\n', 'Checksum mismatch')
    require((apk.parent/'CHANGELOG.md').read_bytes() == Path('CHANGELOG.md').read_bytes(), 'Changelog mismatch')
    check(apk)
print('Verified', tag, 'build', code, digest)
if os.environ.get('PUBLISH') == 'true':
    require(os.environ['GITHUB_EVENT_NAME'] == 'push' and os.environ['GITHUB_REF'] == 'refs/tags/' + tag, 'Unexpected release tag')
    require(not json.loads(api(''))['private'], 'Private repository')
    latest = draft()
    require(latest['id'] == release['id'] and latest['updated_at'] == release['updated_at'] and
            {(a['id'], a['digest']) for a in latest['assets']} == {(a['id'], a['digest']) for a in release['assets']},
            'Draft changed during verification')
    published = json.loads(api(f"releases/{release['id']}", '-X', 'PATCH', '-F', 'draft=false'))
    require(not published['draft'] and published['tag_name'] == tag, 'Publication failed')
    print(published['html_url'])
else:
    print('Rehearsal only. Draft retained.')
