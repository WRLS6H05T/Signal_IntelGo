#!/usr/bin/env python3
"""Re-signs the v1 repository indexes with SHA-256, keeping the certificate that signed them.

Why this exists: fdroidserver signs index-v1.jar and index.jar with SHA1withRSA whatever the JDK
supports. Its own signindex.py says why - "The old indexes must be signed by SHA1withRSA otherwise
they will no longer be compatible with old Androids" - and entry.jar, the index-v2 entry point that
a current client reads, is already signed with SHA-256 by apksigner. The consequence is that a
modern JDK cannot verify the v1 jars at all: a JDK 21 jarsigner answers "the jar will be treated as
unsigned, because it is signed with a weak algorithm that is now disabled", which is the string this
repository's own checks kept tripping over.

The fix is a re-sign, not a new key. What F-Droid pins when a repository is added is the
certificate, not the digest algorithm, so the same keystore and alias leave the fingerprint exactly
where it was and no phone has to remove and re-add the repository. That claim is not taken on trust
here: the fingerprint is read before and after with keytool and the run fails if it moved, and the
result is then verified with jarsigner and read back for the literal SHA-256 digest lines.

Passwords come from the environment - FDROID_KEY_STORE_PASS and FDROID_KEY_PASS - so they never
appear in a command line, a log or this script's arguments. The workflow reads them out of the same
config.yml that fdroidserver uses; nothing here needs a secret the repository does not already
carry.
"""

import argparse
import os
import shutil
import subprocess
import sys
import zipfile

# The v1 index, and the same repository in the pre-v1 format that only very old clients read. Both
# are signed by fdroidserver with SHA-1 and both are re-signed here.
JARS = ("index-v1.jar", "index.jar")
# What each jar must still contain after the signature blocks are rewritten.
PAYLOAD = {"index-v1.jar": "index-v1.json", "index.jar": "index.xml"}


def tool(name):
    """jarsigner and keytool from the JDK that is running, or from PATH."""
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = os.path.join(java_home, "bin", name)
        if os.path.exists(candidate) or os.path.exists(candidate + ".exe"):
            return candidate
    found = shutil.which(name)
    if not found:
        raise SystemExit("%s not found: this needs a JDK, and the workflow sets one up for Gradle" % name)
    return found


def run(command, what):
    result = subprocess.run(command, capture_output=True, text=True)
    output = (result.stdout + result.stderr).strip()
    if result.returncode != 0:
        raise SystemExit("%s failed (exit %d):\n%s" % (what, result.returncode, output))
    return output


def fingerprint(jar):
    """The SHA-256 fingerprint of the certificate a jar is signed with."""
    output = run([tool("keytool"), "-printcert", "-jarfile", jar], "reading the certificate of " + jar)
    for line in output.splitlines():
        line = line.strip()
        if line.startswith("SHA256:"):
            return line.split(":", 1)[1].strip()
    raise SystemExit("no SHA-256 fingerprint in keytool's answer for " + jar)


def keystore_fingerprint(keystore, alias, password):
    output = run(
        [tool("keytool"), "-list", "-v", "-keystore", keystore, "-alias", alias, "-storepass:env", "FDROID_KEY_STORE_PASS"],
        "reading the certificate of " + keystore,
    )
    for line in output.splitlines():
        line = line.strip()
        if line.startswith("SHA256:"):
            return line.split(":", 1)[1].strip()
    raise SystemExit("no SHA-256 fingerprint in keytool's answer for " + keystore)


def strip_signature(jar, payload):
    """Drops META-INF so jarsigner writes a new signature instead of adding a second one."""
    with zipfile.ZipFile(jar) as src:
        entries = [(info, src.read(info.filename)) for info in src.infolist()]
    kept = [(info, data) for info, data in entries if not info.filename.startswith("META-INF/")]
    names = [info.filename for info, _ in kept]
    if payload not in names:
        raise SystemExit("%s does not contain %s, so it is not the index fdroidserver wrote" % (jar, payload))
    # A temp file beside the original, so a failure half way through leaves the index untouched.
    temporary = jar + ".resigned"
    with zipfile.ZipFile(temporary, "w", zipfile.ZIP_DEFLATED) as out:
        for info, data in kept:
            out.writestr(info, data)
    os.replace(temporary, jar)
    return names


def check_algorithm(jar):
    """Reads the signature back: the digest lines say which algorithm actually signed it."""
    with zipfile.ZipFile(jar) as z:
        signature_files = [n for n in z.namelist() if n.endswith(".SF")]
        if not signature_files:
            raise SystemExit("%s has no signature file" % jar)
        body = z.read(signature_files[0]).decode("latin-1")
    if "SHA-256-Digest-Manifest" not in body:
        raise SystemExit("%s is not signed with SHA-256:\n%s" % (jar, body))
    if "SHA1-Digest" in body:
        raise SystemExit("%s still carries a SHA-1 signature block:\n%s" % (jar, body))
    return signature_files[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--repodir", required=True, help="the repo/ directory fdroid update wrote")
    parser.add_argument("--keystore", required=True, help="the keystore fdroidserver signed with")
    parser.add_argument("--alias", required=True, help="the key alias inside that keystore")
    args = parser.parse_args()

    if not os.environ.get("FDROID_KEY_STORE_PASS"):
        raise SystemExit("FDROID_KEY_STORE_PASS is not set")
    if not os.environ.get("FDROID_KEY_PASS"):
        # fdroidserver uses keystorepass when config.yml names no keypass.
        os.environ["FDROID_KEY_PASS"] = os.environ["FDROID_KEY_STORE_PASS"]

    expected = keystore_fingerprint(args.keystore, args.alias, None)
    print("certificate in %s: %s" % (os.path.basename(args.keystore), expected))

    signed = 0
    for name in JARS:
        jar = os.path.join(args.repodir, name)
        if not os.path.exists(jar):
            continue
        before = fingerprint(jar)
        if before != expected:
            raise SystemExit(
                "%s is signed by a different certificate, so re-signing it would make every installed "
                "phone remove and re-add the repository: %s" % (jar, before)
            )
        strip_signature(jar, PAYLOAD[name])
        run(
            [
                tool("jarsigner"),
                "-keystore",
                args.keystore,
                "-storepass:env",
                "FDROID_KEY_STORE_PASS",
                "-keypass:env",
                "FDROID_KEY_PASS",
                "-digestalg",
                "SHA-256",
                "-sigalg",
                "SHA256withRSA",
                jar,
                args.alias,
            ],
            "signing " + jar,
        )
        after = fingerprint(jar)
        if after != before:
            raise SystemExit("re-signing %s moved the certificate: %s -> %s" % (jar, before, after))
        run([tool("jarsigner"), "-verify", jar], "verifying " + jar)
        signature = check_algorithm(jar)
        print("%s: %s, SHA-256, certificate unchanged (%s)" % (name, signature, after))
        signed += 1

    if signed == 0:
        raise SystemExit("no v1 index in %s: fdroid update wrote nothing to re-sign" % args.repodir)
    print("re-signed %d index jar(s) with SHA-256 under the certificate the repo already had" % signed)
    return 0


if __name__ == "__main__":
    sys.exit(main())
