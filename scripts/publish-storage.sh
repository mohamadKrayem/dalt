#!/usr/bin/env bash
# Uploads a release to the public "dalt" bucket (Neon object storage, S3 API):
#   releases/<version>/dalt-<version>.apk   kept forever
#   latest/dalt.apk, latest/version.json    always the newest release
# Needs AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY.
set -euo pipefail
version="${1:?usage: publish-storage.sh <version> <apk>}"
apk="${2:?usage: publish-storage.sh <version> <apk>}"

endpoint="https://br-frosty-dust-bhnmai9v.storage.c-10.eu-central-1.aws.neon.tech"
bucket="dalt"
export AWS_REGION=eu-central-1
export AWS_REQUEST_CHECKSUM_CALCULATION=when_required

put() { # <file> <key> <content type> <cache policy>
  aws s3 cp "$1" "s3://$bucket/$2" --endpoint-url "$endpoint" --only-show-errors \
    --content-type "$3" --cache-control "$4"
}

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
sha=$(sha256sum "$apk" | cut -d' ' -f1)
printf '%s  dalt-%s.apk\n' "$sha" "$version" > "$work/sha256"
cat > "$work/version.json" <<JSON
{
  "version": "$version",
  "url": "$endpoint/$bucket/releases/$version/dalt-$version.apk",
  "sha256": "$sha"
}
JSON

apk_type="application/vnd.android.package-archive"
forever="public, max-age=31536000, immutable"
put "$apk" "releases/$version/dalt-$version.apk" "$apk_type" "$forever"
put "$work/sha256" "releases/$version/dalt-$version.apk.sha256" "text/plain" "$forever"
put "$apk" "latest/dalt.apk" "$apk_type" "no-cache"
put "$work/version.json" "latest/version.json" "application/json" "no-cache"

# Read it back the way a user would, without credentials.
curl -fsSL "$endpoint/$bucket/latest/dalt.apk" | sha256sum | grep -q "^$sha " \
  || { echo "The uploaded file does not match" >&2; exit 1; }
echo "Published $version: $endpoint/$bucket/latest/dalt.apk"
