#!/usr/bin/env bash
# Compile all desktop C# sources in a disposable Linux job. This is not a
# Windows runtime, UI, Vosk, packaging, or device test.
set -euo pipefail
cd "$(dirname "$0")/../.."
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
# These are the versions in THIRD_PARTY.md. Verify the NuGet archive, then
# extract only the managed references. Do not install any native runtimes.
python3 - "$scratch" <<'PY'
import base64
import hashlib
import io
from pathlib import Path
import subprocess
import sys
import zipfile

dest = Path(sys.argv[1])


def references(package, version, digest, paths):
    url = f'https://api.nuget.org/v3-flatcontainer/{package}/{version}/{package}.{version}.nupkg'
    archive = subprocess.check_output(['curl', '-fsSL', '--retry', '2', '--max-time', '60', url])
    if hashlib.sha512(archive).digest() != base64.b64decode(digest):
        raise ValueError('NuGet hash mismatch for ' + package)
    with zipfile.ZipFile(io.BytesIO(archive)) as files:
        for name in paths:
            found = [n for n in files.namelist() if n.lower() == name.lower()]
            if len(found) != 1:
                raise ValueError(f'{name} missing from {[p for p in files.namelist() if p.startswith("lib/")]}')
            binary = files.read(found[0])
            (dest / Path(name).name).write_bytes(binary)
            print('Verified package', package, version, found[0], hashlib.sha256(binary).hexdigest())


references('microsoft.web.webview2', '1.0.2792.45',
           'BamQOyHFoqt33vIfU06xcvC0qHibzG2qT/bSp68FuiWZckosRgp5GyZq/PF4o8vQdtRyCGFVl3VnwOwzUpMY7Q==',
           ['lib/net462/Microsoft.Web.WebView2.Core.dll', 'lib/net462/Microsoft.Web.WebView2.WinForms.dll'])
references('org.k2fsa.sherpa.onnx', '2.0.2',
           '6EYS7lwNIogD9NEuZUtMyymUZvkPh2kOoZ9PHr5ASNl9FSY9qeSU3DbQ22S36RMH+uyj+KJ9oD9kcDOKWtMSjw==',
           ['lib/net45/sherpa-onnx.dll'])
PY
node desktop/tests/SnapshotLifetime.cjs
sources=(desktop/src/*.cs)
mcs -langversion:latest -platform:x64 -target:exe -main:EchoGuardDesktop.CoreRegressionTests \
    -r:System.Core -r:System.Drawing -r:System.Windows.Forms -r:System.Web.Extensions \
    -r:System.IO.Compression -r:System.IO.Compression.FileSystem \
    -r:"$scratch/Microsoft.Web.WebView2.Core.dll" -r:"$scratch/Microsoft.Web.WebView2.WinForms.dll" \
    -r:"$scratch/sherpa-onnx.dll" -resource:desktop/assets/WindowsOcr.ps1,WindowsOcr.ps1 \
    -resource:desktop/assets/desktop.html,desktop.html -out:"$scratch/CoreTests.exe" \
    "${sources[@]}" desktop/tests/CoreRegressionTests.cs
echo "Compiled ${#sources[@]} desktop C# sources and CoreRegressionTests"
# No optional --ocr or --speech modes. Suppress synthetic protocol fixtures.
mono "$scratch/CoreTests.exe" "$PWD" | grep -v '^INTEROP_PACKET='
