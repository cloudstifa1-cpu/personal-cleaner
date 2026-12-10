#!/usr/bin/env python3
"""Security check, run on every build: no signing keys, passwords or API keys in the repo.
The only signing key allowed is the encrypted one at signing/release.keystore.enc."""
import re, subprocess, sys

files = subprocess.run(['git', 'ls-files'], capture_output=True, text=True).stdout.split()
fails = []

for f in files:
    if re.search(r'\.(jks|keystore|p12|pem|key)$', f, re.I) or re.search(r'(^|/)\.env', f):
        fails.append('key or secrets file in the repo: ' + f)

if 'signing/release.keystore.enc' not in files:
    fails.append('missing signing/release.keystore.enc (the encrypted signing key)')

PW = re.compile(r'(storePassword|keyPassword)\s*=?\s*["\']')
KEYS = re.compile(r'sk-ant-[A-Za-z0-9_-]{40,}|sk-(?:proj-)?[A-Za-z0-9_-]{40,}|AIza[0-9A-Za-z_-]{35}'
                  r'|gh[pos]_[A-Za-z0-9]{36}|-----BEGIN [A-Z ]*PRIVATE KEY-----|sk_live_[0-9a-zA-Z]{20,}')
for f in files:
    if not re.search(r'\.(gradle|kts|kt|java|js|html|json|xml|yml|yaml|properties|py|toml)$', f):
        continue
    try:
        text = open(f, encoding='utf-8', errors='ignore').read()
    except OSError:
        continue
    if PW.search(text):
        fails.append('signing password written in ' + f + ' (use the SIGNING_PASS secret)')
    if KEYS.search(text):
        fails.append('API key or private key in ' + f)

if fails:
    print('SECURITY CHECK FAILED:\n  ' + '\n  '.join(fails))
    sys.exit(1)
print('security check passed')
