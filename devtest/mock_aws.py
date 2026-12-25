"""Stand-ins for the AWS IoT credentials provider (HTTPS, wants the device certificate) and S3 (checks every
request's Signature Version 4 with botocore, the AWS SDK's own signer, and keeps what was put).
python3 mock_aws.py <pki dir> <credentials port> <s3 port>"""
import base64, json, ssl, sys, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from botocore.auth import S3SigV4Auth
from botocore.awsrequest import AWSRequest
from botocore.credentials import Credentials

pki, cport, sport = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
AK, SK, TOKEN = 'ASIATESTKEY0000001', 'testsecretkey/abc+def', 'FwoGZXIvYXdzEJr//test+token=='
objects, problems = {}, []


class Creds(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        cert = self.connection.getpeercert()
        ok = self.path == '/role-aliases/rallydash-logs/credentials' and self.headers.get('x-amzn-iot-thingname') == 'rally_tracker' and cert
        body = json.dumps({'credentials': {'accessKeyId': AK, 'secretAccessKey': SK, 'sessionToken': TOKEN,
                                           'expiration': '2099-01-01T00:00:00Z'}} if ok else {'message': 'nope'}).encode()
        self.send_response(200 if ok else 403)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class S3(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def reply(self, code, body=b''):
        self.send_response(code)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def signed_ok(self, method, data):
        auth = self.headers.get('Authorization', '')
        signed = auth.split('SignedHeaders=')[1].split(',')[0].split(';')
        hdrs = {h: self.headers[h] for h in signed if h != 'host'}
        req = AWSRequest(method=method, url='http://%s%s' % (self.headers['Host'], self.path), data=data, headers=hdrs)
        signer = S3SigV4Auth(Credentials(AK, SK, TOKEN), 's3', 'eu-west-1')
        req.context['timestamp'] = self.headers['x-amz-date']
        want = signer.signature(signer.string_to_sign(req, signer.canonical_request(req)), req)
        if auth.split('Signature=')[1] != want:
            problems.append('bad signature for %s %s' % (method, self.path))
            return False
        return True

    def do_GET(self):
        if not self.headers.get('Authorization'):
            # the tests' own look at what was stored
            body = json.dumps({'objects': {k: base64.b64encode(v).decode() for k, v in objects.items()}, 'problems': problems}).encode()
            return self.reply(200, body)
        if not self.signed_ok('GET', b''):
            return self.reply(403, b'<Error><Code>SignatureDoesNotMatch</Code></Error>')
        path, _, query = self.path.partition('?')
        if query:
            from urllib.parse import parse_qs, quote
            q = parse_qs(query)
            prefix = path.rstrip('/') + '/' + q.get('prefix', [''])[0]
            keys = sorted(k for k in objects if k.startswith(prefix))
            bucket = path.strip('/')
            items = ''.join('<Contents><Key>%s</Key><LastModified>2026-12-16T12:00:00.000Z</LastModified><Size>%d</Size></Contents>'
                            % (k[len(bucket) + 2:].replace('&', '&amp;'), len(objects[k])) for k in keys)
            return self.reply(200, ('<?xml version="1.0" encoding="UTF-8"?><ListBucketResult><Name>%s</Name>%s</ListBucketResult>' % (bucket, items)).encode())
        from urllib.parse import unquote
        k = unquote(path)
        if k not in objects:
            return self.reply(404, b'<Error><Code>NoSuchKey</Code><Message>The specified key does not exist.</Message></Error>')
        return self.reply(200, objects[k])

    def do_DELETE(self):
        if not self.signed_ok('DELETE', b''):
            return self.reply(403)
        from urllib.parse import unquote
        objects.pop(unquote(self.path), None)
        return self.reply(204)

    def do_PUT(self):
        data = self.rfile.read(int(self.headers['Content-Length']))
        auth = self.headers.get('Authorization', '')
        signed = auth.split('SignedHeaders=')[1].split(',')[0].split(';')
        hdrs = {h: self.headers[h] for h in signed if h != 'host'}
        req = AWSRequest(method='PUT', url='http://%s%s' % (self.headers['Host'], self.path), data=data, headers=hdrs)
        signer = S3SigV4Auth(Credentials(AK, SK, TOKEN), 's3', 'eu-west-1')
        req.context['timestamp'] = self.headers['x-amz-date']
        cr = signer.canonical_request(req)
        want = signer.signature(signer.string_to_sign(req, cr), req)
        got = auth.split('Signature=')[1]
        if got != want:
            problems.append('bad signature for %s' % self.path)
            self.send_response(403)
        elif self.headers.get('x-amz-security-token') != TOKEN:
            problems.append('no session token')
            self.send_response(403)
        else:
            from urllib.parse import unquote
            objects[unquote(self.path)] = data
            self.send_response(200)
        self.send_header('Content-Length', '0')
        self.end_headers()


ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
ctx.load_cert_chain(pki + '/server.pem', pki + '/server.key')
ctx.load_verify_locations(pki + '/ca.pem')
ctx.verify_mode = ssl.CERT_REQUIRED
c = ThreadingHTTPServer(('127.0.0.1', cport), Creds)
c.socket = ctx.wrap_socket(c.socket, server_side=True)
threading.Thread(target=c.serve_forever, daemon=True).start()
print('ready', flush=True)
ThreadingHTTPServer(('127.0.0.1', sport), S3).serve_forever()
