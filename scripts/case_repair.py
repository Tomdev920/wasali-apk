"""Repair files whose name differs from an import only by letter case.

Usage: python3 case_repair.py <build log> [more logs...]

The compiler prints the path of the file it could not open exactly as the
import wrote it, relative to the file that imported it. This script resolves
each such path against that importing file before comparing it with the files
on disk, so a real letter-case mismatch inside the project can be found and
renamed.

Paths that point inside the pub cache are a different problem: the project
imports a file that the resolved version of a package does not contain. No
file in the project can be renamed to fix that, so those are reported
separately instead of being called a project file-name problem.

Writes:
  /tmp/case-fixed.txt    paths renamed in the project (one per line)
  /tmp/case-missing.txt  project paths that no single file matches
  /tmp/case-package.txt  "<package id>\\t<path>" for every pub-cache path
"""
import os
import re
import sys

SKIP = {'.git', 'build', '.dart_tool', '.gradle', 'node_modules', '.idea'}
PATTERN = re.compile(
    r"Error when reading '([^']+)': No such file or directory")
IMPORTER = re.compile(
    r"^(?P<file>[^\s:][^:]*\.(?:dart|kt|java|xml|gradle|kts)):(?P<line>\d+):(?P<col>\d+):"
    r"[^\n]*?Error when reading '(?P<path>[^']+)': No such file or directory", re.M)
PUBPKG = re.compile(r'/hosted/pub\.dev/([^/]+)/')


def log_text(path):
    try:
        return open(path, errors='replace').read()
    except OSError:
        return ''


def collect(root):
    files = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP]
        for name in filenames:
            rel = os.path.relpath(os.path.join(dirpath, name), root)
            files.append(rel.replace(os.sep, '/'))
    return files


def is_pubcache(path):
    return '/.pub-cache/' in path or path.startswith('.pub-cache/') \
        or '/hosted/pub.dev/' in path or path.startswith('hosted/pub.dev/')


def package_id(path):
    m = PUBPKG.search(path)
    if m:
        return m.group(1)
    for part in path.split('/'):
        if re.match(r'^[A-Za-z0-9_]+-\d', part):
            return part
    return path


def resolve(importer, path, root):
    """Return the project-relative path the compiler was looking for."""
    if os.path.isabs(path):
        target = path
    elif importer:
        base = importer if os.path.isabs(importer) else os.path.join(root, importer)
        target = os.path.join(os.path.dirname(base), path)
    else:
        target = os.path.join(root, path)
    return os.path.relpath(os.path.normpath(target), root).replace(os.sep, '/')


def main(argv):
    logs = argv[1:] or ['/tmp/build1.log']
    root = os.getcwd()
    wanted = []          # (importer, raw path)
    for log in logs:
        text = log_text(log)
        seen = set()
        for m in IMPORTER.finditer(text):
            key = (m.group('file'), m.group('path'))
            if key not in seen:
                seen.add(key)
                wanted.append(key)
        if not seen:                       # older / unexpected format
            for p in PATTERN.findall(text):
                if (None, p) not in wanted:
                    wanted.append((None, p))
    if not wanted:
        print('imported paths the compiler could not open: none')
        open('/tmp/case-fixed.txt', 'w').close()
        open('/tmp/case-missing.txt', 'w').close()
        open('/tmp/case-package.txt', 'w').close()
        print('fixed=0 unresolved=0 in_package=0')
        return 0

    print('imported paths the compiler could not open: %d' % len(wanted))
    files = collect(root)
    lowered = {}
    for rel in files:
        lowered.setdefault(rel.lower(), []).append(rel)

    fixed, missing, package = [], [], []
    done = set()
    for importer, raw in wanted:
        if raw in done:
            continue
        done.add(raw)
        if is_pubcache(raw):
            pkg = package_id(raw)
            package.append((pkg, raw))
            print('in a package: %s does not contain %s' % (pkg, raw))
            continue
        candidates = []
        for cand in (resolve(importer, raw, root),
                     os.path.normpath(raw).replace(os.sep, '/')):
            if cand not in candidates:
                candidates.append(cand)
        want = candidates[0]
        hit = next((c for c in candidates if c in files), None)
        if hit is not None:
            print('already exact: %s' % hit)
            continue
        matches = []
        for cand in candidates:
            matches = lowered.get(cand.lower(), [])
            if matches:
                want = cand
                break
        if len(matches) == 1:
            src = os.path.join(root, matches[0])
            dst = os.path.join(root, want)
            parent = os.path.dirname(dst)
            if parent:
                os.makedirs(parent, exist_ok=True)
            os.replace(src, dst)
            fixed.append(want)
            print('renamed %s -> %s' % (matches[0], want))
        else:
            missing.append(want)
            print('no unique match for %s (%d candidates)' % (want, len(matches)))

    def write_lines(path, rows):
        with open(path, 'w') as f:
            for row in rows:
                f.write(row + '\n')

    write_lines('/tmp/case-fixed.txt', fixed)
    write_lines('/tmp/case-missing.txt', missing)
    write_lines('/tmp/case-package.txt', ['%s\t%s' % (p, path) for p, path in package])
    print('fixed=%d unresolved=%d in_package=%d'
          % (len(fixed), len(missing), len(package)))
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
