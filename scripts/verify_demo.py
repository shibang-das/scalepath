"""Build/test only the trusted bundled demo after applying ScalePath's actual output.

Never execute an arbitrary uploaded or GitHub repository in this verification script.
Run after ./mvnw verify. Requires Python 3.10+, Java, Git, and Maven (or --maven).
"""
import argparse
import base64
import io
import json
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
import urllib.request
import zipfile


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--maven', default='mvn')
    parser.add_argument('--settings')
    parser.add_argument('--maven-repo')
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    base = root / 'work'
    base.mkdir(exist_ok=True)
    directory = Path(tempfile.mkdtemp(prefix='demo-verification-', dir=base)).resolve()
    if not directory.is_relative_to(base.resolve()):
        raise RuntimeError('Verification directory must stay inside work/')
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    java = str(Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')) if os.environ.get('JAVA_HOME') else 'java'
    flags = subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0
    with (directory / 'scalepath.log').open('w') as log:
        process = subprocess.Popen([java, '-jar', str(root / 'target/scalepath-0.1.0.jar'), f'--server.port={port}', '--server.address=127.0.0.1'], cwd=root, stdout=log, stderr=subprocess.STDOUT, creationflags=flags)
        try:
            origin = f'http://127.0.0.1:{port}'
            deadline = time.monotonic() + 45
            while True:
                try:
                    with urllib.request.urlopen(origin + '/api/health', timeout=2) as response:
                        if response.status == 200:
                            break
                except OSError:
                    if process.poll() is not None or time.monotonic() > deadline:
                        raise RuntimeError(f'ScalePath did not start; inspect {directory / "scalepath.log"}')
                    time.sleep(.5)
            body = json.dumps({'dailyActiveUsers': 10000, 'requestsPerUserPerDay': 20, 'peakMultiplier': 5, 'latencyTargetMs': 500}).encode()
            request = urllib.request.Request(origin + '/api/analyze/demo', data=body, headers={'Content-Type': 'application/json'})
            with urllib.request.urlopen(request, timeout=30) as response:
                result = json.load(response)
            with urllib.request.urlopen(origin + '/api/demo/source', timeout=10) as response:
                source = response.read()
            project = directory / 'catalog'
            project.mkdir()
            # Only the app's fixed bundled demo archive is extracted, never user input.
            with zipfile.ZipFile(io.BytesIO(source)) as archive:
                for member in archive.infolist():
                    target = (project / member.filename).resolve()
                    if not target.is_relative_to(project.resolve()):
                        raise RuntimeError('Unexpected demo archive path')
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(archive.read(member))
            bundle = zipfile.ZipFile(io.BytesIO(base64.b64decode(result['bundleBase64'])))
            patch = directory / 'changes.patch'
            patch.write_bytes(bundle.read('changes.patch'))
            subprocess.run(['git', 'init', '-q'], cwd=project, check=True)
            subprocess.run(['git', 'apply', '--check', str(patch)], cwd=project, check=True)
            subprocess.run(['git', 'apply', str(patch)], cwd=project, check=True)
            test = project / 'src/test/java/demo/PaginationIntegrationTest.java'
            test.parent.mkdir(parents=True, exist_ok=True)
            test.write_bytes((root / 'scripts/fixtures/PaginationIntegrationTest.java').read_bytes())
            command = [args.maven, '-B']
            if args.settings:
                command += ['-s', str(Path(args.settings).resolve())]
            if args.maven_repo:
                command += ['-Dmaven.repo.local=' + str(Path(args.maven_repo).resolve())]
            command += ['test']
            with (directory / 'catalog-tests.log').open('w') as test_log:
                completed = subprocess.run(command, cwd=project, stdout=test_log, stderr=subprocess.STDOUT, creationflags=flags)
            if completed.returncode:
                raise RuntimeError(f'Patched catalog tests failed; inspect {directory / "catalog-tests.log"}')
            # Independently check Windows CRLF hunks, with Git line-ending conversion disabled.
            crlf_project = directory / 'catalog-crlf'
            crlf_project.mkdir()
            crlf_zip = io.BytesIO()
            with zipfile.ZipFile(io.BytesIO(source)) as original, zipfile.ZipFile(crlf_zip, 'w', zipfile.ZIP_DEFLATED) as converted:
                for name in original.namelist():
                    data = original.read(name).replace(b'\r\n', b'\n').replace(b'\n', b'\r\n')
                    target = (crlf_project / name).resolve()
                    if not target.is_relative_to(crlf_project.resolve()):
                        raise RuntimeError('Unexpected demo archive path')
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(data)
                    converted.writestr(name, data)
            boundary = 'ScalePathCrlfVerificationBoundary'
            multipart = ('--' + boundary + '\r\nContent-Disposition: form-data; name="file"; filename="catalog.zip"\r\nContent-Type: application/zip\r\n\r\n').encode() + crlf_zip.getvalue() + ('\r\n--' + boundary + '--\r\n').encode()
            request = urllib.request.Request(origin + '/api/analyze/zip', data=multipart, headers={'Content-Type': 'multipart/form-data; boundary=' + boundary})
            with urllib.request.urlopen(request, timeout=30) as response:
                crlf_result = json.load(response)
            crlf_patch = directory / 'crlf.patch'
            crlf_patch.write_bytes(crlf_result['patch'].encode())
            subprocess.run(['git', 'init', '-q'], cwd=crlf_project, check=True)
            subprocess.run(['git', 'config', 'core.autocrlf', 'false'], cwd=crlf_project, check=True)
            subprocess.run(['git', 'apply', '--check', str(crlf_patch)], cwd=crlf_project, check=True)
            print('PASS: generated patch applies, compiles, returns 20 records by default, caps excessive sizes at 100, and orders the next page correctly.')
            print('PASS: generated patch also applies to CRLF source without Git line-ending conversion.')
            print('Verification artifacts:', directory)
        finally:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


if __name__ == '__main__':
    main()
