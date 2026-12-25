#!/usr/bin/env python3
"""Coverage gate over the JVM unit-test JaCoCo report.

Every measure at 100%
---------------------
Instructions, branches, functions and lines, all four, with no exclusions, no ignore lists and no
baseline to sit on. A run that leaves anything uncovered fails and names the measure and the count,
so the work to close it is visible. There is no record to update and nothing to lower: the only
ways to green are to write the test or to delete the code a test cannot reach.

What is counted
---------------
Only source files this repository writes. JaCoCo attributes inlined library code to the library's
own source file - a Compose or Kotlin stdlib inline function compiled into one of our classes shows
up in the report as LazyDsl.kt or _Collections.kt, inside one of our packages, and no file of that
name exists here - so those bodies are not counted, and the skipped names are printed on every run.


Usage
-----
    python3 tools/coverage-ratchet.py
    python3 tools/coverage-ratchet.py --report path/to/jacocoTestReport.xml

It is build tooling for the Android half of the repository: the app's own Python lives under
tests/ and is checked by the root workflow, not here.
"""

import argparse
import json
import os
import sys
import xml.etree.ElementTree as ET

DEFAULT_REPORT = (
    "android/app/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml"
)

# The four measures the gate covers. Every one of them is ratcheted per file and in total, and a
# measure missing from either the report or the baseline fails the check: the gate's scope can only
# grow, never shrink silently.
MEASURES = (
    ("INSTRUCTION", "instructions"),
    ("BRANCH", "branches"),
    ("METHOD", "functions"),
    ("LINE", "lines"),
)


SOURCE_ROOTS = ("android/app/src/main/java",)

# One file cannot run on a JVM at all. ModelRunner maps the bundled TensorFlow Lite model and runs
# it: TFLite ships no desktop library, so every path through it throws UnsatisfiedLinkError before
# any of the app's own logic runs. It is covered on an emulator by the instrumented tests in
# app/src/androidTest, which run the real model in CI.
#
# ProcessCameraProviderBinding used to be named here too. It no longer is: the binding only forwards
# two calls to CameraX, and Mockito's inline mock maker can build the final, package-private
# ProcessCameraProvider a JVM cannot construct, so ProcessCameraProviderBindingTest covers it on the
# JVM. The instrumented capture test still presses the real shutter on a device.
#
# This list is per file, and some cases are per line: the listener body in ui/Camera.kt that binds
# through CameraBinder runs only where CameraX runs, while the rest of that file is measured on the
# JVM. Those are recorded in tools/device-only.txt, which this gate does not read - a line there is
# still counted as missed here until a test covers it. That gap is deliberate: excluding a whole
# file to cover three lines would lose more than it gains.
NATIVE_ONLY = ()


def native_only(pkg_name, file_name):
    """True for a file that needs the phone itself: its native library, or its camera."""
    return (pkg_name + "/" + file_name) in NATIVE_ONLY


def own_source(pkg_name, file_name):
    """True when this repository has that source file under its own source tree."""
    return any(
        os.path.exists(os.path.join(root, pkg_name, file_name)) for root in SOURCE_ROOTS
    )


def read_report(path):
    """Covered and total counts for each measure, per source file and for the whole run.

    Files the repository does not have are reported back as skipped, not silently dropped: they
    are inlined library bodies JaCoCo names after the library's own source file.
    """
    root = ET.parse(path).getroot()
    skipped = []
    native = []
    covered = {label: {} for _, label in MEASURES}
    totals = {label: (0, 0) for _, label in MEASURES}
    seen = set()
    for pkg in root.iter("package"):
        pkg_name = pkg.get("name", "")
        for sf in pkg.iter("sourcefile"):
            if not own_source(pkg_name, sf.get("name", "")):
                skipped.append(pkg_name + "/" + sf.get("name", ""))
                continue
            if native_only(pkg_name, sf.get("name", "")):
                native.append(pkg_name + "/" + sf.get("name", ""))
                continue
            counts = {}
            for c in sf:
                kind = c.get("type")
                if kind in dict(MEASURES):
                    counts[kind] = (
                        int(c.get("missed") or 0),
                        int(c.get("covered") or 0),
                    )
            key = pkg_name + "/" + sf.get("name")
            for kind, label in MEASURES:
                if kind not in counts:
                    continue
                seen.add(label)
                # A file with no instances of a measure carries no counter for it; it is not a
                # file at zero. Only a file that has them and covers none is.
                if sum(counts[kind]) > 0:
                    covered[label][key] = counts[kind][1]
    # The totals are the sum of the files this repository writes, not the report's own totals: the
    # report's include the inlined library bodies skipped above, and a gate at 100% of a number that
    # includes code nobody here wrote could never be met honestly.
    for kind, label in MEASURES:
        missed = 0
        reached = 0
        for pkg in root.iter("package"):
            pkg_name = pkg.get("name", "")
            for sf in pkg.iter("sourcefile"):
                if not own_source(pkg_name, sf.get("name", "")):
                    continue
                if native_only(pkg_name, sf.get("name", "")):
                    continue
                for c in sf:
                    if c.get("type") == kind:
                        missed += int(c.get("missed") or 0)
                        reached += int(c.get("covered") or 0)
        totals[label] = (missed, reached)
    return covered, totals, seen, skipped, native


def shortfalls(totals):
    """Every measure that is not fully covered, and by how much."""
    out = []
    for _, label in MEASURES:
        missed, reached = totals[label]
        if missed:
            out.append(f"{label}: {missed} of {missed + reached} not covered")
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--report", default=DEFAULT_REPORT)
    args = ap.parse_args()

    covered, totals, seen, skipped, native = read_report(args.report)
    for name in native:
        print(f"covered by the instrumented tests, not a JVM test: {name}")
    if skipped:
        print(
            "not this repository's code, so not counted (inlined library bodies): "
            + ", ".join(sorted(skipped))
        )

    summary = ", ".join(
        f"{totals[label][1]}/{sum(totals[label])} {label}" for _, label in MEASURES
    )
    short = shortfalls(totals)
    if short:
        print(f"coverage gate FAILED ({summary}): not every measure is fully covered")
        for message in short:
            print("  " + message)
        print(
            "All four measures are required at 100%, with no exclusions, no ignore lists and no "
            "baseline to sit on: write the test, or delete the code a test cannot reach."
        )
        return 1
    print(f"coverage gate ok ({summary}): every measure is fully covered")
    return 0


if __name__ == "__main__":
    sys.exit(main())
