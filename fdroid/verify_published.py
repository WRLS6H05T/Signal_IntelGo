#!/usr/bin/env python3
"""Reads the published F-Droid repo the way a client does, and checks it against the build.

Why this exists: a green publish run only ever meant "the upload worked". Twice the listing lost
an element - the icon the APK could not supply, and screenshots that were never in the APK at
all - while every step reported success, because the index is written by fdroidserver and nobody
read it back. This fetches what a phone fetches and refuses to pass unless the name, the licence,
the icon, the screenshots, the version and the APK digest are all there and all match the build
that was just made.

It waits, deliberately. The branch is served by raw.githubusercontent.com, whose CDN keeps the
previous index for minutes after a force-push, so a check that ran once would report the *last*
build and be wrong in the safest-looking way possible.
"""

import argparse
import hashlib
import io
import json
import re
import sys
import time
import urllib.request
import zipfile

UA = "Signal_IntelGo verify/1.0 (post-publish listing check)"


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return resp.read()


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def metadata_scalar(path, key):
    """One top-level `Key: value` line from the F-Droid metadata, without a YAML dependency."""
    text = open(path, encoding="utf-8").read()
    match = re.search(r"^" + re.escape(key) + r":\s*(.+?)\s*$", text, re.MULTILINE)
    if not match:
        raise SystemExit("metadata %s has no %s: line" % (path, key))
    return match.group(1).strip().strip('"')


def check(repo_url, built_path, metadata_path, apk_path, screenshots):
    """Returns (problems, facts): everything wrong, and what was actually verified."""
    problems, facts = [], []
    repo_url = repo_url.rstrip("/")

    built = json.load(open(built_path, encoding="utf-8"))
    package = next(iter(built["packages"]))
    built_versions = list(built["packages"][package]["versions"].values())
    if len(built_versions) != 1:
        problems.append("the build's own index lists %d versions, not 1" % len(built_versions))
        return problems, facts
    want_version = built_versions[0]["manifest"]
    apk_bytes = open(apk_path, "rb").read()

    expect_name = metadata_scalar(metadata_path, "Name")
    expect_license = metadata_scalar(metadata_path, "License")

    # ---- what the client reads first ----
    entry = json.loads(fetch(repo_url + "/entry.json"))
    index_bytes = fetch(repo_url + "/index-v2.json")
    if sha256(index_bytes) != entry["index"]["sha256"]:
        problems.append("entry.json does not hash to the published index-v2.json")
    if len(index_bytes) != entry["index"]["size"]:
        problems.append("entry.json's index size does not match the published index")
    facts.append("entry.json -> index-v2.json hash and size match")

    index = json.loads(index_bytes)
    if package not in index.get("packages", {}):
        problems.append("the published index has no %s" % package)
        return problems, facts
    meta = index["packages"][package]["metadata"]

    name = meta.get("name", {}).get("en-US")
    if name != expect_name:
        problems.append("published name is %r, metadata says %r" % (name, expect_name))
    else:
        facts.append("name: " + name)

    licence = meta.get("license")
    if licence != expect_license:
        problems.append("published licence is %r, metadata says %r" % (licence, expect_license))
    else:
        facts.append("licence: " + licence)

    # ---- the icon: the element that went missing first ----
    icons = meta.get("icon") or {}
    if not icons:
        problems.append("the published index carries no icon")
    for locale, icon in icons.items():
        path = icon.get("name", "")
        data = fetch(repo_url + ("" if path.startswith("/") else "/") + path)
        if sha256(data) != icon.get("sha256"):
            problems.append("icon %s does not hash to the index" % path)
        else:
            facts.append("icon %s (%d B)" % (path.rsplit("/", 1)[-1], len(data)))

    # ---- the screenshots: the element that went missing second ----
    shots = (meta.get("screenshots") or {}).get("phone", {}).get("en-US", [])
    if len(shots) != screenshots:
        problems.append(
            "published %d phone screenshots, the repository has %d" % (len(shots), screenshots)
        )
    for shot in shots:
        path = shot.get("name", "")
        data = fetch(repo_url + ("" if path.startswith("/") else "/") + path)
        if sha256(data) != shot.get("sha256"):
            problems.append("screenshot %s does not hash to the index" % path)
    if shots and len(shots) == screenshots:
        facts.append("screenshots: %d, all hashing to the index" % len(shots))

    # ---- the build itself ----
    versions = list(index["packages"][package].get("versions", {}).values())
    if len(versions) != 1:
        problems.append("the published index lists %d versions, not 1" % len(versions))
    else:
        published = versions[0]
        got = published["manifest"]
        if (got.get("versionName"), got.get("versionCode")) != (
            want_version.get("versionName"),
            want_version.get("versionCode"),
        ):
            problems.append(
                "published version is %s/%s, the build is %s/%s"
                % (
                    got.get("versionName"),
                    got.get("versionCode"),
                    want_version.get("versionName"),
                    want_version.get("versionCode"),
                )
            )
        else:
            facts.append("version: %s (%s)" % (got["versionName"], got["versionCode"]))
        if published["file"].get("sha256") != sha256(apk_bytes):
            problems.append("the published APK digest is not the APK this run built")
        elif published["file"].get("size") != len(apk_bytes):
            problems.append("the published APK size is not the APK this run built")
        else:
            facts.append("APK: %d B, sha256 %s" % (len(apk_bytes), sha256(apk_bytes)[:16] + "…"))
        # The client downloads exactly this path, so it has to answer.
        apk_data = fetch(repo_url + published["file"]["name"])
        if sha256(apk_data) != published["file"]["sha256"]:
            problems.append("the APK served from the repo is not the APK the index names")

    # ---- the legacy index: older clients read nothing else ----
    try:
        jar = zipfile.ZipFile(io.BytesIO(fetch(repo_url + "/index-v1.jar")))
        v1 = json.loads(jar.read("index-v1.json").decode("utf-8"))
        app = v1["apps"][0]
        if app.get("name") != expect_name:
            problems.append("index-v1 name is %r" % app.get("name"))
        if app.get("license") != expect_license:
            problems.append("index-v1 licence is %r" % app.get("license"))
        localized = (app.get("localized") or {}).get("en-US") or {}
        if not localized.get("icon"):
            problems.append("index-v1 carries no icon for en-US")
        if len(localized.get("phoneScreenshots") or []) != screenshots:
            problems.append("index-v1 carries %d screenshots" % len(localized.get("phoneScreenshots") or []))
        # fdroidserver signs the v1 jar with SHA-1 and the publish step re-signs it with SHA-256,
        # so a branch that still carries SHA-1 means the re-sign did not happen - which is exactly
        # the state a modern JDK refuses to verify. Read the digest lines back rather than trusting
        # the step that wrote them.
        signature_files = [n for n in jar.namelist() if n.endswith(".SF")]
        signature = jar.read(signature_files[0]).decode("latin-1") if signature_files else ""
        if "SHA-256-Digest-Manifest" not in signature:
            problems.append("index-v1.jar is not signed with SHA-256")
        elif "SHA1-Digest" in signature:
            problems.append("index-v1.jar still carries a SHA-1 signature block")
        else:
            facts.append("index-v1.jar signature: " + signature_files[0] + ", SHA-256")

        v1_version = v1["packages"][package][0]
        if (v1_version.get("versionName"), v1_version.get("versionCode")) != (
            want_version.get("versionName"),
            want_version.get("versionCode"),
        ):
            problems.append("index-v1 version is %s/%s" % (v1_version.get("versionName"), v1_version.get("versionCode")))
        else:
            facts.append("index-v1 agrees: name, licence, icon, %d screenshots, version" % screenshots)
    except KeyError as missing:
        problems.append("index-v1 is missing %s" % missing)

    return problems, facts


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--repo-url", required=True, help="the URL a phone adds, ending /repo")
    parser.add_argument("--built", required=True, help="index-v2.json this run just generated")
    parser.add_argument("--metadata", required=True, help="the app's F-Droid metadata YAML")
    parser.add_argument("--apk", required=True, help="the APK this run just built")
    parser.add_argument("--screenshots", type=int, required=True, help="phone screenshots published")
    parser.add_argument("--timeout", type=int, default=600, help="seconds to wait out the CDN")
    parser.add_argument("--wait", type=int, default=20, help="seconds between attempts")
    args = parser.parse_args()

    deadline = time.time() + args.timeout
    attempt = 0
    while True:
        attempt += 1
        try:
            problems, facts = check(
                args.repo_url, args.built, args.metadata, args.apk, args.screenshots
            )
        except Exception as failure:  # a 404 from a CDN that has not caught up is not a verdict
            problems, facts = ["could not read the published repo: %s" % failure], []
        if not problems:
            print("published listing verified on attempt %d" % attempt)
            for fact in facts:
                print("  ok  " + fact)
            return 0
        print("attempt %d: not published as built yet" % attempt)
        for problem in problems:
            print("  .. " + problem)
        if time.time() >= deadline:
            print("FAILED after %d attempts: the listing does not match the build" % attempt)
            return 1
        time.sleep(args.wait)


if __name__ == "__main__":
    sys.exit(main())
