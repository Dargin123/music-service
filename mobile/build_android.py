"""Build and verify a signed Android test APK with a local SDK and JDK."""
import argparse
import json
import os
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent


def run(*command, cwd=None):
    subprocess.run([str(arg) for arg in command], check=True, cwd=cwd)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--platform", type=Path, required=True, help="SDK platforms/android-34 directory")
    parser.add_argument("--build-tools", type=Path, required=True, help="Android Build Tools directory")
    parser.add_argument("--java-home", type=Path, required=True, help="JDK directory")
    parser.add_argument("--server-origin", default="http://10.0.2.2:8000", help="Django server origin, including scheme")
    args = parser.parse_args()
    origin = urlsplit(args.server_origin)
    local_http = origin.scheme == "http" and origin.hostname in {"10.0.2.2", "127.0.0.1", "localhost"}
    if ((origin.scheme != "https" and not local_http) or not origin.hostname or origin.username
            or origin.password or origin.path not in ("", "/") or origin.query or origin.fragment):
        parser.error("Use an HTTPS origin or an HTTP origin for local Android testing")
    server = origin._replace(path="").geturl()
    suffix = ".exe" if os.name == "nt" else ""
    jdk = args.java_home.resolve() / "bin"
    java = jdk / ("java" + suffix)
    android_jar = args.platform.resolve() / "android.jar"
    tools = args.build_tools.resolve()
    source = ROOT / "android"
    output = ROOT / "build"
    output.mkdir(exist_ok=True)
    keystore = ROOT.parent / ".tools" / "android" / "heavy-swag-debug.keystore"
    keystore.parent.mkdir(parents=True, exist_ok=True)
    if not keystore.exists():
        run(jdk / ("keytool" + suffix), "-genkeypair", "-keystore", keystore, "-storepass", "android",
            "-keypass", "android", "-alias", "androiddebugkey", "-keyalg", "RSA", "-keysize", "2048",
            "-validity", "10000", "-dname", "CN=HeavySwagMusic Local Test")
    with TemporaryDirectory(dir=output) as temporary:
        work = Path(temporary)
        resources = work / "resources.zip"
        aapt = tools / ("aapt2" + suffix)
        run(aapt, "compile", "--dir", source / "res", "-o", resources)
        unsigned = work / "unsigned.apk"
        generated = work / "generated"
        generated.mkdir()
        manifest = work / "AndroidManifest.xml"
        manifest_text = (source / "AndroidManifest.xml").read_text(encoding="utf-8")
        if local_http:
            manifest_text = manifest_text.replace('usesCleartextTraffic="false"', 'usesCleartextTraffic="true"')
        manifest.write_text(manifest_text, encoding="utf-8")
        config = generated / "BuildConfig.java"
        config.write_text("package io.heavyswag.music; final class BuildConfig { "
                          f"static final String SERVER_ORIGIN = {json.dumps(server)}; }}", encoding="utf-8")
        run(aapt, "link", "-I", android_jar, "--manifest", manifest,
            "--java", generated, "-o", unsigned, resources)
        classes = work / "classes"
        classes.mkdir()
        run(jdk / ("javac" + suffix), "--release", "8", "-encoding", "UTF-8", "-Xlint:-options",
            "-classpath", android_jar, "-d", classes, *sorted(source.glob("*.java")), *generated.rglob("*.java"))
        run(java, "-cp", tools / "lib" / "d8.jar", "com.android.tools.r8.D8", "--min-api", "26",
            "--lib", android_jar, "--output", work, *sorted(classes.rglob("*.class")))
        run(tools / ("aapt" + suffix), "add", unsigned, "classes.dex", cwd=work)
        aligned = work / "aligned.apk"
        run(tools / ("zipalign" + suffix), "-f", "4", unsigned, aligned)
        apk = work / "HeavySwagMusic-test.apk"
        signer = tools / "lib" / "apksigner.jar"
        run(java, "-jar", signer, "sign", "--ks", keystore, "--ks-pass", "pass:android",
            "--key-pass", "pass:android", "--out", apk, aligned)
        run(java, "-jar", signer, "verify", "--verbose", apk)
        run(tools / ("zipalign" + suffix), "-c", "4", apk)
        verified = output / apk.name
        apk.replace(verified)
        print(verified)


if __name__ == "__main__":
    main()
