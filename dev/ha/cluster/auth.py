"""격리 실습용 HTTPS 인증서·JWT를 매 실행 새로 만듭니다. 개인키는 runtime에만 둡니다."""
import base64
import json
import os
import subprocess
import time
from pathlib import Path


def run(*args):
    return subprocess.check_output(args, stderr=subprocess.DEVNULL).decode().strip()


def encode(value):
    if not isinstance(value, bytes):
        value = json.dumps(value, separators=(',', ':')).encode()
    return base64.urlsafe_b64encode(value).decode().rstrip('=')


def prepare(directory):
    directory.mkdir(parents=True, exist_ok=True)
    directory.chmod(0o700)
    key, cert = directory/'auth.key', directory/'auth.crt'
    run('openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', str(key),
        '-out', str(cert), '-days', '2', '-subj', '/CN=auth', '-addext', 'subjectAltName=DNS:auth')
    key.chmod(0o600)
    (directory/'auth.pem').write_bytes(cert.read_bytes()+key.read_bytes())
    (directory/'auth.pem').chmod(0o600)
    modulus = run('openssl', 'rsa', '-in', str(key), '-noout', '-modulus').split('=')[1]
    jwk = {'kty':'RSA','use':'sig','alg':'RS256','kid':'lab','n':encode(bytes.fromhex(modulus)),'e':'AQAB'}
    (directory/'jwks.json').write_text(json.dumps({'keys':[jwk]}))
    keytool = str(Path(os.environ['JAVA_HOME'])/'bin/keytool')
    run(keytool, '-importcert', '-noprompt', '-alias', 'lab', '-file', str(cert),
        '-keystore', str(directory/'trust.p12'), '-storepass', 'changeit', '-storetype', 'PKCS12')
    (directory/'auth.cfg').write_text('''global
    nbthread 2
    maxconn 128
    log stdout format raw local0
defaults
    mode http
    timeout connect 3s
    timeout client 5s
    timeout server 5s
frontend jwks
    bind :8443 ssl crt /config/auth.pem
    http-request return status 200 content-type application/json file /config/jwks.json
''')


def token(directory, subject):
    now = int(time.time())
    message = encode({'alg':'RS256','kid':'lab'})+'.'+encode({
        'iss':'https://auth:8443', 'sub':subject, 'aud':['titan-ha'],
        'iat':now, 'exp':now+3600, 'scope':'orders:write orders:read balances:read'})
    signature = subprocess.check_output(['openssl','dgst','-sha256','-sign',str(directory/'auth.key')],
                                        input=message.encode(), stderr=subprocess.DEVNULL)
    return message+'.'+encode(signature)
