"""The list of published releases for the release notes (task X23): `make release-published`.

Prints one JSON document, `{"published": ["0.7.0.1", ...]}`, the versions (from the `v<version>` tags) of the
repository's published, non-draft GitHub Releases. `release.py notes` reads it to put in the notes every CHANGELOG
section since the last published version, so the changes of a tag that was never published are not lost.

The only networked script of the release. It runs in the `infra-github` container with the job's GITHUB_TOKEN
(`contents: read` is enough) and GITHUB_REPOSITORY from the environment, reads nothing else and writes nothing.
It fails closed: no token, no repository, an HTTP or JSON problem, or no published release at all is an error with a
message, never an empty list. Exit status: 0 ok, 1 failed.
"""
import json
import os
import re
import sys
import urllib.error
import urllib.request

TAG = re.compile(r"^v((?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){3})$")
REPOSITORY = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
API = "https://api.github.com/repos/{repository}/releases?per_page=100&page={page}"
MAX_PAGES = 20
TIMEOUT = 30
MAX_PAGE_BYTES = 4 * 1024 * 1024


class Problem(Exception):
    pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    """A redirect would re-send the Authorization header elsewhere: refuse it and name the status."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, msg, headers, fp)


def default_opener(request, timeout):
    return urllib.request.build_opener(NoRedirect).open(request, timeout=timeout)


def fetch_page(url, token, opener):
    request = urllib.request.Request(url, headers={
        "Accept": "application/vnd.github+json",
        "Authorization": f"Bearer {token}",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "shipcheck-release-notes",
    })
    try:
        with opener(request, timeout=TIMEOUT) as response:
            raw = response.read(MAX_PAGE_BYTES + 1)
        if len(raw) > MAX_PAGE_BYTES:
            raise Problem(f"a page of releases is larger than {MAX_PAGE_BYTES} bytes: refusing it")
    except urllib.error.HTTPError as error:
        raise Problem(f"GitHub answered HTTP {error.code} for the list of releases") from error
    except (urllib.error.URLError, OSError, TimeoutError) as error:
        raise Problem(f"cannot reach GitHub for the list of releases ({error})") from error
    try:
        page = json.loads(raw)
    except ValueError as error:
        raise Problem("GitHub did not answer the list of releases with JSON") from error
    if not isinstance(page, list):
        raise Problem("GitHub did not answer the list of releases with a list")
    return page


def published(env, opener=default_opener):
    token = env.get("GITHUB_TOKEN", "")
    repository = env.get("GITHUB_REPOSITORY", "")
    if not token:
        raise Problem("GITHUB_TOKEN is not set: the workflow passes the job's token")
    if not REPOSITORY.fullmatch(repository):
        raise Problem("GITHUB_REPOSITORY must be <owner>/<name>")
    versions = set()
    for number in range(1, MAX_PAGES + 1):
        page = fetch_page(API.format(repository=repository, page=number), token, opener)
        for release in page:
            if not isinstance(release, dict):
                raise Problem("an entry of the list of releases is not an object")
            match = TAG.match(str(release.get("tag_name", "")))
            if match and release.get("draft") is False:
                versions.add(match.group(1))
        if len(page) < 100:
            break
    else:
        raise Problem(f"more than {MAX_PAGES * 100} releases: refusing to guess")
    if not versions:
        raise Problem(f"{repository} has no published release with a v<MAJOR.MINOR.PATCH.BUILD> tag: "
                      "the notes cannot tell which sections were never published")
    return sorted(versions, key=lambda v: tuple(int(p) for p in v.split(".")))


def main(env, out, err, opener=default_opener):
    try:
        versions = published(env, opener)
    except Problem as problem:
        print(f"release_published.py: {problem}", file=err)
        return 1
    out.write(json.dumps({"published": versions}) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(os.environ, sys.stdout, sys.stderr))
