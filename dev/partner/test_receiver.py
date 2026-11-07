import base64
import hashlib
import hmac
import json
import sqlite3
import ssl
import subprocess
import tempfile
import threading
import time
import unittest
import urllib.request
import urllib.error
from pathlib import Path
from receiver import server


class ReceiverTest(unittest.TestCase):
    def test_signature_rotation_duplicate_and_process_restart_storage(self):
        with tempfile.TemporaryDirectory() as folder:
            folder=Path(folder)
            cert,key,keys,db=[folder/name for name in ("cert.pem","key.pem","keys.json","events.sqlite")]
            subprocess.run(["openssl","req","-x509","-newkey","rsa:2048","-nodes",
                            "-keyout",str(key),"-out",str(cert),"-days","1","-subj","/CN=localhost",
                            "-addext","subjectAltName=DNS:localhost"],check=True,capture_output=True)
            secrets={"v1":bytes(32),"v2":bytes([1])*32}
            keys.write_text(json.dumps({k:base64.b64encode(v).decode() for k,v in secrets.items()}))
            context=ssl.create_default_context(cafile=str(cert))
            def start():
                http=server(0,str(cert),str(key),str(keys),str(db))
                thread=threading.Thread(target=http.serve_forever)
                thread.start()
                return http,thread
            http,thread=start()
            def send(body,key_id="v1",timestamp=None,corrupt=False):
                stamp=int(time.time()) if timestamp is None else timestamp
                signed=f"{key_id}\n{stamp}\nevent-1\n{body}".encode()
                signature=hmac.new(secrets[key_id],signed,hashlib.sha256).hexdigest()
                request=urllib.request.Request(f"https://localhost:{http.server_port}/hook",data=body.encode(),
                    headers={"Idempotency-Key":"event-1","X-Partner-Key-Id":key_id,"X-Partner-Timestamp":str(stamp),
                             "X-Partner-Signature":"0"*64 if corrupt else signature})
                try:
                    with urllib.request.urlopen(request,context=context,timeout=5) as response:return response.status
                except urllib.error.HTTPError as error:return error.code
            body=json.dumps({"eventId":"event-1","result":{"code":"ORDER_ACCEPTED"}})
            try:
                self.assertEqual(send(body,corrupt=True),401)
                self.assertEqual(send(body,timestamp=int(time.time())-301),401)
                self.assertEqual(send(body),204)
                self.assertEqual(send(body,"v2"),204)
                self.assertEqual(send(body.replace("ORDER_ACCEPTED","CHANGED")),409)
            finally:
                http.shutdown();http.server_close();thread.join()
            http,thread=start()
            try:
                self.assertEqual(send(body,"v2"),204)
                with sqlite3.connect(db) as connection:
                    self.assertEqual(connection.execute("SELECT count(*) FROM events").fetchone()[0],1)
            finally:
                http.shutdown();http.server_close();thread.join()


if __name__=="__main__":
    unittest.main()
