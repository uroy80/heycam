#!/usr/bin/env bash
# Go-live check for what the app, the listing and the Play forms link to (docs/RELEASE-CHECKLIST.txt §3).
# Read-only: it fetches, compares and reports. Run it from a checkout of main after pushing and deploying.
#
#   scripts/check-go-live.sh
#
# - github.com/uroy80/heycam has main at this checkout's main. The pages' history links, the site's Source link,
#   About -> Source code and the listing all point there, so main goes up before the pages do.
# - https://heycam.edgr.in serves docs/ exactly as it is here (every page: the home page, the privacy policy, the
#   terms and the account deletion page, and every file in docs/assets/), each with 200 and no Cloudflare challenge
#   (Google fetches the policy, the terms and the deletion page), and the pages with the site's
#   Content-Security-Policy.
# - The policy's and the terms' "Last updated" dates say the same in their datetime and their text, are not in the
#   future, and are not older than the last commit that changed that page.
set -euo pipefail
cd "$(dirname "$0")/.."

repo=https://github.com/uroy80/heycam
site=https://heycam.edgr.in
failed=0
ok() { echo "ok    $*"; }
fail() {
  echo "FAIL  $*"
  failed=1
}

# Source repository
main="$(git rev-parse main)"
remote="$(git ls-remote "$repo" refs/heads/main | cut -f1)"
if [[ -z "$remote" ]]; then
  fail "$repo has no main branch: push main first"
elif [[ "$remote" != "$main" ]]; then
  fail "$repo main is ${remote:0:7}, this checkout's main is ${main:0:7}"
else
  ok "$repo main is ${main:0:7}"
fi

# Site
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
serves() { # path on the site, file in docs/
  local url="$site$1" status
  if ! status="$(curl -sS --max-time 20 -o "$tmp/body" -D "$tmp/headers" -w '%{http_code}' "$url")"; then
    fail "$url: no answer"
  elif grep -qi '^cf-mitigated: *challenge' "$tmp/headers"; then
    fail "$url: Cloudflare answers with a challenge, which Google's fetch cannot pass"
  elif [[ "$status" != 200 ]]; then
    fail "$url: HTTP $status"
  elif [[ "$2" == *.html ]] && ! grep -qi "^content-security-policy: default-src 'none';" "$tmp/headers"; then
    fail "$url: no Content-Security-Policy header"
  elif ! cmp -s "$tmp/body" "$2"; then
    fail "$url is not $2 as committed"
  else
    ok "$url"
  fi
}
# Every page: docs/index.html is /, docs/terms/index.html is /terms/.
while IFS= read -r page; do
  path="${page#docs}"
  serves "${path%index.html}" "$page"
done < <(find docs -name index.html ! -path 'docs/assets/*' | sort)
while IFS= read -r file; do
  serves "/${file#docs/}" "$file"
done < <(find docs/assets -type f ! -name '.*' | sort)

# The dates
months=(January February March April May June July August September October November December)
dated() { # a page with "Last updated <time datetime="YYYY-MM-DD">D Month YYYY</time>"
  local page="$1" stamp iso day month year number="" changed i
  stamp="$(grep -oE '<time datetime="[0-9]{4}-[0-9]{2}-[0-9]{2}">[0-9]{1,2} [A-Z][a-z]+ [0-9]{4}</time>' "$page" |
    head -n 1 || true)"
  if [[ -z "$stamp" ]]; then
    fail "$page has no <time datetime=\"YYYY-MM-DD\">D Month YYYY</time>"
    return
  fi
  iso="$(sed -E 's/.*datetime="([^"]+)".*/\1/' <<<"$stamp")"
  read -r day month year <<<"$(sed -E 's/.*>([^<]+)<\/time>/\1/' <<<"$stamp")"
  for i in "${!months[@]}"; do
    if [[ "${months[$i]}" == "$month" ]]; then number="$(printf '%02d' $((i + 1)))"; fi
  done
  changed="$(git log -1 --format=%cs -- "$page")"
  if [[ "$iso" != "$year-$number-$(printf '%02d' $((10#$day)))" ]]; then
    fail "$page: datetime $iso and text \"$day $month $year\" differ"
  elif [[ "$iso" > "$(date +%F)" ]]; then
    fail "$page: Last updated $iso is in the future"
  elif [[ "$iso" < "$changed" ]]; then
    fail "$page: Last updated $iso, but the page changed on $changed"
  else
    ok "$page: Last updated $iso"
  fi
}
dated docs/privacy/index.html
dated docs/terms/index.html

if ((failed)); then
  echo "Not live yet: fix the lines marked FAIL, then run this again."
else
  echo "Live: the source, the site and the dates match this checkout."
fi
exit "$failed"
